// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.server;

import com.google.gson.JsonObject;

import java.util.UUID;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * 交互确认通道：服务端把交互事实主动推给客户端。两类：这个玩家自己刚才破坏 / 放置了哪一格（权威确认，
 * 补在客户端"提交 → 逐刻确认"之外）；别的玩家刚才用了一下机器与机关（推给附近有会话的其他角色，
 * 让角色知道别人动了手——拉了拉杆、开了机器、翻了箱子）。右键使用方块没有自己那一次的权威确认
 * （加载器没有统一的"右键用完了"钩子，客户端也没有地方要它），别人的使用只报"用了"，不报成了没成。
 * 推送只发给有活跃 MaiCraft 会话的玩家，普通玩家一个包都不会多收；服务端只报告事实，不替角色动手，也不提供透视。
 */
public final class ServerConfirmations {

    /** 别的玩家用了机器与机关，推给多远（格）以内的角色：与感知"看得见"的半径同一个口径，收到的都是本可以看见或听见的事。 */
    static final double NOTICE_RANGE_BLOCKS = 16.0;

    /** 加载器提供的发送通道：把信封发给指定玩家。 */
    public interface Push {
        void send(ServerPlayer player, JsonObject envelope);
    }

    /** 谁有活跃的 MaiCraft 会话，由服务端链路判断。 */
    public interface ActiveSessions {
        boolean active(ServerPlayer player);
    }

    /**
     * 一次右键用方块的现场：行为人、点击落点与结算结果、点击那一刻与结算后点击格及它面前那格的样子、
     * 他当时手里拿着什么。 Mixin 在进入与返回处各取一次现场凑成，判断与推送都从这里走。
     */
    public record ObservedUse(ServerPlayer who, InteractionResult result, BlockPos position,
                              BlockState clickedBefore, BlockState clickedAfter,
                              BlockState adjacentBefore, BlockState adjacentAfter, ItemStack held) {}

    private final Push push;
    private final ActiveSessions sessions;

    public ServerConfirmations(Push push, ActiveSessions sessions) {
        this.push = push;
        this.sessions = sessions;
    }

    /** 玩家放好了方块（放置钩子只在成功后调用）。 */
    public void placed(ServerPlayer player, BlockPos position, BlockState state) {
        send(player, "place", position, state);
    }

    /** 玩家破坏了方块。 */
    public void broke(ServerPlayer player, BlockPos position, BlockState state) {
        send(player, "break", position, state);
    }

    /**
     * 别的玩家用了一下机器与机关：只有方块接下了这次点击、那格是有方块实体的或本身发红石信号的才算，
     * 对着这格放方块（潜行右键跳过方块使用直接放置）不算。推给同一维度、离那格 {@link #NOTICE_RANGE_BLOCKS}
     * 格以内、有活跃会话的其他玩家；行为人自己与同一角色（含交接中的服务端角色）收不到自己。
     */
    public void usedBy(ObservedUse use) {
        if (!operationOnFunctionalBlock(use.result(), use.clickedBefore())) return;
        if (looksLikePlacement(use.held(), use.clickedBefore(), use.clickedAfter(),
                use.adjacentBefore(), use.adjacentAfter())) return;
        String blockId = BuiltInRegistries.BLOCK.getKey(use.clickedBefore().getBlock()).toString();
        String heldName = use.held().isEmpty() ? "" : use.held().getHoverName().getString();
        MinecraftServer server = use.who().serverLevel().getServer();
        String dimension = use.who().serverLevel().dimension().location().toString();
        long serverTick = Integer.toUnsignedLong(server.getTickCount());
        Vec3 center = Vec3.atCenterOf(use.position());
        for (ServerPlayer listener : server.getPlayerList().getPlayers()) {
            // 行为人自己与同一角色（UUID 相同，含交接中的服务端角色）不推：自己的动作自己知道。
            if (listener.getUUID().equals(use.who().getUUID())) continue;
            if (listener.serverLevel() != use.who().serverLevel()) continue;
            if (listener.distanceToSqr(center) > NOTICE_RANGE_BLOCKS * NOTICE_RANGE_BLOCKS) continue;
            if (!sessions.active(listener)) continue;
            push.send(listener, interactionEnvelope(use.who().getGameProfile().getName(), use.who().getUUID(),
                    dimension, use.position(), blockId, heldName, serverTick));
        }
    }

    /** 这一次右键算不算对机器与机关的操作：方块接下了点击（开界面、拨机关），那格有方块实体或本身发红石信号；门这类进出口不算。 */
    static boolean operationOnFunctionalBlock(InteractionResult result, BlockState clicked) {
        return result != null && result.consumesAction() && clicked != null
                && (clicked.hasBlockEntity() || clicked.isSignalSource());
    }

    /** 这次点击是不是"对着这格放方块"：手上是方块物品、这格没变、面前那格变了——那是放置，不是对它的操作。 */
    static boolean looksLikePlacement(ItemStack held, BlockState clickedBefore, BlockState clickedAfter,
                                      BlockState adjacentBefore, BlockState adjacentAfter) {
        if (!(held.getItem() instanceof BlockItem)) return false;
        return clickedBefore == clickedAfter && adjacentBefore != adjacentAfter;
    }

    /** 别人操作方块的通知信封形状；纯函数，便于离线测试与客户端解码保持一致。 */
    static JsonObject interactionEnvelope(String playerName, UUID playerUuid, String dimension, BlockPos position,
                                          String blockId, String heldName, long serverTick) {
        JsonObject envelope = new JsonObject();
        envelope.addProperty("kind", "interaction");
        envelope.addProperty("bootstrap", 1);
        envelope.addProperty("action", "use");
        envelope.addProperty("player", playerName);
        envelope.addProperty("playerUuid", playerUuid.toString());
        envelope.addProperty("dimension", dimension);
        JsonObject positionJson = new JsonObject();
        positionJson.addProperty("x", position.getX());
        positionJson.addProperty("y", position.getY());
        positionJson.addProperty("z", position.getZ());
        envelope.add("position", positionJson);
        envelope.addProperty("block", blockId);
        envelope.addProperty("held", heldName);
        envelope.addProperty("serverTick", serverTick);
        return envelope;
    }

    private void send(ServerPlayer player, String action, BlockPos position, BlockState state) {
        if (!sessions.active(player)) return;
        MinecraftServer server = player.serverLevel().getServer();
        push.send(player, confirmationEnvelope(action,
                player.serverLevel().dimension().location().toString(), position,
                BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString(),
                Integer.toUnsignedLong(server.getTickCount())));
    }

    /** 确认信封的形状；纯函数，便于离线测试与客户端解码保持一致。 */
    static JsonObject confirmationEnvelope(String action, String dimension, BlockPos position,
                                           String blockId, long serverTick) {
        JsonObject envelope = new JsonObject();
        envelope.addProperty("kind", "confirmation");
        envelope.addProperty("bootstrap", 1);
        envelope.addProperty("action", action);
        envelope.addProperty("dimension", dimension);
        JsonObject positionJson = new JsonObject();
        positionJson.addProperty("x", position.getX());
        positionJson.addProperty("y", position.getY());
        positionJson.addProperty("z", position.getZ());
        envelope.add("position", positionJson);
        envelope.addProperty("block", blockId);
        envelope.addProperty("serverTick", serverTick);
        return envelope;
    }
}
