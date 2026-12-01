// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.maiwithu.maicraft.ability.design.DesignLimits;
import org.maiwithu.maicraft.ability.design.api.DesignStore;
import org.maiwithu.maicraft.behavior.navigation.PainfulBlocks;
import org.maiwithu.maicraft.game.serverlink.ClientRequest;
import org.maiwithu.maicraft.game.serverlink.RequestRouter;
import org.maiwithu.maicraft.game.serverlink.ServerLinkSession;
import org.maiwithu.maicraft.kernel.storage.DocumentStore;
import org.maiwithu.maicraft.server.WorldStateAuthority;
import org.maiwithu.maicraft.server.WorldStateSyncOps;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 直播客户端侧的世界状态双向增量同步器：
 * 连接支持 {@code world_state.sync} 的多人服并在握手确认后，首次自动全量拉取权威库并合入本地文档库，
 * 随后刷新世界记忆、预留、吃亏方块与保护快照；运行期监听本地文档库作用域版本与设计图纸库版本变化，
 * 自动将真实增量（含大文档安全分片）通过 {@code world_state.push} 推回服务端权威库。
 *
 * <p>单人世界（集成服务端）或连接未支持该操作的旧服务端时自动静默降级为纯本地存储，零报错、零阻塞。</p>
 */
final class WorldStateClientSync {
    private static final Logger LOG = LoggerFactory.getLogger(WorldStateClientSync.class);

    /** 空闲时定期向服务端增量拉取的间隔，及时吸收服务端角色或他人同步后的状态。 */
    static final long PULL_INTERVAL_MILLIS = 30_000L;
    /** 跨实例设计图纸库版本轮询间隔（捕捉本进程其他 DesignStore 实例的写入）。 */
    static final long DESIGN_POLL_INTERVAL_MILLIS = 2_000L;
    /** 同步失败后的退避重试间隔，避免网络波动或角色死亡期间高频刷包。 */
    static final long RETRY_BACKOFF_MILLIS = 5_000L;
    /** 单次推送请求体 JSON 编码上限：安全低于 RequestRouter 的 7000 字符上限。 */
    static final int MAX_PUSH_REQUEST_CHARS = 5_200;

    enum Phase { DISABLED, AWAITING_HANDSHAKE, PULLING, PUSHING, IDLE }

    private record DocKey(String scope, String key) {}

    private record RemoteEntry(String scope, String key, boolean deleted, String payload) {}

    private record LocalMutation(String scope, String key, boolean deleted, String payload, String digest) {}

    private record PushPacket(JsonObject payload, List<LocalMutation> committed) {}

    private static final class ChunkAssembly {
        final String scope;
        final String key;
        final long revision;
        final int totalChars;
        final StringBuilder buffer = new StringBuilder();

        ChunkAssembly(String scope, String key, long revision, int totalChars) {
            this.scope = scope;
            this.key = key;
            this.revision = revision;
            this.totalChars = totalChars;
        }
    }

    private final boolean remoteMultiplayer;
    private final RequestRouter router;
    private final DocumentStore stateStore;
    private final DocumentStore designStore;
    private final String worldKey;
    private final Runnable onRemoteApplied;

    private Phase phase;
    private boolean initialSynced;
    private long syncedRevision;
    private long lastPullFinishedMillis = Long.MIN_VALUE;
    private long lastDesignPollMillis = Long.MIN_VALUE;
    private long retryAfterMillis = Long.MIN_VALUE;

    /** 上次与服务端对齐后的每文档内容指纹，用于只推真实变更并彻底防止拉取回声循环。 */
    private final Map<DocKey, String> syncedDigests = new HashMap<>();
    /** 各状态库作用域上次检查时的内存写入版本号。 */
    private final Map<String, Long> observedStateVersions = new HashMap<>();
    private long observedDesignRevision;

    private UUID activeRequestId;
    private long pullTargetSinceRevision;
    private final List<RemoteEntry> gatheredRemote = new ArrayList<>();
    private ChunkAssembly activeChunk;
    private final Deque<PushPacket> pendingPushes = new ArrayDeque<>();
    private PushPacket activePush;

    WorldStateClientSync(boolean remoteMultiplayer, RequestRouter router, DocumentStore stateStore,
                         DocumentStore designStore, String worldKey, Runnable onRemoteApplied) {
        this.remoteMultiplayer = remoteMultiplayer;
        this.router = Objects.requireNonNull(router, "router");
        this.stateStore = Objects.requireNonNull(stateStore, "stateStore");
        this.designStore = Objects.requireNonNull(designStore, "designStore");
        this.worldKey = Objects.requireNonNull(worldKey, "worldKey");
        this.onRemoteApplied = Objects.requireNonNull(onRemoteApplied, "onRemoteApplied");
        // 单人世界直接走本地存档，不经网络做双端同步，零阻塞、零报错。
        this.phase = remoteMultiplayer ? Phase.AWAITING_HANDSHAKE : Phase.DISABLED;
    }

    /** 当前同步器所处阶段（供测试核对自动降级与状态迁移）。 */
    Phase phase() {
        return phase;
    }

    /** 已与服务端权威库对齐的最新同步版本号。 */
    long syncedRevision() {
        return syncedRevision;
    }

    /** 每客户端刻推进一次：完成首次握手拉取、结算在途同步请求、检测本地变更推送与定期增量拉取。 */
    void tick(long nowMillis) {
        if (phase == Phase.DISABLED) return;
        if (!router.serverConfirmed()) return;
        if (phase == Phase.AWAITING_HANDSHAKE) {
            beginInitialHandshakeSync(nowMillis);
            return;
        }
        if (phase == Phase.PULLING) {
            settlePull(nowMillis);
            return;
        }
        if (phase == Phase.PUSHING) {
            settlePush(nowMillis);
            return;
        }
        if (nowMillis < retryAfterMillis) return;
        if (tryStartPush(nowMillis)) return;
        if (lastPullFinishedMillis == Long.MIN_VALUE || nowMillis - lastPullFinishedMillis >= PULL_INTERVAL_MILLIS) {
            startPull(syncedRevision, 0, 0);
        }
    }

    /** 离开世界前尽力将尚未推送的本地变更提交给服务端权威库；连接已断或未启用时静默跳过。 */
    void flushBeforeLeave() {
        if (!remoteMultiplayer || !initialSynced || phase == Phase.DISABLED) return;
        if (!router.serverConfirmed() || !router.serverSupported(ServerLinkSession.WORLD_STATE_PUSH_OPERATION)) return;
        try {
            List<LocalMutation> changes = collectLocalChanges(WorldStateAuthority.ALL_SCOPES);
            if (changes.isEmpty()) return;
            Deque<PushPacket> packets = buildPushPackets(changes);
            while (!packets.isEmpty()) {
                PushPacket packet = packets.pollFirst();
                router.submit(ServerLinkSession.WORLD_STATE_PUSH_OPERATION, packet.payload(), true);
            }
            router.dispatch(true);
        } catch (IOException | RuntimeException skipped) {
            LOG.debug("退服收尾推送世界状态时连接已不可用，本地数据已安全落盘", skipped);
        }
    }

    private void beginInitialHandshakeSync(long nowMillis) {
        // 旧服务端未声明 world_state.sync 操作时，静默退回本地 state.sqlite。
        if (!router.serverSupported(ServerLinkSession.WORLD_STATE_SYNC_OPERATION)) {
            phase = Phase.DISABLED;
            return;
        }
        startPull(0L, 0, 0);
    }

    private void startPull(long sinceRevision, int cursor, int chunkOffset) {
        JsonObject request = new JsonObject();
        request.addProperty("since_revision", sinceRevision);
        if (cursor > 0) request.addProperty("cursor", cursor);
        if (chunkOffset > 0) request.addProperty("chunk_offset", chunkOffset);
        if (cursor == 0 && chunkOffset == 0) {
            pullTargetSinceRevision = sinceRevision;
            gatheredRemote.clear();
            activeChunk = null;
        }
        ClientRequest submitted = router.submit(ServerLinkSession.WORLD_STATE_SYNC_OPERATION, request, false);
        activeRequestId = submitted.id();
        phase = Phase.PULLING;
    }

    private void settlePull(long nowMillis) {
        Optional<ClientRequest.Snapshot> snapshot = activeRequestId == null
                ? Optional.empty() : router.poll(activeRequestId);
        if (snapshot.isPresent() && !snapshot.get().settled()) return;
        activeRequestId = null;
        if (snapshot.isEmpty() || snapshot.get().status() != ClientRequest.Status.SUCCEEDED) {
            abortPullWithBackoff(nowMillis);
            return;
        }
        JsonObject reply = snapshot.get().result();
        long serverRevision = readLong(reply, "revision", syncedRevision);
        if (!consumePullEntries(reply)) {
            abortPullWithBackoff(nowMillis);
            return;
        }
        boolean more = reply.has("more") && reply.get("more").getAsBoolean();
        if (more) {
            int nextCursor = (int) readLong(reply, "next_cursor", 0L);
            int nextChunkOffset = (int) readLong(reply, "next_chunk_offset", 0L);
            startPull(pullTargetSinceRevision, nextCursor, nextChunkOffset);
            return;
        }
        finishPull(serverRevision, nowMillis);
    }

    private boolean consumePullEntries(JsonObject reply) {
        if (!reply.has("entries") || !reply.get("entries").isJsonArray()) return false;
        for (JsonElement element : reply.getAsJsonArray("entries")) {
            if (!element.isJsonObject()) return false;
            JsonObject item = element.getAsJsonObject();
            String scope = item.get("scope").getAsString();
            String key = item.get("key").getAsString();
            boolean deleted = item.has("deleted") && item.get("deleted").getAsBoolean();
            boolean chunked = item.has("chunked") && item.get("chunked").getAsBoolean();
            if (!chunked) {
                activeChunk = null;
                String payload = deleted || !item.has("payload") ? null : item.get("payload").getAsString();
                gatheredRemote.add(new RemoteEntry(scope, key, deleted, payload));
                continue;
            }
            if (!consumeChunkItem(scope, key, item)) return false;
        }
        return true;
    }

    private boolean consumeChunkItem(String scope, String key, JsonObject item) {
        long rev = readLong(item, "revision", 0L);
        int offset = (int) readLong(item, "chunk_offset", -1L);
        int totalChars = (int) readLong(item, "total_chars", -1L);
        boolean complete = item.has("chunk_complete") && item.get("chunk_complete").getAsBoolean();
        String piece = item.has("payload") ? item.get("payload").getAsString() : "";
        if (offset == 0) {
            activeChunk = new ChunkAssembly(scope, key, rev, totalChars);
        } else if (activeChunk == null || !activeChunk.scope.equals(scope) || !activeChunk.key.equals(key)
                || activeChunk.revision != rev || activeChunk.totalChars != totalChars
                || activeChunk.buffer.length() != offset) {
            return false;
        }
        activeChunk.buffer.append(piece);
        if (complete) {
            if (activeChunk.buffer.length() != totalChars) return false;
            gatheredRemote.add(new RemoteEntry(scope, key, false, activeChunk.buffer.toString()));
            activeChunk = null;
        }
        return true;
    }

    private void finishPull(long serverRevision, long nowMillis) {
        boolean firstPull = !initialSynced;
        boolean appliedAny = false;
        try {
            if (!gatheredRemote.isEmpty()) {
                applyRemoteToLocal(gatheredRemote);
                appliedAny = true;
            }
            if (firstPull && serverRevision == 0L && gatheredRemote.isEmpty()) {
                // 服务端权威库全新为空：不清空本地已有进度，保留空白基线以便随后将本地既有记录推送上去。
                syncedDigests.clear();
                observedStateVersions.clear();
                observedDesignRevision = -1L;
            } else {
                refreshObservedVersions();
            }
            syncedRevision = Math.max(syncedRevision, serverRevision);
            initialSynced = true;
            lastPullFinishedMillis = nowMillis;
            gatheredRemote.clear();
            activeChunk = null;
            phase = Phase.IDLE;
            if (appliedAny) {
                onRemoteApplied.run();
            }
        } catch (IOException | RuntimeException failure) {
            LOG.warn("合入服务端权威世界状态到本地失败，将在退避后重试", failure);
            abortPullWithBackoff(nowMillis);
        }
    }

    private void applyRemoteToLocal(List<RemoteEntry> entries) throws IOException {
        List<DocumentStore.SyncMutation> stateMutations = new ArrayList<>();
        List<DocumentStore.SyncMutation> designMutations = new ArrayList<>();
        for (RemoteEntry entry : entries) {
            DocKey docKey = new DocKey(entry.scope(), entry.key());
            String identity = identityForScope(entry.scope());
            DocumentStore.SyncMutation mutation = new DocumentStore.SyncMutation(
                    entry.scope(), identity, entry.key(), entry.deleted(), entry.payload());
            if (DesignStore.SCOPE.equals(entry.scope())) {
                designMutations.add(mutation);
            } else {
                stateMutations.add(mutation);
            }
            if (entry.deleted()) {
                syncedDigests.remove(docKey);
            } else {
                syncedDigests.put(docKey, digestOf(entry.payload()));
            }
        }
        if (!stateMutations.isEmpty()) {
            stateStore.applyMutations(stateMutations, WorldStateAuthority.MAX_DOCUMENT_CHARS);
        }
        if (!designMutations.isEmpty()) {
            designStore.applyMutations(designMutations, DesignLimits.MAX_DRAWING_BYTES);
        }
    }

    private void abortPullWithBackoff(long nowMillis) {
        gatheredRemote.clear();
        activeChunk = null;
        retryAfterMillis = nowMillis + RETRY_BACKOFF_MILLIS;
        phase = initialSynced ? Phase.IDLE : Phase.AWAITING_HANDSHAKE;
    }

    private boolean tryStartPush(long nowMillis) {
        if (!router.serverSupported(ServerLinkSession.WORLD_STATE_PUSH_OPERATION)) return false;
        Set<String> dirtyScopes = detectDirtyScopes(nowMillis);
        if (dirtyScopes.isEmpty()) return false;
        try {
            List<LocalMutation> changes = collectLocalChanges(dirtyScopes);
            if (changes.isEmpty()) {
                refreshObservedVersions();
                return false;
            }
            pendingPushes.clear();
            pendingPushes.addAll(buildPushPackets(changes));
            submitNextPushPacket();
            return true;
        } catch (IOException | RuntimeException failure) {
            LOG.warn("扫描本地世界状态增量失败，将在退避后重试", failure);
            retryAfterMillis = nowMillis + RETRY_BACKOFF_MILLIS;
            return false;
        }
    }

    private Set<String> detectDirtyScopes(long nowMillis) {
        Set<String> dirty = new LinkedHashSet<>();
        for (String scope : WorldStateAuthority.ALL_SCOPES) {
            if (DesignStore.SCOPE.equals(scope)) continue;
            long current = stateStore.scopeVersion(scope);
            Long seen = observedStateVersions.get(scope);
            if (seen == null || seen != current) {
                dirty.add(scope);
            }
        }
        if (lastDesignPollMillis == Long.MIN_VALUE || nowMillis - lastDesignPollMillis >= DESIGN_POLL_INTERVAL_MILLIS) {
            lastDesignPollMillis = nowMillis;
            try {
                long designRev = designStore.currentRevision();
                if (designRev != observedDesignRevision) {
                    dirty.add(DesignStore.SCOPE);
                }
            } catch (IOException unreadable) {
                LOG.debug("读取本地设计库版本号失败，本次跳过图纸同步检查", unreadable);
            }
        }
        return dirty;
    }

    private List<LocalMutation> collectLocalChanges(Set<String> scopes) throws IOException {
        List<LocalMutation> changes = new ArrayList<>();
        for (String scope : scopes) {
            DocumentStore target = DesignStore.SCOPE.equals(scope) ? designStore : stateStore;
            String identity = identityForScope(scope);
            int limit = DesignStore.SCOPE.equals(scope)
                    ? DesignLimits.MAX_DRAWING_BYTES : WorldStateAuthority.MAX_DOCUMENT_CHARS;
            List<String> keys = target.keys(scope, identity);
            Set<String> liveKeys = new LinkedHashSet<>(keys);
            for (String key : keys) {
                String payload = target.read(scope, identity, key, limit);
                if (payload == null) continue;
                String digest = digestOf(payload);
                DocKey docKey = new DocKey(scope, key);
                if (!digest.equals(syncedDigests.get(docKey))) {
                    changes.add(new LocalMutation(scope, key, false, payload, digest));
                }
            }
            for (DocKey known : List.copyOf(syncedDigests.keySet())) {
                if (known.scope().equals(scope) && !liveKeys.contains(known.key())) {
                    changes.add(new LocalMutation(scope, known.key(), true, null, null));
                }
            }
        }
        return changes;
    }

    private Deque<PushPacket> buildPushPackets(List<LocalMutation> changes) {
        Deque<PushPacket> packets = new ArrayDeque<>();
        JsonArray batch = new JsonArray();
        List<LocalMutation> batchCommitted = new ArrayList<>();
        int batchChars = 16;
        for (LocalMutation change : changes) {
            JsonObject whole = encodePushItem(change);
            int cost = whole.toString().length() + 1;
            if (cost <= MAX_PUSH_REQUEST_CHARS - 20) {
                // 同时受单包编码字符数与服务端单次推送条目上限（64 条）约束，避免超量合批被服务端拒收。
                if (!batch.isEmpty() && (batch.size() >= WorldStateSyncOps.MAX_ENTRIES_PER_PUSH
                        || batchChars + cost > MAX_PUSH_REQUEST_CHARS)) {
                    packets.addLast(wrapBatch(batch, batchCommitted));
                    batch = new JsonArray();
                    batchCommitted = new ArrayList<>();
                    batchChars = 16;
                }
                batch.add(whole);
                batchCommitted.add(change);
                batchChars += cost;
            } else {
                if (!batch.isEmpty()) {
                    packets.addLast(wrapBatch(batch, batchCommitted));
                    batch = new JsonArray();
                    batchCommitted = new ArrayList<>();
                    batchChars = 16;
                }
                appendChunkedPushPackets(packets, change);
            }
        }
        if (!batch.isEmpty()) {
            packets.addLast(wrapBatch(batch, batchCommitted));
        }
        return packets;
    }

    private static void appendChunkedPushPackets(Deque<PushPacket> packets, LocalMutation change) {
        String payload = change.payload();
        String uploadId = UUID.randomUUID().toString();
        List<String> slices = splitForJsonBudget(change.scope(), change.key(), uploadId, payload);
        int count = slices.size();
        for (int i = 0; i < count; i++) {
            JsonObject entry = new JsonObject();
            entry.addProperty("scope", change.scope());
            entry.addProperty("key", change.key());
            entry.addProperty("upload_id", uploadId);
            entry.addProperty("chunk_index", i);
            entry.addProperty("chunk_count", count);
            entry.addProperty("payload", slices.get(i));
            JsonArray arr = new JsonArray();
            arr.add(entry);
            JsonObject request = new JsonObject();
            request.add("entries", arr);
            // 仅在最后一片落盘成功后更新本地已同步指纹。
            List<LocalMutation> committed = (i == count - 1) ? List.of(change) : List.of();
            packets.addLast(new PushPacket(request, committed));
        }
    }

    private static List<String> splitForJsonBudget(String scope, String key, String uploadId, String payload) {
        List<String> slices = new ArrayList<>();
        int offset = 0;
        int total = payload.length();
        while (offset < total) {
            int low = 1;
            int high = total - offset;
            int best = 1;
            while (low <= high) {
                int mid = low + (high - low) / 2;
                String piece = payload.substring(offset, offset + mid);
                JsonObject probe = new JsonObject();
                probe.addProperty("scope", scope);
                probe.addProperty("key", key);
                probe.addProperty("upload_id", uploadId);
                probe.addProperty("chunk_index", 999);
                probe.addProperty("chunk_count", 999);
                probe.addProperty("payload", piece);
                if (probe.toString().length() + 24 <= MAX_PUSH_REQUEST_CHARS) {
                    best = mid;
                    low = mid + 1;
                } else {
                    high = mid - 1;
                }
            }
            slices.add(payload.substring(offset, offset + best));
            offset += best;
        }
        return slices;
    }

    private static PushPacket wrapBatch(JsonArray batch, List<LocalMutation> committed) {
        JsonObject request = new JsonObject();
        request.add("entries", batch);
        return new PushPacket(request, List.copyOf(committed));
    }

    private static JsonObject encodePushItem(LocalMutation change) {
        JsonObject item = new JsonObject();
        item.addProperty("scope", change.scope());
        item.addProperty("key", change.key());
        item.addProperty("deleted", change.deleted());
        if (!change.deleted()) {
            item.addProperty("payload", change.payload());
        }
        return item;
    }

    private void submitNextPushPacket() {
        PushPacket next = pendingPushes.pollFirst();
        if (next == null) {
            activePush = null;
            activeRequestId = null;
            refreshObservedVersions();
            phase = Phase.IDLE;
            return;
        }
        activePush = next;
        ClientRequest submitted = router.submit(ServerLinkSession.WORLD_STATE_PUSH_OPERATION, next.payload(), true);
        activeRequestId = submitted.id();
        phase = Phase.PUSHING;
    }

    private void settlePush(long nowMillis) {
        Optional<ClientRequest.Snapshot> snapshot = activeRequestId == null
                ? Optional.empty() : router.poll(activeRequestId);
        if (snapshot.isPresent() && !snapshot.get().settled()) return;
        activeRequestId = null;
        if (snapshot.isEmpty() || snapshot.get().status() != ClientRequest.Status.SUCCEEDED) {
            activePush = null;
            pendingPushes.clear();
            retryAfterMillis = nowMillis + RETRY_BACKOFF_MILLIS;
            phase = Phase.IDLE;
            return;
        }
        JsonObject reply = snapshot.get().result();
        long returnedRev = readLong(reply, "revision", syncedRevision);
        long applied = readLong(reply, "applied", 0L);
        // 只有服务端版本号恰好连续推进 applied 步时才安全前进游标；若中间夹杂了服务端并发写入，
        // 保留旧游标并立即触发增量拉取，绝不跳过并发变更。
        if (applied > 0L && returnedRev == syncedRevision + applied) {
            syncedRevision = returnedRev;
        } else if (returnedRev > syncedRevision + Math.max(0L, applied)) {
            lastPullFinishedMillis = Long.MIN_VALUE;
        }
        if (activePush != null) {
            for (LocalMutation committed : activePush.committed()) {
                DocKey docKey = new DocKey(committed.scope(), committed.key());
                if (committed.deleted()) {
                    syncedDigests.remove(docKey);
                } else {
                    syncedDigests.put(docKey, committed.digest());
                }
            }
        }
        activePush = null;
        submitNextPushPacket();
    }

    private void refreshObservedVersions() {
        for (String scope : WorldStateAuthority.ALL_SCOPES) {
            if (!DesignStore.SCOPE.equals(scope)) {
                observedStateVersions.put(scope, stateStore.scopeVersion(scope));
            }
        }
        try {
            observedDesignRevision = designStore.currentRevision();
        } catch (IOException unreadable) {
            LOG.debug("读取本地设计库版本基线失败，稍后重试", unreadable);
        }
    }

    private String identityForScope(String scope) {
        if (PainfulBlocks.SCOPE.equals(scope)) return PainfulBlocks.IDENTITY;
        if (DesignStore.SCOPE.equals(scope)) return DesignStore.INSTANCE;
        return worldKey;
    }

    private static long readLong(JsonObject object, String key, long fallback) {
        if (object == null || !object.has(key) || !object.get(key).isJsonPrimitive()) return fallback;
        try {
            return object.get(key).getAsLong();
        } catch (RuntimeException invalid) {
            return fallback;
        }
    }

    private static String digestOf(String text) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest((text == null ? "" : text).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }
}
