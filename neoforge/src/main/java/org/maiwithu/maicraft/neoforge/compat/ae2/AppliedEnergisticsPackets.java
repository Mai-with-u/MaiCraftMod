// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.neoforge.compat.ae2;

import appeng.core.network.ServerboundPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.network.PacketDistributor;

/**
 * AE2 双端上行包统一派发器：
 * <ul>
 *   <li>当目标角色为 {@link ServerPlayer} 时，直接调用 AE2 公开的 {@link ServerboundPacket#handleOnServer(ServerPlayer)}，
 *   保留原模组的距离、菜单归属、能量与材料校验；</li>
 *   <li>当目标角色在客户端时，保持原有 {@link PacketDistributor#sendToServer} 发包路径零改变。</li>
 * </ul>
 */
final class AppliedEnergisticsPackets {

    private AppliedEnergisticsPackets() {}

    /** 按角色运行端派发一条 AE2 上行包；角色为空或端不匹配时返回 false。 */
    static boolean dispatch(Player player, ServerboundPacket packet) {
        if (packet == null) return false;
        Player target = resolvePlayer(player);
        if (target instanceof ServerPlayer serverPlayer) {
            packet.handleOnServer(serverPlayer);
            return true;
        }
        if (target != null && target.level().isClientSide) {
            PacketDistributor.sendToServer(packet);
            return true;
        }
        return false;
    }

    /** 优先使用显式传入的双端角色；仅在物理客户端且未显式传入时惰性回退到客户端当前玩家。 */
    static Player resolvePlayer(Player explicit) {
        if (explicit != null) return explicit;
        return FMLEnvironment.dist.isClient() ? AppliedEnergisticsClientOnly.currentPlayer() : null;
    }
}
