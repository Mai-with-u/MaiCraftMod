// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.player;

import net.minecraft.client.player.LocalPlayer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.crafting.RecipeHolder;

/**
 * 双端统一的配方簿解锁查询入口：把客户端与服务端配方簿的类型差异收口在游戏接口层。
 *
 * <p>工作台与背包合成在决定走配方簿快速摆料还是手动逐格摆料前，经此处查询当前角色是否已解锁目标配方。
 */
public final class PlayerRecipeBooks {
    private PlayerRecipeBooks() {}

    /** 判断角色配方簿里是否已经解锁指定配方；空引用或其他玩家类型按未解锁处理。 */
    public static boolean contains(Player player, RecipeHolder<?> holder) {
        if (player == null || holder == null) return false;
        // 客户端玩家读 ClientRecipeBook，服务端玩家读 ServerRecipeBook，上层合成流程无需区分端侧实现。
        if (player instanceof LocalPlayer local) {
            return local.getRecipeBook().contains(holder);
        }
        if (player instanceof ServerPlayer server) {
            return server.getRecipeBook().contains(holder);
        }
        return false;
    }
}
