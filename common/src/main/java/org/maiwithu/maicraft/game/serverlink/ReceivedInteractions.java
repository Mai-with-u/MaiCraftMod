// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.serverlink;

import com.google.gson.JsonObject;

import java.util.ArrayDeque;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * 收到的服务端通知：别的玩家刚才用了一下机器与机关（拉了拉杆、开了机器、翻了箱子）在这里排队，
 * 供感知观察者读成"别人动了手"的事件。容量有界，只保留最近的；缺字段的信封不可信，整条丢弃。
 * 服务端只推角色感知范围内（16 格）的事，客户端不再自己核可见性。
 */
public final class ReceivedInteractions {
    /** 最多保留的通知条数；旧的让位给新的。 */
    public static final int MAX_INTERACTIONS = 64;

    /**
     * 一条收到的别人操作方块的通知：谁、对哪个维度的哪一格什么方块做了什么、手里拿着什么，
     * 服务端刻号给出服务端侧的先后（感知合并的时长按客户端自己的刻算，不混用两个钟）。
     */
    public record OthersBlockUse(String playerName, UUID playerUuid, String action, String dimension,
                                 int x, int y, int z, String blockId, String heldName, long serverTick) {
        public OthersBlockUse {
            Objects.requireNonNull(playerName, "playerName");
            if (playerName.isBlank()) throw new IllegalArgumentException("玩家名不能为空");
            Objects.requireNonNull(playerUuid, "playerUuid");
            Objects.requireNonNull(action, "action");
            Objects.requireNonNull(dimension, "dimension");
            Objects.requireNonNull(blockId, "blockId");
            if (blockId.isBlank()) throw new IllegalArgumentException("方块 ID 不能为空");
            heldName = heldName == null ? "" : heldName;
        }
    }

    private final ArrayDeque<OthersBlockUse> interactions = new ArrayDeque<>();
    /** 一共收下过几条：读的一方记住上次读到第几条，下一刻只看新来的。 */
    private long total;

    public void receive(JsonObject envelope) {
        try {
            var position = envelope.getAsJsonObject("position");
            OthersBlockUse use = new OthersBlockUse(
                    envelope.get("player").getAsString(),
                    UUID.fromString(envelope.get("playerUuid").getAsString()),
                    envelope.get("action").getAsString(),
                    envelope.get("dimension").getAsString(),
                    position.get("x").getAsInt(), position.get("y").getAsInt(), position.get("z").getAsInt(),
                    envelope.get("block").getAsString(),
                    envelope.has("held") ? envelope.get("held").getAsString() : "",
                    envelope.has("serverTick") ? envelope.get("serverTick").getAsLong() : -1);
            interactions.addLast(use);
            total++;
            while (interactions.size() > MAX_INTERACTIONS) interactions.removeFirst();
        } catch (RuntimeException malformed) {
            // 缺字段或玩家编号不是 UUID 的通知不可信，直接丢弃；不影响其余通知。
        }
    }

    public List<OthersBlockUse> recent() {
        return List.copyOf(interactions);
    }

    /** 从连上起一共收下过几条通知（含已经让位的旧通知）。 */
    public long total() {
        return total;
    }
}
