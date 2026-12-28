// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.server;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.maiwithu.maicraft.network.ProtocolJson;

/**
 * 世界状态同步协议（{@code world_state.sync} / {@code world_state.push}）的唯一事实源：
 * 同步作用域词汇表、作用域到文档库身份的映射、以及整条与分片条目的编解码。
 * 服务端下发与客户端解析、客户端推送与服务端接收都调这里，漏改一处即两端失配。
 *
 * <p>线格式字段名（{@code chunked} / {@code chunk_offset} / {@code total_chars} / {@code chunk_complete} /
 * {@code upload_id} / {@code chunk_index} / {@code chunk_count}）是两端约定，改动即失配。</p>
 */
public final class WorldStateSyncProtocol {

    /** 登录角色下载本人文档时只给世界和偏移量；上传必带条目，即使另外带了偏移量也要按写入处理。 */
    public static boolean download(JsonObject body) {
        return !body.has("entry");
    }

    /** 用整份正文核对各片是否来自同一次存档，避免把不同时间的读数拼成一份。 */
    public static String digestOf(String text) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest((text == null ? "" : text).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }

    public static final String SCOPE_WORLD_MEMORY = "world-memory";
    public static final String SCOPE_BUILDING_ARCHIVE = "building-archive";
    public static final String SCOPE_BUILDING_ARCHIVE_NAMES = "building-archive-names";
    public static final String SCOPE_MACHINE_ARCHIVE = "machine-archive";
    public static final String SCOPE_MACHINE_ARCHIVE_META = "machine-archive-meta";
    public static final String SCOPE_RESERVED_ITEMS = "reserved-items";
    public static final String SCOPE_PAINFUL_BLOCKS = "painful-blocks";
    public static final String SCOPE_DESIGN = "design";

    /** 允许在双端同步的全部底层文档作用域（顺序稳定，便于确定性分页）。 */
    public static final Set<String> ALL_SCOPES = Set.copyOf(new LinkedHashSet<>(List.of(
            SCOPE_WORLD_MEMORY,
            SCOPE_BUILDING_ARCHIVE,
            SCOPE_BUILDING_ARCHIVE_NAMES,
            SCOPE_MACHINE_ARCHIVE,
            SCOPE_MACHINE_ARCHIVE_META,
            SCOPE_RESERVED_ITEMS,
            SCOPE_PAINFUL_BLOCKS,
            SCOPE_DESIGN)));

    /** 预留作用域的协议简称别名：客户端请求传 reservations 时自动映射到底层 reserved-items。 */
    public static final String SCOPE_ALIAS_RESERVATIONS = "reservations";
    /** 吃过亏方块在文档库中的固定身份键（不分世界，跟着角色走）。 */
    public static final String PAINFUL_BLOCKS_IDENTITY = "body";
    /** 设计图纸在文档库中的固定身份键（按游戏实例共享，不按世界编号拆分）。 */
    public static final String DESIGN_IDENTITY = "instance";

    private WorldStateSyncProtocol() {}

    /**
     * 规范化客户端请求的作用域集合：省略或空集合表示同步全部白名单作用域；
     * 建筑档案与机器档案会自动附带各自的名册与版本作用域，确保双端快照可立即感知变化。
     */
    public static Set<String> normalizeScopes(Collection<String> requested) {
        if (requested == null || requested.isEmpty()) {
            return ALL_SCOPES;
        }
        Set<String> resolved = new LinkedHashSet<>();
        for (String raw : requested) {
            String normalized = normalizeSingleScope(raw);
            resolved.add(normalized);
            if (SCOPE_BUILDING_ARCHIVE.equals(normalized)) {
                resolved.add(SCOPE_BUILDING_ARCHIVE_NAMES);
            } else if (SCOPE_MACHINE_ARCHIVE.equals(normalized)) {
                resolved.add(SCOPE_MACHINE_ARCHIVE_META);
            }
        }
        return Set.copyOf(resolved);
    }

    /** 校验并标准化单个同步作用域名称，拒绝白名单以外的内部作用域。 */
    public static String normalizeSingleScope(String rawScope) {
        if (rawScope == null || rawScope.isBlank()) {
            throw new IllegalArgumentException("同步作用域不能为空");
        }
        String normalized = SCOPE_ALIAS_RESERVATIONS.equals(rawScope) ? SCOPE_RESERVED_ITEMS : rawScope;
        if (!ALL_SCOPES.contains(normalized)) {
            throw new IllegalArgumentException("不支持的同步作用域：" + rawScope);
        }
        return normalized;
    }

    /**
     * 同步作用域到文档库身份的映射：吃过亏方块与设计图纸不分世界（分别跟着角色与游戏实例走），
     * 其余作用域按世界编号分开存；两端写底层文档库时都必须走这一份，身份错开即双端各存一份互不可见。
     */
    public static String identityForScope(String scope, String worldKey) {
        if (SCOPE_PAINFUL_BLOCKS.equals(scope)) {
            return PAINFUL_BLOCKS_IDENTITY;
        }
        if (SCOPE_DESIGN.equals(scope)) {
            return DESIGN_IDENTITY;
        }
        return worldKey;
    }

    /** 服务端下发的一条整条条目（{@code world_state.sync} 响应里的非分片项）。 */
    public static JsonObject encodeSyncItem(String scope, String key, long revision,
                                            boolean deleted, String payload) {
        JsonObject item = new JsonObject();
        item.addProperty("scope", scope);
        item.addProperty("key", key);
        item.addProperty("revision", revision);
        item.addProperty("deleted", deleted);
        if (!deleted && payload != null) {
            item.addProperty("payload", payload);
        }
        return item;
    }

    /** 一片按下发预算切开的整条条目：编码结果、续读偏移与是否已到文档末尾。 */
    public record EncodedChunk(JsonObject json, int nextOffset, boolean complete) {}

    /**
     * 服务端把一条放不进单页预算的文档按字符预算切开下发：在续读偏移处按 JSON 转义后的真实开销
     * 二分寻找能装进单页的最大长度，确保最终包绝不超限，也绝不截断任何字符。
     */
    public static EncodedChunk encodeSyncChunk(String scope, String key, long revision,
                                               String payload, int chunkOffset, int pageChars) {
        String text = payload == null ? "" : payload;
        int totalChars = text.length();
        if (chunkOffset < 0 || chunkOffset > totalChars) {
            throw new IllegalArgumentException("chunk_offset 超出文档长度");
        }
        int low = 1;
        int high = Math.min(pageChars, Math.max(1, totalChars - chunkOffset));
        int bestLength = 1;
        while (low <= high) {
            int mid = low + (high - low) / 2;
            int end = Math.min(totalChars, chunkOffset + mid);
            JsonObject candidate = buildSyncChunkJson(scope, key, revision,
                    text.substring(chunkOffset, end), chunkOffset, totalChars, end >= totalChars);
            if (candidate.toString().length() + 1 <= pageChars) {
                bestLength = end - chunkOffset;
                low = mid + 1;
            } else {
                high = mid - 1;
            }
        }
        int nextOffset = Math.min(totalChars, chunkOffset + bestLength);
        // 物品写法里的补充字符跨包时也要完整，分开的代理对经网络编码会变成问号。
        if (nextOffset < totalChars && Character.isHighSurrogate(text.charAt(nextOffset - 1))) nextOffset--;
        if (nextOffset == chunkOffset && chunkOffset < totalChars) throw new IllegalArgumentException("分片预算太小");
        boolean complete = nextOffset >= totalChars;
        JsonObject chunkJson = buildSyncChunkJson(scope, key, revision,
                text.substring(chunkOffset, nextOffset), chunkOffset, totalChars, complete);
        return new EncodedChunk(chunkJson, nextOffset, complete);
    }

    /** 服务端下发的一片分片条目的 JSON。 */
    private static JsonObject buildSyncChunkJson(String scope, String key, long revision, String piece,
                                                 int chunkOffset, int totalChars, boolean complete) {
        JsonObject item = new JsonObject();
        item.addProperty("scope", scope);
        item.addProperty("key", key);
        item.addProperty("revision", revision);
        item.addProperty("deleted", false);
        item.addProperty("payload", piece);
        item.addProperty("chunked", true);
        item.addProperty("chunk_offset", chunkOffset);
        item.addProperty("total_chars", totalChars);
        item.addProperty("chunk_complete", complete);
        return item;
    }

    /** 客户端解析出的一条拉取条目：分片项只带正文切片，整条项带完整正文或删除墓碑。 */
    public record SyncItem(String scope, String key, long revision, boolean deleted, boolean chunked,
                           int chunkOffset, int totalChars, boolean chunkComplete, String payload) {}

    /** 客户端按线格式解析一条 {@code world_state.sync} 响应条目；缺省字段按协议默认值补齐。 */
    public static SyncItem decodeSyncItem(JsonObject item) {
        String payload = item.has("payload") ? item.get("payload").getAsString() : null;
        return new SyncItem(
                item.get("scope").getAsString(),
                item.get("key").getAsString(),
                readLong(item, "revision", 0L),
                item.has("deleted") && item.get("deleted").getAsBoolean(),
                item.has("chunked") && item.get("chunked").getAsBoolean(),
                (int) readLong(item, "chunk_offset", -1L),
                (int) readLong(item, "total_chars", -1L),
                item.has("chunk_complete") && item.get("chunk_complete").getAsBoolean(),
                payload);
    }

    /** 客户端推送的一条整条变更（{@code world_state.push} 请求里的非分片项）。 */
    public static JsonObject encodePushItem(String scope, String key, boolean deleted, String payload) {
        JsonObject item = new JsonObject();
        item.addProperty("scope", scope);
        item.addProperty("key", key);
        item.addProperty("deleted", deleted);
        if (!deleted) {
            item.addProperty("payload", payload);
        }
        return item;
    }

    /** 客户端推送的一片分片条目的 JSON：同一上传编号下按片序号拼回完整文档。 */
    public static JsonObject encodePushChunk(String scope, String key, String uploadId,
                                             int chunkIndex, int chunkCount, String piece) {
        JsonObject entry = new JsonObject();
        entry.addProperty("scope", scope);
        entry.addProperty("key", key);
        entry.addProperty("upload_id", uploadId);
        entry.addProperty("chunk_index", chunkIndex);
        entry.addProperty("chunk_count", chunkCount);
        entry.addProperty("payload", piece);
        return entry;
    }

    /**
     * 客户端把放不进单包预算的推送正文按片切开：每片连同分片信封一起按 JSON 编码后的真实开销
     * 二分寻找能装进单包的最大长度，确保单包请求体不超限，也绝不截断任何字符。
     */
    public static List<String> splitPushPayload(String scope, String key, String uploadId,
                                                String payload, int budgetChars) {
        List<String> slices = new ArrayList<>();
        int offset = 0;
        int total = payload.length();
        while (offset < total) {
            int low = 1;
            int high = Math.min(budgetChars, total - offset);
            int best = 1;
            while (low <= high) {
                int mid = low + (high - low) / 2;
                String piece = payload.substring(offset, offset + mid);
                JsonObject probe = encodePushChunk(scope, key, uploadId, 999, 999, piece);
                if (probe.toString().length() + 24 <= budgetChars) {
                    best = mid;
                    low = mid + 1;
                } else {
                    high = mid - 1;
                }
            }
            // 与下发分片一样，物品名中的补充字符不能切成两个半字。
            if (offset + best < total && Character.isHighSurrogate(payload.charAt(offset + best - 1))) best--;
            if (best == 0) throw new IllegalArgumentException("分片预算太小");
            slices.add(payload.substring(offset, offset + best));
            offset += best;
        }
        return slices;
    }

    /** 服务端解析出的一条推送变更：带上传编号时是分片暂存，不带时是整条写入或删除墓碑。 */
    public record PushItem(String scope, String key, String uploadId,
                           int chunkIndex, int chunkCount, boolean deleted, String payload) {}

    /** 服务端按线格式解析一条 {@code world_state.push} 请求条目；缺少必填字段或类型不对时拒绝。 */
    public static PushItem decodePushItem(JsonObject entry) {
        String scope = requireText(entry, "scope", 128);
        String key = requireText(entry, "key", 256);
        if (entry.has("upload_id")) {
            return new PushItem(scope, key, requireText(entry, "upload_id", 128),
                    requireNonNegativeInt(entry, "chunk_index"), requireNonNegativeInt(entry, "chunk_count"),
                    false, requirePayload(entry));
        }
        boolean deleted = entry.has("deleted") && ProtocolJson.bool(entry, "deleted");
        return new PushItem(scope, key, null, -1, -1, deleted, deleted ? null : requirePayload(entry));
    }

    private static long readLong(JsonObject object, String key, long fallback) {
        if (object == null || !object.has(key) || !object.get(key).isJsonPrimitive()) return fallback;
        try {
            return object.get(key).getAsLong();
        } catch (RuntimeException invalid) {
            return fallback;
        }
    }

    private static int requireNonNegativeInt(JsonObject object, String key) {
        long value = ProtocolJson.number(object, key);
        if (value < 0L || value > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(key + " 超出有效非负整数范围");
        }
        return (int) value;
    }

    private static String requireText(JsonObject object, String key, int maxLength) {
        JsonElement field = object.get(key);
        if (field == null || !field.isJsonPrimitive() || !field.getAsJsonPrimitive().isString()) {
            throw new IllegalArgumentException("缺少字符串字段：" + key);
        }
        String text = field.getAsString();
        if (text.isBlank() || text.length() > maxLength) {
            throw new IllegalArgumentException("字段不合法：" + key);
        }
        return text;
    }

    private static String requirePayload(JsonObject object) {
        JsonElement field = object.get("payload");
        if (field == null || !field.isJsonPrimitive() || !field.getAsJsonPrimitive().isString()) {
            throw new IllegalArgumentException("非删除条目必须提供字符串 payload");
        }
        return field.getAsString();
    }
}
