// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.player;

import net.minecraft.client.player.LocalPlayer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.crafting.RecipeHolder;

/**
 * 双端统一的配方簿解锁查询入口：把客户端与服务端配方簿的类型差异收口在游戏接口层。
 *
 * <p>工作台与背包合成在决定走配方簿快速摆料还是手动逐格摆料前，经此处查询当前角色是否已解锁目标配方；
 * 客户端分支隔离在惰性内部类中，确保专用服务端运行时永不加载客户端玩家类。
 */
public final class PlayerRecipeBooks {
    private PlayerRecipeBooks() {}

    /** 判断角色配方簿里是否已经解锁指定配方；空引用或其他玩家类型按未解锁处理。 */
    public static boolean contains(Player player, RecipeHolder<?> holder) {
        if (player == null || holder == null) return false;
        // 先处理服务端玩家，避免专用服务端路径触碰仅客户端类。
        if (player instanceof ServerPlayer server) {
            return server.getRecipeBook().contains(holder);
        }
        // 仅当玩家位于客户端世界时才经惰性内部类查询客户端配方簿。
        if (player.level() != null && player.level().isClientSide()) {
            return ClientOnly.contains(player, holder);
        }
        return false;
    }

    /** 仅客户端侧的配方簿查询隔离类：专用服务端不会加载本类，避免 NoClassDefFoundError。 */
    private static final class ClientOnly {
        private ClientOnly() {}

        private static boolean contains(Player player, RecipeHolder<?> holder) {
            return player instanceof LocalPlayer local && local.getRecipeBook().contains(holder);
        }
    }
}
