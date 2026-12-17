// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.enderio;

import java.util.Optional;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;

/**
 * 读 EnderIO 合金炉的模组读写接口（双端通用）：客户端不开界面只能看到方块 POWERED 与朝向，
 * 界面开着才能读模式、进度与电容装没装；权威读数经服务端只读操作补。切模式经界面里的
 * 模式控件回传（写一侧）。读写实现在 NeoForge 模块里，测试里用替身。
 */
public interface EnderIOReads {

    /** 没有读写实现时用：读不出任何东西，也切不了模式。 */
    EnderIOReads NONE = new EnderIOReads() {
        @Override public Optional<AlloySmelterView> alloySmelterAt(Level level, BlockPos at) {
            return Optional.empty();
        }

        @Override public Optional<AlloySmelterMenuView> openAlloySmelterMenu(Player player) {
            return Optional.empty();
        }

        @Override public boolean sendMode(Player player, String mode) {
            return false;
        }
    };

    /**
     * 这一格合金炉站外面能看到的：在不在干活（方块 POWERED）与朝向；不是合金炉、没加载给空。
     */
    Optional<AlloySmelterView> alloySmelterAt(Level level, BlockPos at);

    /**
     * 眼下开着的合金炉界面：模式、进度与电容装没装；没开界面或开的不是合金炉给空。
     */
    Optional<AlloySmelterMenuView> openAlloySmelterMenu(Player player);

    /**
     * 把开着的合金炉界面切到指定模式（furnace / all / alloys）：经菜单的同步通道回传服务端；
     * 界面没开或不是合金炉给假。切没切成以读回的模式为准，不冒充已切换。
     */
    boolean sendMode(Player player, String mode);

    /** 一格合金炉站外面能看到的：在不在干活与朝向。 */
    record AlloySmelterView(boolean powered, Direction facing) {
    }

    /** 开着的合金炉界面同步过来的读数。 */
    record AlloySmelterMenuView(String mode, float progress, boolean capacitorInstalled) {
    }
}
