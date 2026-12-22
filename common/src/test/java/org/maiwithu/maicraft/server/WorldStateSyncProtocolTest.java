// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.server.WorldStateSyncProtocol.EncodedChunk;
import org.maiwithu.maicraft.server.WorldStateSyncProtocol.PushItem;
import org.maiwithu.maicraft.server.WorldStateSyncProtocol.SyncItem;

/**
 * 世界状态同步协议编解码的离线测试：核对两端编解码互为逆运算——
 * 服务端分片下发经客户端解析拼回与原文逐字一致，客户端分片推送经服务端解析暂存拼回同样逐字一致。
 */
class WorldStateSyncProtocolTest {

    private static final UUID PLAYER_ID = UUID.fromString("11111111-2222-3333-4444-555555555555");

    /** 内存版权威存储替身：按严格单调递增版本号记录文档与删除墓碑，供推送分片拼回核对使用。 */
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
                if (scopes.contains(entry.scope()) && entry.revision() > sinceRevision) {
                    matched.add(entry);
                }
            }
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

    /** 含大量引号、反斜杠与中文的测试正文：JSON 转义膨胀下编解码仍须逐字往返。 */
    private static String escapedSample() {
        StringBuilder sample = new StringBuilder("{\"notes\":[");
        for (int i = 0; i < 40; i++) {
            if (i > 0) sample.append(',');
            sample.append("\"地标#").append(i).append("\\\"位置\\n记录\"");
        }
        return sample.append("]}").toString();
    }

    @Test
    void 服务端整条下发经客户端解析还原出原文与各字段() {
        String payload = escapedSample();
        JsonObject json = WorldStateSyncProtocol.encodeSyncItem(
                WorldStateSyncProtocol.SCOPE_WORLD_MEMORY, "memory", 7L, false, payload);
        SyncItem item = WorldStateSyncProtocol.decodeSyncItem(json);
        assertEquals(WorldStateSyncProtocol.SCOPE_WORLD_MEMORY, item.scope());
        assertEquals("memory", item.key());
        assertEquals(7L, item.revision());
        assertFalse(item.deleted());
        assertFalse(item.chunked());
        assertEquals(payload, item.payload());

        JsonObject tomb = WorldStateSyncProtocol.encodeSyncItem(
                WorldStateSyncProtocol.SCOPE_RESERVED_ITEMS, "reservations", 8L, true, null);
        SyncItem tombItem = WorldStateSyncProtocol.decodeSyncItem(tomb);
        assertTrue(tombItem.deleted());
        assertNull(tombItem.payload());
    }

    @Test
    void 服务端分片下发经客户端逐片解析拼回与原文逐字一致() {
        String original = escapedSample() + "𠮷".repeat(1024);
        int pageChars = 512;
        int offset = 0;
        int pages = 0;
        StringBuilder reassembled = new StringBuilder();
        while (true) {
            EncodedChunk chunk = WorldStateSyncProtocol.encodeSyncChunk(
                    WorldStateSyncProtocol.SCOPE_WORLD_MEMORY, "memory", 3L, original, offset, pageChars);
            assertTrue(chunk.json().toString().length() + 1 <= pageChars, "单片编码不得突破单页预算");
            SyncItem item = WorldStateSyncProtocol.decodeSyncItem(chunk.json());
            assertTrue(item.chunked());
            assertEquals(reassembled.length(), item.chunkOffset(), "续读偏移必须与已拼回长度衔接");
            assertEquals(original.length(), item.totalChars());
            assertFalse(item.deleted());
            // 每片都要单独经过网络编码，不能等拼好才检查补充字符是否被截成半个。
            assertTrue(StandardCharsets.UTF_8.newEncoder().canEncode(item.payload()));
            reassembled.append(item.payload());
            pages++;
            if (item.chunkComplete()) {
                assertEquals(original.length(), item.chunkOffset() + item.payload().length());
                break;
            }
            offset = chunk.nextOffset();
            assertTrue(pages < 200, "分片续传必须收敛");
        }
        assertTrue(pages > 1, "超预算文档应被拆成多片下发");
        assertEquals(original, reassembled.toString(), "客户端拼回的大文档必须与原文逐字一致");
    }

    @Test
    void 客户端整条推送经服务端解析还原出原文与删除标记() {
        String payload = escapedSample();
        PushItem item = WorldStateSyncProtocol.decodePushItem(
                WorldStateSyncProtocol.encodePushItem(WorldStateSyncProtocol.SCOPE_WORLD_MEMORY, "memory", false, payload));
        assertEquals(WorldStateSyncProtocol.SCOPE_WORLD_MEMORY, item.scope());
        assertEquals("memory", item.key());
        assertNull(item.uploadId());
        assertFalse(item.deleted());
        assertEquals(payload, item.payload());

        PushItem tomb = WorldStateSyncProtocol.decodePushItem(
                WorldStateSyncProtocol.encodePushItem(WorldStateSyncProtocol.SCOPE_RESERVED_ITEMS, "r", true, null));
        assertTrue(tomb.deleted());
        assertNull(tomb.payload());
    }

    @Test
    void 客户端分片推送经服务端逐片解析暂存拼回与原文逐字一致() {
        String original = escapedSample() + "𠮷".repeat(1024);
        WorldStateAuthority authority = new WorldStateAuthority(
                Path.of("unused-state.sqlite"), Path.of("unused-designs.sqlite"),
                "world", new MemoryAuthorityStorage());
        String uploadId = UUID.randomUUID().toString();
        List<String> slices = WorldStateSyncProtocol.splitPushPayload(
                WorldStateSyncProtocol.SCOPE_WORLD_MEMORY, "memory", uploadId, original, 512);
        assertTrue(slices.size() > 1, "超预算推送正文应被拆成多片");
        int joined = 0;
        for (int i = 0; i < slices.size(); i++) {
            PushItem item = WorldStateSyncProtocol.decodePushItem(
                    WorldStateSyncProtocol.encodePushChunk(WorldStateSyncProtocol.SCOPE_WORLD_MEMORY,
                            "memory", uploadId, i, slices.size(), slices.get(i)));
            assertEquals(uploadId, item.uploadId());
            assertEquals(i, item.chunkIndex());
            assertEquals(slices.size(), item.chunkCount());
            assertEquals(slices.get(i), item.payload());
            assertTrue(StandardCharsets.UTF_8.newEncoder().canEncode(item.payload()));
            joined += item.payload().length();
        }
        assertEquals(original.length(), joined);

        // 逐片交给服务端暂存，收齐最后一片时必须原样入库。
        for (int i = 0; i < slices.size(); i++) {
            Optional<WorldStateAuthority.Mutation> mutation =
                    authority.stageChunk(PLAYER_ID, uploadId, WorldStateSyncProtocol.SCOPE_WORLD_MEMORY,
                            "memory", i, slices.size(), slices.get(i));
            if (i < slices.size() - 1) {
                assertTrue(mutation.isEmpty(), "未收齐前不得提前入库");
            } else {
                assertEquals(original, mutation.get().payload(), "服务端拼回的大文档必须与原文逐字一致");
            }
        }
    }

    @Test
    void 作用域身份映射两端取同一份_吃亏方块与图纸不分世界其余按世界编号() {
        assertEquals(WorldStateSyncProtocol.PAINFUL_BLOCKS_IDENTITY,
                WorldStateSyncProtocol.identityForScope(WorldStateSyncProtocol.SCOPE_PAINFUL_BLOCKS, "world-a"));
        assertEquals(WorldStateSyncProtocol.DESIGN_IDENTITY,
                WorldStateSyncProtocol.identityForScope(WorldStateSyncProtocol.SCOPE_DESIGN, "world-a"));
        assertEquals("world-a", WorldStateSyncProtocol.identityForScope(WorldStateSyncProtocol.SCOPE_WORLD_MEMORY, "world-a"));
    }
}
