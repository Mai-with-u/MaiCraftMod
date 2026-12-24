// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.game.serverlink.ReceivedInteractions;

/** 别人操作方块通知通道的离线场景：服务端信封的形状，与客户端解码后的读数一致。 */
class InteractionNoticeChannelTest {

    private static JsonObject envelope() {
        return ServerConfirmations.interactionEnvelope("Alex", UUID.fromString(
                        "069a79f4-44e9-4726-a5be-fca90e38aaf5"),
                "minecraft:overworld", new BlockPos(12, 64, -8), "minecraft:chest", "铁剑", 12345);
    }

    @Test
    void 通知信封携带玩家动作坐标方块与刻号() {
        JsonObject envelope = envelope();
        assertEquals("interaction", envelope.get("kind").getAsString());
        assertEquals("use", envelope.get("action").getAsString());
        assertEquals("Alex", envelope.get("player").getAsString());
        assertEquals("069a79f4-44e9-4726-a5be-fca90e38aaf5", envelope.get("playerUuid").getAsString());
        assertEquals("minecraft:overworld", envelope.get("dimension").getAsString());
        assertEquals(12, envelope.getAsJsonObject("position").get("x").getAsInt());
        assertEquals(64, envelope.getAsJsonObject("position").get("y").getAsInt());
        assertEquals(-8, envelope.getAsJsonObject("position").get("z").getAsInt());
        assertEquals("minecraft:chest", envelope.get("block").getAsString());
        assertEquals("铁剑", envelope.get("held").getAsString());
        assertEquals(12345, envelope.get("serverTick").getAsLong());
    }

    @Test
    void 客户端解码后能读到同样的通知() {
        var received = new ReceivedInteractions();
        received.receive(envelope());
        var use = received.recent().getFirst();
        assertEquals("Alex", use.playerName());
        assertEquals(UUID.fromString("069a79f4-44e9-4726-a5be-fca90e38aaf5"), use.playerUuid());
        assertEquals("use", use.action());
        assertEquals("minecraft:overworld", use.dimension());
        assertEquals(12, use.x());
        assertEquals(64, use.y());
        assertEquals(-8, use.z());
        assertEquals("minecraft:chest", use.blockId());
        assertEquals("铁剑", use.heldName());
        assertEquals(12345, use.serverTick());
    }

    @Test
    void 缺字段或编号不对的通知被丢弃不计数() {
        var received = new ReceivedInteractions();
        received.receive(new JsonObject());
        // 玩家编号不是 UUID：不可信，整条丢。
        JsonObject badUuid = envelope();
        badUuid.addProperty("playerUuid", "not-a-uuid");
        received.receive(badUuid);
        assertEquals(0, received.recent().size());
        assertEquals(0, received.total());
    }

    @Test
    void 空手的通知手里是空串() {
        JsonObject emptyHand = ServerConfirmations.interactionEnvelope("Alex", UUID.fromString(
                        "069a79f4-44e9-4726-a5be-fca90e38aaf5"),
                "minecraft:overworld", new BlockPos(1, 1, 1), "minecraft:lever", "", 5);
        var received = new ReceivedInteractions();
        received.receive(emptyHand);
        assertEquals("", received.recent().getFirst().heldName());
    }

    @Test
    void 只保留最近的通知() {
        var received = new ReceivedInteractions();
        for (int i = 0; i < ReceivedInteractions.MAX_INTERACTIONS + 10; i++) {
            received.receive(ServerConfirmations.interactionEnvelope("Alex", UUID.fromString(
                            "069a79f4-44e9-4726-a5be-fca90e38aaf5"),
                    "minecraft:overworld", new BlockPos(i, 0, 0), "minecraft:chest", "", i));
        }
        assertEquals(ReceivedInteractions.MAX_INTERACTIONS, received.recent().size());
        assertEquals(10, received.recent().getFirst().x());
        assertEquals(ReceivedInteractions.MAX_INTERACTIONS + 9, received.recent().getLast().x());
        assertEquals(ReceivedInteractions.MAX_INTERACTIONS + 10, received.total());
        assertTrue(received.total() > received.recent().size());
    }
}
