// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.menu;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * 关界面确认与 2×2 随身合成格残留判断的离线回归测试：
 * 确认关闭外部容器（箱子、精妙背包、ME 终端等，containerId != 0）时不受玩家 2×2 合成格旧残留锁死；
 * 仅在关闭玩家随身背包（containerId == 0）时才等待 2×2 合成格退料清空。
 */
class MenuConfirmationTest {

    @Test
    void 关闭外部容器时_2x2合成格有残留仍确认关闭成功() {
        // 外部容器（containerId != 0）关闭后回到 inventoryMenu、屏幕关闭且光标空：
        // 即使 2×2 合成格还留着旧残留，也不能锁死外部容器关闭。
        assertTrue(MenuConfirmation.isClosedToInventory(true, true, true, false, true));
        // 屏幕还没消失或光标还有东西时，仍需等待。
        assertFalse(MenuConfirmation.isClosedToInventory(true, false, true, false, false));
        assertFalse(MenuConfirmation.isClosedToInventory(true, true, false, false, false));
        assertFalse(MenuConfirmation.isClosedToInventory(false, true, true, false, false));
    }

    @Test
    void 关闭玩家随身背包时_必须等2x2合成格清空才确认完成() {
        assertFalse(MenuConfirmation.isClosedToInventory(true, true, true, true, true),
                "关闭玩家随身背包（containerId == 0）时，2×2 合成格仍有残留应继续等退料");
        assertTrue(MenuConfirmation.isClosedToInventory(true, true, true, true, false),
                "2×2 合成格清空后确认关闭完成");
    }

    @Test
    void 关完外部容器后不再把外部关闭误当成正在等2x2退料() {
        // 刚关完外部容器（containerId = 7），即使 2×2 合成格有残留，也不算 returnPending（否则会死等旧 closing 超时），
        // 而是交由下一分支另发一次随身背包关闭去结清 2×2 合成格。
        assertFalse(GuiPreparation.awaitingInventoryReturn(
                true, false, PendingMenuAction.Status.CONFIRMED_APPLIED, 7,
                true, true, true, true));
        // 刚关完随身背包（containerId = 0）且 2×2 合成格还有残留：确实在等这次关闭的退料同步。
        assertTrue(GuiPreparation.awaitingInventoryReturn(
                true, false, PendingMenuAction.Status.CONFIRMED_APPLIED, 0,
                true, true, true, true));
        // 光标上还有东西时无论刚才关的是哪种容器都继续等返还同步。
        assertTrue(GuiPreparation.awaitingInventoryReturn(
                true, false, PendingMenuAction.Status.CONFIRMED_APPLIED, 7,
                true, true, false, false));
    }
}
