// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.neoforge.compat.create;

import net.createmod.catnip.net.base.ServerboundPacketPayload;
import net.createmod.catnip.platform.CatnipServices;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.neoforged.fml.loading.FMLEnvironment;

/**
 * 机械动力双端网络包与当前角色派发器：目标角色为服务端玩家时直接调用 Catnip 公开的
 * {@link ServerboundPacketPayload#handle(ServerPlayer)}，保持 Create 自身的距离、权限与材料校验；
 * 客户端路径原样经 {@link CatnipServices#NETWORK} 发包，零行为改变。
 */
final class CreatePackets {

    private CreatePackets() {
    }

    /** 解析目标角色：已传入时直接采用，未传入时仅在物理客户端经隔离类回退到本地玩家。 */
    static Player resolvePlayer(Player player) {
        if (player != null) return player;
        return FMLEnvironment.dist.isClient() ? CreateClientOnly.currentPlayer() : null;
    }

    /** 解析目标世界：优先取目标角色所在世界，未传入角色时仅在物理客户端回退到本地世界。 */
    static Level resolveLevel(Player player) {
        Player resolved = resolvePlayer(player);
        if (resolved != null) return resolved.level();
        return FMLEnvironment.dist.isClient() ? CreateClientOnly.currentLevel() : null;
    }

    /** 派发一条机械动力上行包：服务端角色直调公开处理入口，客户端沿原网络通道发往服务端。 */
    static void dispatch(Player player, ServerboundPacketPayload packet) {
        Player resolved = resolvePlayer(player);
        if (resolved instanceof ServerPlayer serverPlayer) {
            packet.handle(serverPlayer);
            return;
        }
        if (resolved != null && !resolved.level().isClientSide) {
            return;
        }
        if (FMLEnvironment.dist.isClient()) {
            CatnipServices.NETWORK.sendToServer(packet);
        }
    }
}
