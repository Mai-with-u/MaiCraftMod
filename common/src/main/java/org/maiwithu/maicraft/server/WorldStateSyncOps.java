// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.server;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiFunction;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.maiwithu.maicraft.network.ProtocolJson;
import org.maiwithu.maicraft.network.ServerOperationException;

/**
 * 世界状态双端增量同步的服务端操作集：提供只读拉取（{@code world_state.sync}）与写入推送（{@code world_state.push}）。
 *
 * <p>单页拉取按 JSON 编码后的真实字符预算严格分页；当单条文档正文超过单页预算时自动拆片并带回
 * {@code next_cursor} 与 {@code next_chunk_offset}，客户端连续续读拼齐后再落盘，绝不截断任何数据。
 * 写入推送校验角色账号准入权限，并支持小文档合并提交与超大文档分片原子入库。</p>
 */
public final class WorldStateSyncOps {

    /** 只读拉取操作编号：按版本号拉取权威文档变更与删除墓碑。 */
    public static final String SYNC_OPERATION = "world_state.sync";
    /** 写入推送操作编号：将客户端本地变更原子写入权威库并推进版本号。 */
    public static final String PUSH_OPERATION = "world_state.push";
    /** 只交换本次登录角色的经验，公共作用域不能指定其他角色的存档。 */
    public static final String EXPERIENCE_OPERATION = "world_state.experience";
    /** 补传开箱、夜休与扩展动作尝试时，也必须能保留每次尝试实际花费的时间、损耗与结局。 */
    public static final int EXPERIENCE_VERSION = 3;
    /** 登录角色的未完成目标仅在本人交接时传送。 */
    public static final String GOALS_OPERATION = "world_state.goals";
    public static final int GOALS_VERSION = 1;
    /** 双端同步协议版本号。 */
    public static final int VERSION = 1;

    /** 单页响应条目的 JSON 编码字符上限：协议信封上限为 65536 字，留出充足的外层信封与字段余量。 */
    public static final int PAGE_CHARS = 38_000;
    /** 单次推送请求允许提交的条目上限。 */
    public static final int MAX_ENTRIES_PER_PUSH = 64;

    private WorldStateSyncOps() {}

    /** 返回向操作注册表登记的只读拉取处理器。 */
    public static BiFunction<ServerPlayer, JsonObject, JsonObject> syncOperation() {
        return (player, request) -> {
            WorldStateAuthority authority = requireAuthorizedAuthority(player);
            return buildSyncReply(authority, request, PAGE_CHARS);
        };
    }

    /** 返回向操作注册表登记的写入推送处理器。 */
    public static BiFunction<ServerPlayer, JsonObject, JsonObject> pushOperation() {
        return (player, request) -> {
            WorldStateAuthority authority = requireAuthorizedAuthority(player);
            return applyPushRequest(authority, player.getUUID(), request);
        };
    }

    /** 构造一页 {@code world_state.sync} 响应（供处理器与离线单测直接调用）。 */
    public static JsonObject buildSyncReply(WorldStateAuthority authority, JsonObject request, int pageChars) {
        if (pageChars < 256) {
            throw new IllegalArgumentException("分页预算过小：" + pageChars);
        }
        long sinceRevision = optionalNonNegativeLong(request, "since_revision", 0L);
        int cursor = optionalNonNegativeInt(request, "cursor", 0);
        int chunkOffset = optionalNonNegativeInt(request, "chunk_offset", 0);
        Set<String> scopes = parseRequestedScopes(request);
        WorldStateAuthority.SyncSnapshot snapshot;
        try {
            snapshot = authority.readSince(sinceRevision, scopes);
        } catch (IllegalArgumentException invalid) {
            throw ServerOperationException.notApplied("bad_request", invalid.getMessage());
        } catch (IOException failure) {
            throw ServerOperationException.notApplied("storage_error", "读取服务端权威世界状态失败");
        }
        try {
            return encodeSyncPage(authority.worldId(), snapshot, cursor, chunkOffset, pageChars);
        } catch (IllegalArgumentException invalid) {
            throw ServerOperationException.notApplied("bad_request", invalid.getMessage());
        }
    }

    /** 执行一次 {@code world_state.push} 写入或分片暂存（供处理器与离线单测直接调用）。 */
    public static JsonObject applyPushRequest(WorldStateAuthority authority, UUID playerId, JsonObject request) {
        if (request == null || !request.has("entries") || !request.get("entries").isJsonArray()) {
            throw ServerOperationException.notApplied("bad_request", "请求必须提供 entries 数组");
        }
        JsonArray entries = request.getAsJsonArray("entries");
        if (entries.isEmpty() || entries.size() > MAX_ENTRIES_PER_PUSH) {
            throw ServerOperationException.notApplied("bad_request", "entries 数量须在 1 到 " + MAX_ENTRIES_PER_PUSH + " 之间");
        }
        List<WorldStateAuthority.Mutation> readyMutations = new ArrayList<>();
        boolean stagedAny = false;
        try {
            for (JsonElement element : entries) {
                if (!element.isJsonObject()) {
                    throw new IllegalArgumentException("entries 中每一项都必须是对象");
                }
                Optional<WorldStateAuthority.Mutation> mutation = parsePushEntry(authority, playerId, element.getAsJsonObject());
                if (mutation.isPresent()) {
                    readyMutations.add(mutation.get());
                } else {
                    stagedAny = true;
                }
            }
            long revision = readyMutations.isEmpty()
                    ? authority.currentRevision()
                    : authority.applyMutations(readyMutations);
            JsonObject reply = new JsonObject();
            reply.addProperty("revision", revision);
            reply.addProperty("applied", readyMutations.size());
            reply.addProperty("staged", stagedAny);
            return reply;
        } catch (IllegalArgumentException invalid) {
            throw ServerOperationException.notApplied("bad_request", invalid.getMessage());
        } catch (IOException failure) {
            throw ServerOperationException.notApplied("storage_error", "写入服务端权威世界状态失败");
        }
    }

    public static WorldStateAuthority requireAuthorizedAuthority(ServerPlayer player) {
        MinecraftServer server = player.serverLevel().getServer();
        CharacterAccounts accounts = ServerLinkServices.characterAccounts(server);
        if (accounts != null && !accounts.admits(player)) {
            throw ServerOperationException.notApplied("authorization_denied", "该玩家不在角色账号名单中");
        }
        WorldStateAuthority authority = ServerLinkServices.worldStateAuthority(server);
        if (authority == null) {
            throw ServerOperationException.notApplied("authority_unavailable", "服务端尚未初始化世界状态权威存储");
        }
        return authority;
    }

    private static JsonObject encodeSyncPage(String worldId, WorldStateAuthority.SyncSnapshot snapshot,
                                             int cursor, int chunkOffset, int pageChars) {
        JsonObject reply = new JsonObject();
        reply.addProperty("revision", snapshot.revision());
        reply.addProperty("world_id", worldId);
        JsonArray out = new JsonArray();
        reply.add("entries", out);
        reply.addProperty("more", false);

        List<WorldStateAuthority.Entry> entries = snapshot.entries();
        if (cursor >= entries.size()) {
            return reply;
        }
        int usedChars = 0;
        int index = cursor;
        int currentOffset = chunkOffset;
        while (index < entries.size()) {
            WorldStateAuthority.Entry entry = entries.get(index);
            if (currentOffset == 0) {
                JsonObject whole = WorldStateSyncProtocol.encodeSyncItem(
                        entry.scope(), entry.key(), entry.revision(), entry.deleted(), entry.payload());
                int cost = whole.toString().length() + 1;
                if (usedChars + cost <= pageChars) {
                    out.add(whole);
                    usedChars += cost;
                    index++;
                    continue;
                }
                if (usedChars > 0) {
                    markMore(reply, index, 0);
                    return reply;
                }
            }
            // 单条正文超出单页预算（或正处于续片）：安全分片下发，绝不截断。
            WorldStateSyncProtocol.EncodedChunk slice = WorldStateSyncProtocol.encodeSyncChunk(
                    entry.scope(), entry.key(), entry.revision(), entry.payload(), currentOffset, pageChars);
            out.add(slice.json());
            if (!slice.complete()) {
                markMore(reply, index, slice.nextOffset());
            } else if (index + 1 < entries.size()) {
                markMore(reply, index + 1, 0);
            }
            return reply;
        }
        return reply;
    }

    private static void markMore(JsonObject reply, int nextCursor, int nextChunkOffset) {
        reply.addProperty("more", true);
        reply.addProperty("next_cursor", nextCursor);
        if (nextChunkOffset > 0) {
            reply.addProperty("next_chunk_offset", nextChunkOffset);
        }
    }

    private static Optional<WorldStateAuthority.Mutation> parsePushEntry(
            WorldStateAuthority authority, UUID playerId, JsonObject entry) {
        WorldStateSyncProtocol.PushItem item = WorldStateSyncProtocol.decodePushItem(entry);
        if (item.uploadId() != null) {
            return authority.stageChunk(playerId, item.uploadId(), item.scope(), item.key(),
                    item.chunkIndex(), item.chunkCount(), item.payload());
        }
        if (item.deleted()) {
            return Optional.of(new WorldStateAuthority.Mutation(item.scope(), item.key(), true, null));
        }
        String payload = item.payload();
        if (payload.length() > WorldStateAuthority.MAX_DOCUMENT_CHARS) {
            throw new IllegalArgumentException("单条文档超过字符上限");
        }
        return Optional.of(new WorldStateAuthority.Mutation(item.scope(), item.key(), false, payload));
    }

    private static Set<String> parseRequestedScopes(JsonObject request) {
        if (request == null || !request.has("scopes") || request.get("scopes").isJsonNull()) {
            return Set.of();
        }
        if (!request.get("scopes").isJsonArray()) {
            throw ServerOperationException.notApplied("bad_request", "scopes 必须是字符串数组");
        }
        Set<String> scopes = new LinkedHashSet<>();
        for (JsonElement element : request.getAsJsonArray("scopes")) {
            if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) {
                throw ServerOperationException.notApplied("bad_request", "scopes 中每一项都必须是字符串");
            }
            scopes.add(element.getAsString());
        }
        return scopes;
    }

    private static long optionalNonNegativeLong(JsonObject object, String key, long fallback) {
        if (object == null || !object.has(key) || object.get(key).isJsonNull()) {
            return fallback;
        }
        try {
            long value = ProtocolJson.number(object, key);
            return Math.max(0L, value);
        } catch (IllegalArgumentException invalid) {
            throw ServerOperationException.notApplied("bad_request", key + " 必须是整数");
        }
    }

    private static int optionalNonNegativeInt(JsonObject object, String key, int fallback) {
        if (object == null || !object.has(key) || object.get(key).isJsonNull()) {
            return fallback;
        }
        long value;
        try {
            value = ProtocolJson.number(object, key);
        } catch (IllegalArgumentException invalid) {
            throw ServerOperationException.notApplied("bad_request", key + " 必须是整数");
        }
        if (value < 0L || value > Integer.MAX_VALUE) {
            throw ServerOperationException.notApplied("bad_request", key + " 超出有效非负整数范围");
        }
        return (int) value;
    }
}
