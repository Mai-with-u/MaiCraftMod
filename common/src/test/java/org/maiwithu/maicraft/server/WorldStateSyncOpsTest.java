// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.maiwithu.maicraft.network.ServerOperationException;

/** 服务端世界状态权威中枢与同步操作集的离线测试：覆盖增量、删除墓碑、超大文档分片不截断与权限校验。 */
class WorldStateSyncOpsTest {

    private static final String WORLD_ID = "a".repeat(64);
    private static final UUID PLAYER_ID = UUID.fromString("11111111-2222-3333-4444-555555555555");

    /** 内存版权威存储替身：按严格单调递增版本号记录文档与删除墓碑，供服务端协议单测使用。 */
    private static final class MemoryAuthorityStorage implements WorldStateAuthority.Storage {
        private record Key(String scope, String key) {}

        private long revision;
        private final Map<Key, WorldStateAuthority.Entry> entries = new LinkedHashMap<>();

        @Override
        public long reconcile() {
            return revision;
        }

        @Override
        public WorldStateAuthority.SyncSnapshot readSince(long sinceRevision, String worldId, Set<String> scopes) {
            List<WorldStateAuthority.Entry> matched = new ArrayList<>();
            for (WorldStateAuthority.Entry entry : entries.values()) {
                if (!scopes.contains(entry.scope())) continue;
                if (sinceRevision <= 0L) {
                    if (!entry.deleted()) matched.add(entry);
                } else if (entry.revision() > sinceRevision) {
                    matched.add(entry);
                }
            }
            matched.sort((left, right) -> Long.compare(left.revision(), right.revision()));
            return new WorldStateAuthority.SyncSnapshot(revision, matched);
        }

        @Override
        public long applyMutations(String worldId, List<WorldStateAuthority.Mutation> mutations) {
            for (WorldStateAuthority.Mutation mutation : mutations) {
                revision++;
                entries.put(new Key(mutation.scope(), mutation.key()),
                        new WorldStateAuthority.Entry(mutation.scope(), mutation.key(),
                                revision, mutation.deleted(), mutation.deleted() ? null : mutation.payload()));
            }
            return revision;
        }
    }

    @Test
    void 增量同步按版本号返回变更与删除墓碑_全量只返回存活文档(@TempDir Path temp) throws IOException {
        WorldStateAuthority authority = authority(temp);
        long rev1 = authority.applyMutations(List.of(
                new WorldStateAuthority.Mutation(WorldStateAuthority.SCOPE_WORLD_MEMORY, "memory", false, "{\"v\":1}"),
                new WorldStateAuthority.Mutation(WorldStateAuthority.SCOPE_RESERVED_ITEMS, "reservations", false, "{\"r\":1}")));
        assertEquals(2L, rev1);

        long rev2 = authority.applyMutations(List.of(
                new WorldStateAuthority.Mutation(WorldStateAuthority.SCOPE_RESERVED_ITEMS, "reservations", true, null)));
        assertEquals(3L, rev2);

        // since_revision=0 全量拉取：只返回存活的世界记忆，不返回已删除预留墓碑。
        JsonObject fullRequest = new JsonObject();
        fullRequest.addProperty("since_revision", 0);
        JsonObject fullReply = WorldStateSyncOps.buildSyncReply(authority, fullRequest, WorldStateSyncOps.PAGE_CHARS);
        assertEquals(3L, fullReply.get("revision").getAsLong());
        assertEquals(WORLD_ID, fullReply.get("world_id").getAsString());
        assertFalse(fullReply.get("more").getAsBoolean());
        assertEquals(1, fullReply.getAsJsonArray("entries").size());
        assertEquals(WorldStateAuthority.SCOPE_WORLD_MEMORY,
                fullReply.getAsJsonArray("entries").get(0).getAsJsonObject().get("scope").getAsString());

        // since_revision=2 增量拉取并携带别名 reservations：命中删除墓碑。
        JsonObject deltaRequest = new JsonObject();
        deltaRequest.addProperty("since_revision", rev1);
        JsonArray scopes = new JsonArray();
        scopes.add(WorldStateAuthority.SCOPE_ALIAS_RESERVATIONS);
        deltaRequest.add("scopes", scopes);
        JsonObject deltaReply = WorldStateSyncOps.buildSyncReply(authority, deltaRequest, WorldStateSyncOps.PAGE_CHARS);
        assertEquals(1, deltaReply.getAsJsonArray("entries").size());
        JsonObject tomb = deltaReply.getAsJsonArray("entries").get(0).getAsJsonObject();
        assertEquals(WorldStateAuthority.SCOPE_RESERVED_ITEMS, tomb.get("scope").getAsString());
        assertTrue(tomb.get("deleted").getAsBoolean());
    }

    @Test
    void 单条超大文档自动安全分片且拼回后逐字一致绝不截断(@TempDir Path temp) throws IOException {
        WorldStateAuthority authority = authority(temp);
        // 含大量引号、反斜杠与中文，测试 JSON 转义膨胀下依然严格遵守单页预算且不截断。
        StringBuilder large = new StringBuilder("{\"notes\":[");
        for (int i = 0; i < 160; i++) {
            if (i > 0) large.append(',');
            large.append("\"地标#").append(i).append("\\\"位置\\n记录\"");
        }
        large.append("]}");
        String original = large.toString();
        authority.applyMutations(List.of(
                new WorldStateAuthority.Mutation(WorldStateAuthority.SCOPE_WORLD_MEMORY, "memory", false, original),
                new WorldStateAuthority.Mutation(WorldStateAuthority.SCOPE_PAINFUL_BLOCKS, "blocks", false, "{\"blocks\":[]}")));

        int smallPageChars = 512;
        int cursor = 0;
        int chunkOffset = 0;
        int pages = 0;
        StringBuilder reassembled = new StringBuilder();
        boolean sawPainfulBlocks = false;
        while (true) {
            JsonObject req = new JsonObject();
            req.addProperty("since_revision", 0);
            if (cursor > 0) req.addProperty("cursor", cursor);
            if (chunkOffset > 0) req.addProperty("chunk_offset", chunkOffset);
            JsonObject reply = WorldStateSyncOps.buildSyncReply(authority, req, smallPageChars);
            pages++;
            JsonArray entries = reply.getAsJsonArray("entries");
            assertFalse(entries.isEmpty(), "每页必须至少取得推进");
            for (var element : entries) {
                JsonObject item = element.getAsJsonObject();
                assertTrue(item.toString().length() <= smallPageChars, "单条或单片编码不得突破单页预算");
                String scope = item.get("scope").getAsString();
                if (WorldStateAuthority.SCOPE_WORLD_MEMORY.equals(scope)) {
                    assertTrue(item.get("chunked").getAsBoolean());
                    assertEquals(reassembled.length(), item.get("chunk_offset").getAsInt());
                    assertEquals(original.length(), item.get("total_chars").getAsInt());
                    reassembled.append(item.get("payload").getAsString());
                } else if (WorldStateAuthority.SCOPE_PAINFUL_BLOCKS.equals(scope)) {
                    sawPainfulBlocks = true;
                }
            }
            if (!reply.get("more").getAsBoolean()) break;
            cursor = reply.get("next_cursor").getAsInt();
            chunkOffset = reply.has("next_chunk_offset") ? reply.get("next_chunk_offset").getAsInt() : 0;
            assertTrue(pages < 200, "分页续传必须收敛");
        }

        assertTrue(pages >= 5, "超大文档应被拆成多片下发");
        assertEquals(original, reassembled.toString(), "拼回后的大文档必须与原文逐字一致");
        assertTrue(sawPainfulBlocks, "超大文档之后的下一条文档也必须完整送达");
    }

    @Test
    void 推送支持分片原子入库并在非法作用域或不一致分片时拒绝(@TempDir Path temp) throws IOException {
        WorldStateAuthority authority = authority(temp);
        String uploadId = UUID.randomUUID().toString();
        String partA = "{\"part\":\"alpha\",";
        String partB = "\"end\":true}";

        JsonObject chunk0 = pushChunkRequest(uploadId, WorldStateAuthority.SCOPE_WORLD_MEMORY, "memory", 0, 2, partA);
        JsonObject reply0 = WorldStateSyncOps.applyPushRequest(authority, PLAYER_ID, chunk0);
        assertEquals(0L, reply0.get("revision").getAsLong(), "未收齐分片前不递增权威版本");
        assertEquals(0, reply0.get("applied").getAsInt());
        assertTrue(reply0.get("staged").getAsBoolean());

        JsonObject chunk1 = pushChunkRequest(uploadId, WorldStateAuthority.SCOPE_WORLD_MEMORY, "memory", 1, 2, partB);
        JsonObject reply1 = WorldStateSyncOps.applyPushRequest(authority, PLAYER_ID, chunk1);
        assertEquals(1L, reply1.get("revision").getAsLong());
        assertEquals(1, reply1.get("applied").getAsInt());
        assertFalse(reply1.get("staged").getAsBoolean());

        WorldStateAuthority.SyncSnapshot snapshot = authority.readSince(0L, Set.of(WorldStateAuthority.SCOPE_WORLD_MEMORY));
        assertEquals(1, snapshot.entries().size());
        assertEquals(partA + partB, snapshot.entries().getFirst().payload());

        // 白名单之外的作用域必须拒绝。
        JsonObject badScopeEntry = new JsonObject();
        badScopeEntry.addProperty("scope", "event-journal");
        badScopeEntry.addProperty("key", "self");
        badScopeEntry.addProperty("payload", "{}");
        JsonArray badEntries = new JsonArray();
        badEntries.add(badScopeEntry);
        JsonObject badRequest = new JsonObject();
        badRequest.add("entries", badEntries);
        assertThrows(ServerOperationException.class,
                () -> WorldStateSyncOps.applyPushRequest(authority, PLAYER_ID, badRequest));

        // 断线清理未完成分片后，同一 upload_id 可重新发起干净上传。
        String unfinishedId = UUID.randomUUID().toString();
        assertThrows(ServerOperationException.class, () -> WorldStateSyncOps.applyPushRequest(authority, PLAYER_ID,
                pushChunkRequest(unfinishedId, "goal-runs", "unfinished", 0, 2, "{")));
        WorldStateSyncOps.applyPushRequest(authority, PLAYER_ID,
                pushChunkRequest(unfinishedId, WorldStateAuthority.SCOPE_WORLD_MEMORY, "memory", 0, 2, "{"));
        authority.clearStagedFor(PLAYER_ID);
        JsonObject restart = WorldStateSyncOps.applyPushRequest(authority, PLAYER_ID,
                pushChunkRequest(unfinishedId, WorldStateAuthority.SCOPE_PAINFUL_BLOCKS, "blocks", 0, 2, "{\"blocks\":"));
        assertTrue(restart.get("staged").getAsBoolean());
    }

    @Test
    void 作用域规范化自动附带建筑与机器档案元数据作用域() {
        Set<String> buildingScopes = WorldStateAuthority.normalizeScopes(List.of(WorldStateAuthority.SCOPE_BUILDING_ARCHIVE));
        assertTrue(buildingScopes.contains(WorldStateAuthority.SCOPE_BUILDING_ARCHIVE));
        assertTrue(buildingScopes.contains(WorldStateAuthority.SCOPE_BUILDING_ARCHIVE_NAMES));

        Set<String> machineScopes = WorldStateAuthority.normalizeScopes(List.of(WorldStateAuthority.SCOPE_MACHINE_ARCHIVE));
        assertTrue(machineScopes.contains(WorldStateAuthority.SCOPE_MACHINE_ARCHIVE));
        assertTrue(machineScopes.contains(WorldStateAuthority.SCOPE_MACHINE_ARCHIVE_META));
    }

    @Test
    void 超出整型上限或负数的分页与分片参数被安全拒绝不溢出(@TempDir Path temp) {
        WorldStateAuthority authority = authority(temp);
        long overflow = (long) Integer.MAX_VALUE + 100L;

        JsonObject badCursor = new JsonObject();
        badCursor.addProperty("cursor", overflow);
        assertThrows(ServerOperationException.class,
                () -> WorldStateSyncOps.buildSyncReply(authority, badCursor, WorldStateSyncOps.PAGE_CHARS));

        JsonObject negativeCursor = new JsonObject();
        negativeCursor.addProperty("cursor", -1L);
        assertThrows(ServerOperationException.class,
                () -> WorldStateSyncOps.buildSyncReply(authority, negativeCursor, WorldStateSyncOps.PAGE_CHARS));

        JsonObject badOffset = new JsonObject();
        badOffset.addProperty("chunk_offset", overflow);
        assertThrows(ServerOperationException.class,
                () -> WorldStateSyncOps.buildSyncReply(authority, badOffset, WorldStateSyncOps.PAGE_CHARS));

        JsonObject overflowChunk = new JsonObject();
        overflowChunk.addProperty("scope", WorldStateAuthority.SCOPE_WORLD_MEMORY);
        overflowChunk.addProperty("key", "memory");
        overflowChunk.addProperty("upload_id", UUID.randomUUID().toString());
        overflowChunk.addProperty("chunk_index", overflow);
        overflowChunk.addProperty("chunk_count", 2);
        overflowChunk.addProperty("payload", "{}");
        JsonArray entries = new JsonArray();
        entries.add(overflowChunk);
        JsonObject badPush = new JsonObject();
        badPush.add("entries", entries);
        assertThrows(ServerOperationException.class,
                () -> WorldStateSyncOps.applyPushRequest(authority, PLAYER_ID, badPush));
    }

    private static WorldStateAuthority authority(Path temp) {
        return new WorldStateAuthority(
                WorldStateAuthority.defaultStateFile(temp),
                WorldStateAuthority.defaultDesignsFile(temp),
                WORLD_ID,
                new MemoryAuthorityStorage());
    }

    private static JsonObject pushChunkRequest(String uploadId, String scope, String key,
                                               int index, int count, String piece) {
        JsonObject item = new JsonObject();
        item.addProperty("scope", scope);
        item.addProperty("key", key);
        item.addProperty("upload_id", uploadId);
        item.addProperty("chunk_index", index);
        item.addProperty("chunk_count", count);
        item.addProperty("payload", piece);
        JsonArray entries = new JsonArray();
        entries.add(item);
        JsonObject request = new JsonObject();
        request.add("entries", entries);
        return request;
    }
}
