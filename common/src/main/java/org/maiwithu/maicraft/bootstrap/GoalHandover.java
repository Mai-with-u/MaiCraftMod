// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap;

import com.google.gson.JsonObject;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.UUID;
import org.maiwithu.maicraft.game.serverlink.ClientRequest;
import org.maiwithu.maicraft.game.serverlink.RequestRouter;
import org.maiwithu.maicraft.game.serverlink.ServerLinkSession;
import org.maiwithu.maicraft.kernel.goal.DocumentGoalRunStore;
import org.maiwithu.maicraft.kernel.goal.GoalRunDocument;
import org.maiwithu.maicraft.network.ProtocolJson;
import org.maiwithu.maicraft.server.WorldStateSyncProtocol;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 真人接手角色时先取回本人的进度，随后只交回本端改过的目标。两端不能同时操作同一个角色。 */
final class GoalHandover {
    private static final Logger LOG = LoggerFactory.getLogger(GoalHandover.class);
    private final RequestRouter router;
    private final GoalRunDocument document;
    private final DocumentGoalRunStore runs;
    private final boolean multiplayer;
    private final StringBuilder incoming = new StringBuilder();
    private final Deque<JsonObject> outgoing = new ArrayDeque<>();
    private String incomingDigest;
    private String confirmed;
    private String sending;
    private String upload;
    private String inspected;
    private UUID request;
    private long retryAt;

    GoalHandover(boolean multiplayer, RequestRouter router, GoalRunDocument document, DocumentGoalRunStore runs) {
        this.multiplayer = multiplayer;
        this.router = router;
        this.document = document;
        this.runs = runs;
    }

    /** 交接未读完时不取本机旧目标。连接中断时保留原版本重试，绝不把旧进度套在新版本上。 */
    boolean tick(long now) {
        if (!multiplayer) return true;
        // 首次接收跨过续订时，不得因欢迎包暂时缺席就把本机旧进度交给控制循环。
        if (!router.negotiated() || now < retryAt) return confirmed != null;
        if (!router.serverSupported(ServerLinkSession.GOALS_OPERATION)) return true;
        try {
            if (request != null) {
                var receipt = router.poll(request).orElseThrow();
                if (!receipt.settled()) return confirmed != null;
                request = null;
                // 目标文档的摘要跟随整次交接，换会话后仍从最后确认的位置继续。
                if (receipt.retryAfterRenewal()) return confirmed != null;
                if (receipt.status() != ClientRequest.Status.SUCCEEDED) {
                    throw new IllegalStateException("交接未确认：" + receipt.status() + "，" + receipt.code());
                }
                accept(receipt.result());
            }
            sendNext();
        } catch (IOException | RuntimeException failure) {
            LOG.warn("目标交接失败，保留本机进度，稍后重新核对", failure);
            retryAt = now + WorldStateClientSync.RETRY_BACKOFF_MILLIS;
            request = null;
            clearPull();
            outgoing.clear();
            if (sending == null) inspected = null;
        }
        return confirmed != null;
    }

    private void sendNext() {
        JsonObject body = new JsonObject();
        body.addProperty("world_id", document.world());
        if (confirmed == null) {
            body.addProperty("chunk_offset", incoming.length());
        } else {
            if (outgoing.isEmpty()) prepare();
            if (outgoing.isEmpty()) return;
            body.addProperty("base", confirmed);
            body.add("entry", outgoing.getFirst());
        }
        request = router.submit(ServerLinkSession.GOALS_OPERATION, body, true).id();
    }

    private void prepare() {
        // 写入可能已成功而回包丢失。先原样重传在途版本，确认之后才能交回后续进展。
        if (sending == null) {
            String latest = runs.snapshot();
            if (latest.equals(inspected)) return;
            inspected = latest;
            String digest = WorldStateSyncProtocol.digestOf(latest);
            if (digest.equals(confirmed)) return;
            sending = digest;
            runs.basedOn(confirmed, sending);
            upload = UUID.randomUUID().toString();
        }
        String snapshot = inspected;
        var pieces = WorldStateSyncProtocol.splitPushPayload(GoalRunDocument.SCOPE, GoalExchange.SELF, upload,
                snapshot, WorldStateClientSync.MAX_PUSH_REQUEST_CHARS);
        for (int i = 0; i < pieces.size(); i++) {
            outgoing.addLast(pieces.size() == 1
                    ? WorldStateSyncProtocol.encodePushItem(GoalRunDocument.SCOPE, GoalExchange.SELF, false, snapshot)
                    : WorldStateSyncProtocol.encodePushChunk(GoalRunDocument.SCOPE, GoalExchange.SELF, upload,
                            i, pieces.size(), pieces.get(i)));
        }
    }

    private void accept(JsonObject reply) throws IOException {
        if (!document.world().equals(ProtocolJson.string(reply, "world_id"))) throw new IllegalArgumentException();
        if (confirmed == null) {
            takePage(reply);
        } else if (reply.has("conflict") && ProtocolJson.bool(reply, "conflict")) {
            // 另一端推进过，先撤下本机运行表，再读最新进度。下一刻才发起读取。
            confirmed = null;
            inspected = null;
            sending = null;
            outgoing.clear();
            throw new IllegalStateException("目标已由另一端接手");
        } else {
            // 仅确认当前上传的分片；续订造成的拒绝不推进队列。
            outgoing.removeFirst();
            acceptUpload(reply);
        }
    }

    private void acceptUpload(JsonObject reply) {
        if (ProtocolJson.bool(reply, "applied") != outgoing.isEmpty()) {
            throw new IllegalArgumentException("目标交接分片确认不符");
        } else if (outgoing.isEmpty()) {
            if (!sending.equals(ProtocolJson.string(reply, "digest"))) throw new IllegalArgumentException();
            confirmed = sending;
            sending = null;
            runs.basedOn(confirmed, null);
        }
    }

    private void takePage(JsonObject reply) throws IOException {
        var item = WorldStateSyncProtocol.decodeSyncItem(reply.getAsJsonObject("entry"));
        String digest = ProtocolJson.string(reply, "digest");
        if (!GoalRunDocument.SCOPE.equals(item.scope()) || !GoalExchange.SELF.equals(item.key())
                || item.deleted() || !item.chunked() || item.chunkOffset() != incoming.length()
                || item.totalChars() > GoalRunDocument.LIMIT || item.payload().isEmpty()
                || incoming.length() + item.payload().length() > item.totalChars()
                || (incomingDigest != null && !incomingDigest.equals(digest))) {
            throw new IllegalArgumentException("目标交接分片不连续");
        }
        incomingDigest = digest;
        incoming.append(item.payload());
        if (!item.chunkComplete()) return;
        String text = incoming.toString();
        if (incoming.length() != item.totalChars() || !digest.equals(WorldStateSyncProtocol.digestOf(text))) {
            throw new IllegalArgumentException("目标交接不完整");
        }
        // 先排空本机离场写入，再比较两边的进度，避免残留写盘覆盖刚收到的结果。
        runs.flush();
        runs.reload();
        document.receive(text, digest);
        confirmed = digest;
        runs.basedOn(confirmed, null);
        clearPull();
    }

    private void clearPull() {
        incoming.setLength(0);
        incomingDigest = null;
    }

    /** 正常离场趁连接还在交回最后一次暂停。未收到确认的进度留待下一次登录核对。 */
    void flushBeforeLeave() {
        if (confirmed == null || !router.serverConfirmed()) return;
        tick(System.currentTimeMillis());
        if (request != null) router.dispatch(true);
    }
}
