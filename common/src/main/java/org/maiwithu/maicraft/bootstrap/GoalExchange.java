// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap;

import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Set;
import java.util.UUID;
import org.maiwithu.maicraft.kernel.goal.GoalRunDocument;
import org.maiwithu.maicraft.kernel.storage.DocumentStore;
import org.maiwithu.maicraft.network.ProtocolJson;
import org.maiwithu.maicraft.network.ServerOperationException;
import org.maiwithu.maicraft.server.WorldStateAuthority;
import org.maiwithu.maicraft.server.WorldStateSyncOps;
import org.maiwithu.maicraft.server.WorldStateSyncProtocol;

/** 服务端从登录连接确定角色。只接受从本人当前进度出发的整份变更，重传同一份只回确认。 */
final class GoalExchange {
    static final String SELF = "self";

    private GoalExchange() {}

    static JsonObject reply(WorldStateAuthority authority, DocumentStore store, UUID player, JsonObject request) {
        String world = authority.worldId();
        var document = new GoalRunDocument(store, world, player);
        JsonObject reply = new JsonObject();
        reply.addProperty("world_id", world);
        try {
            if (!world.equals(ProtocolJson.string(request, "world_id"))) throw new IllegalArgumentException();
            if (!WorldStateSyncProtocol.download(request)) {
                receive(authority, document, request, reply);
            } else {
                if (!Set.of("world_id", "chunk_offset").containsAll(request.keySet())) throw new IllegalArgumentException();
                int offset = Math.toIntExact(ProtocolJson.number(request, "chunk_offset"));
                String text = document.read();
                var page = WorldStateSyncProtocol.encodeSyncChunk(GoalRunDocument.SCOPE, SELF, 0,
                        text, offset, WorldStateSyncOps.PAGE_CHARS);
                reply.add("entry", page.json());
                reply.addProperty("digest", WorldStateSyncProtocol.digestOf(text));
            }
            return reply;
        } catch (IllegalArgumentException | IllegalStateException | ArithmeticException | JsonParseException invalid) {
            throw ServerOperationException.notApplied("bad_request", "目标交接的世界、编号或文档不匹配");
        } catch (IOException failure) {
            throw new UncheckedIOException("目标交接写入失败", failure);
        }
    }

    private static void receive(WorldStateAuthority authority, GoalRunDocument document, JsonObject request,
                                JsonObject reply) throws IOException {
        if (!Set.of("world_id", "base", "entry").equals(request.keySet())) throw new IllegalArgumentException();
        String base = ProtocolJson.string(request, "base");
        var entry = WorldStateSyncProtocol.decodePushItem(request.get("entry").getAsJsonObject());
        if (!GoalRunDocument.SCOPE.equals(entry.scope()) || !SELF.equals(entry.key()) || entry.deleted()) {
            throw new IllegalArgumentException();
        }
        String incoming = entry.uploadId() == null ? entry.payload()
                : authority.stageGoals(document.player(), base, entry, GoalRunDocument.LIMIT).orElse(null);
        if (incoming == null) {
            reply.addProperty("applied", false);
            return;
        }
        String current = document.read();
        String digest = WorldStateSyncProtocol.digestOf(current);
        if (!current.equals(incoming) && !base.equals(digest)) {
            // 离线期间另一端已接手。让原端重新读取，不能拿旧编号或旧暂停状态写回去。
            reply.addProperty("conflict", true);
            return;
        }
        document.accept(current, incoming);
        reply.addProperty("applied", true);
        reply.addProperty("digest", WorldStateSyncProtocol.digestOf(incoming));
    }
}
