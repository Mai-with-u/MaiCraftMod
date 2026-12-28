// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.UUID;

import com.google.gson.JsonObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.maiwithu.maicraft.bootstrap.DecisionExperience.Snapshot;
import org.maiwithu.maicraft.game.serverlink.ClientRequest;
import org.maiwithu.maicraft.game.serverlink.RequestRouter;
import org.maiwithu.maicraft.game.serverlink.ServerLinkSession;
import org.maiwithu.maicraft.network.ProtocolJson;
import org.maiwithu.maicraft.server.WorldStateSyncProtocol;

/** 真人接管后先取回服务端角色的读数。本人在线期间服务端角色休眠，只需继续补传新增读数。 */
final class ExperienceSync {
    private static final Logger LOG = LoggerFactory.getLogger(ExperienceSync.class);
    private final RequestRouter router;
    private final String world;
    private final DecisionExperience experience;
    private final boolean multiplayer;
    private final StringBuilder incoming = new StringBuilder();
    private final Deque<JsonObject> outgoing = new ArrayDeque<>();
    private String digest;
    private Snapshot confirmed;
    private Snapshot sending;
    private long inspected = -1;
    private UUID request;
    private long retryAt;

    ExperienceSync(boolean multiplayer, RequestRouter router, String world, DecisionExperience experience) {
        this.multiplayer = multiplayer;
        this.router = router;
        this.world = world;
        this.experience = experience;
    }

    /** 同一时间只等一份写入确认。空闲时比较内存改动次数，不逐刻读库、复制读数或编码。 */
    void tick(long now) {
        if (!multiplayer || !experience.available() || now < retryAt || !router.serverConfirmed()
                || !router.serverSupported(ServerLinkSession.EXPERIENCE_OPERATION)) return;
        try {
            if (request != null) {
                var receipt = router.poll(request).orElseThrow();
                if (!receipt.settled()) return;
                request = null;
                // 换会话只重取当前片；已有内容、整份摘要和待交回的片都不丢。
                if (receipt.retryAfterRenewal()) return;
                if (receipt.status() != ClientRequest.Status.SUCCEEDED) {
                    LOG.warn("决策经验{}未确认，已读 {} 字符，原因 {}", confirmed == null ? "下载" : "补传",
                            incoming.length(), receipt.code());
                    // 整份增量格式被拒，再下载同一份远端记录无法修好本机样本。保留原件，读数变化后再算差额。
                    if (confirmed != null && "bad_request".equals(receipt.code())
                            && receipt.effect() == ClientRequest.Effect.NOT_APPLIED) {
                        outgoing.clear();
                        sending = null;
                        return;
                    }
                    retry(now);
                    return;
                }
                accept(receipt.result());
            }
            if (confirmed != null && outgoing.isEmpty()) {
                if (inspected != experience.changes()) prepare(null);
                if (outgoing.isEmpty()) return;
            }
            JsonObject body = new JsonObject();
            body.addProperty("world_id", world);
            if (confirmed == null) {
                body.addProperty("chunk_offset", incoming.length());
            } else {
                body.add("entry", outgoing.getFirst());
            }
            request = router.submit(ServerLinkSession.EXPERIENCE_OPERATION, body, true).id();
        } catch (RuntimeException failure) {
            LOG.warn("同步决策经验失败，保留本地读数，稍后重新核对", failure);
            retry(now);
        }
    }

    private void accept(JsonObject reply) {
        if (!world.equals(ProtocolJson.string(reply, "world_id"))) throw new IllegalArgumentException("世界已切换");
        if (confirmed != null) {
            // 只有拿到这一片的回答才移走它，明确未执行时原片仍在队首。
            outgoing.removeFirst();
            if (ProtocolJson.bool(reply, "applied") != outgoing.isEmpty()) {
                throw new IllegalArgumentException("经验分片确认不匹配");
            }
            if (outgoing.isEmpty()) {
                // 只能确认发出去的那份快照。在途又开过箱时，下一次比较仍能看见新增的货。
                confirmed = sending;
                sending = null;
            }
            return;
        }
        var item = WorldStateSyncProtocol.decodeSyncItem(reply.getAsJsonObject("entry"));
        String expected = ProtocolJson.string(reply, "digest");
        if (!DecisionExperience.SCOPE.equals(item.scope()) || !ExperienceExchange.SELF.equals(item.key())
                || item.deleted() || !item.chunked() || item.chunkOffset() != incoming.length()
                || item.totalChars() > DecisionExperience.MAX_BYTES || item.payload().isEmpty()
                || incoming.length() + item.payload().length() > item.totalChars()
                || (digest != null && !digest.equals(expected))) {
            throw new IllegalArgumentException("经验分片不连续");
        }
        digest = expected;
        incoming.append(item.payload());
        if (!item.chunkComplete()) return;
        String text = incoming.toString();
        if (incoming.length() != item.totalChars() || !digest.equals(WorldStateSyncProtocol.digestOf(text))) {
            throw new IllegalArgumentException("经验分片不完整");
        }
        Snapshot remote = DecisionExperience.decode(text, true);
        if (remote == null) throw new IllegalArgumentException("经验版本不匹配");
        Snapshot original = experience.snapshot();
        experience.accept(remote);
        confirmed = remote;
        incoming.setLength(0);
        prepare(original);
    }

    private void prepare(Snapshot original) {
        inspected = experience.changes();
        Snapshot current = experience.snapshot();
        Snapshot extra = current.missingFrom(confirmed);
        // 两端都开过的箱子若首读时间提前，可能正好被容量上限淘汰。
        // 先推演服务端收到差额会留下哪些读数，缺少淘汰依据时补传合并前的差额。
        if (original != null && !confirmed.merge(extra).equals(current)) {
            extra = original.missingFrom(confirmed);
        }
        if (extra.empty()) return;
        sending = current;
        queue(extra.encode());
    }

    private void queue(String extra) {
        String scope = DecisionExperience.SCOPE;
        String key = ExperienceExchange.SELF;
        String upload = UUID.randomUUID().toString();
        var pieces = WorldStateSyncProtocol.splitPushPayload(scope, key, upload, extra,
                WorldStateClientSync.MAX_PUSH_REQUEST_CHARS);
        for (int i = 0; i < pieces.size(); i++) {
            outgoing.addLast(pieces.size() == 1 ? WorldStateSyncProtocol.encodePushItem(scope, key, false, extra)
                    : WorldStateSyncProtocol.encodePushChunk(scope, key, upload, i, pieces.size(), pieces.get(i)));
        }
    }

    // 网络中断时不能推断服务端有没有写成。下次重新读双方差额，不重放整份旧存档。
    private void retry(long now) {
        request = null;
        confirmed = null;
        sending = null;
        inspected = -1;
        incoming.setLength(0);
        outgoing.clear();
        digest = null;
        retryAt = now + WorldStateClientSync.RETRY_BACKOFF_MILLIS;
    }

    /** 离场时连接可能已经断开，尽量送出最后一份新增读数，没确认的留给重连。 */
    void flushBeforeLeave() {
        if (confirmed == null || !router.serverConfirmed()) return;
        tick(System.currentTimeMillis());
        if (request != null) router.dispatch(true);
    }
}
