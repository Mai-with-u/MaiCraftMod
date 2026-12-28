// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.UUID;

import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;

import org.maiwithu.maicraft.bootstrap.DecisionExperience.Snapshot;
import org.maiwithu.maicraft.kernel.storage.DocumentStore;
import org.maiwithu.maicraft.network.ProtocolJson;
import org.maiwithu.maicraft.network.ServerOperationException;
import org.maiwithu.maicraft.server.WorldStateAuthority;
import org.maiwithu.maicraft.server.WorldStateSyncOps;
import org.maiwithu.maicraft.server.WorldStateSyncProtocol;

/** 服务端只在角色登录期间交换本人的读数，沿用世界状态的分片预算和断线清理。 */
final class ExperienceExchange {
    static final String SELF = "self";

    private ExperienceExchange() {}

    static JsonObject reply(WorldStateAuthority authority, DocumentStore store, UUID player,
                            JsonObject request) {
        String world = authority.worldId();
        JsonObject reply = new JsonObject();
        reply.addProperty("world_id", world);
        try {
            if (!world.equals(ProtocolJson.string(request, "world_id"))) {
                throw new IllegalArgumentException("世界编号不匹配");
            }
            if (WorldStateSyncProtocol.download(request)) {
                int offset = request.has("chunk_offset") ? Math.toIntExact(ProtocolJson.number(request, "chunk_offset")) : 0;
                String text = read(store, world, player).encode();
                var page = WorldStateSyncProtocol.encodeSyncChunk(DecisionExperience.SCOPE, SELF, 0,
                        text, offset, WorldStateSyncOps.PAGE_CHARS);
                reply.add("entry", page.json());
                reply.addProperty("digest", WorldStateSyncProtocol.digestOf(text));
                return reply;
            }

            var entry = WorldStateSyncProtocol.decodePushItem(request.get("entry").getAsJsonObject());
            if (!DecisionExperience.SCOPE.equals(entry.scope()) || !SELF.equals(entry.key()) || entry.deleted()) {
                throw new IllegalArgumentException("只能补充当前角色自己的决策经验");
            }
            String payload = entry.uploadId() == null ? entry.payload()
                    : authority.stageExperience(player, entry, DecisionExperience.MAX_BYTES).orElse(null);
            if (payload != null) {
                Snapshot received = DecisionExperience.decode(payload, true);
                if (received == null) throw new IllegalArgumentException("决策经验版本不匹配");
                // 同一角色两端互斥，这里在服务端主线程串行合入。写入确认丢失后重传不增加权重和版本号。
                Snapshot saved = read(store, world, player);
                Snapshot combined = saved.merge(received);
                if (!combined.equals(saved)) {
                    store.write(DecisionExperience.SCOPE, world, player.toString(), combined.encode(), false);
                }
            }
            reply.addProperty("applied", payload != null);
            return reply;
        } catch (IllegalArgumentException | IllegalStateException | ArithmeticException | JsonParseException invalid) {
            throw ServerOperationException.notApplied("bad_request", "决策经验格式或所属世界不匹配");
        } catch (IOException failure) {
            // 写入可能已完成，留给客户端重连核对，不能声称一定没写入。
            throw new UncheckedIOException("决策经验读写失败", failure);
        }
    }

    private static Snapshot read(DocumentStore store, String world, UUID player) throws IOException {
        String saved = store.read(DecisionExperience.SCOPE, world, player.toString(), DecisionExperience.MAX_BYTES);
        Snapshot known = DecisionExperience.stored(saved);
        if (known == null) throw new IllegalArgumentException("服务端存档版本不匹配");
        return known;
    }
}
