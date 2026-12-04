// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.menu;

import java.util.function.BiPredicate;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;

import org.maiwithu.maicraft.game.player.PlayerContext;

/** 描述一次菜单操作预期看到的变化；只读取当前菜单，不在确认过程中再点别的槽位。 */
@FunctionalInterface
public interface MenuConfirmation {
    enum Outcome { PENDING, APPLIED, NOT_APPLIED, DIVERGED }

    Outcome observe(PlayerContext context, PendingMenuAction pending);

    static MenuConfirmation stateChanged() {
        // 只证明同一菜单的版本变过；真正需要某物品出现时，调用方还要核对具体槽位。
        return (context, pending) -> {
            var menu = context.player().containerMenu;
            return menu.containerId == pending.containerId()
                    && menu.getStateId() != pending.beforeStateId()
                    ? Outcome.APPLIED : Outcome.PENDING;
        };
    }

    /**
     * 点一格、快速移动这一下的确认：被点的那一格或光标上的东西变了（客户端已按原版规则先算出结果）就算生效，
     * 服务器改过菜单版本也算。原先只等菜单版本变：客户端先算对了的点击服务器一个包都不回，版本不变，
     * 每一下都要等满五秒才按说不清收场，往箱子里存一件东西要等五十秒。点了以后东西对不对，由调用方按两侧内容核对。
     */
    static MenuConfirmation slotOrCursorChanged(int slot, ItemStack slotBefore, ItemStack carriedBefore) {
        ItemStack frozenSlot = slotBefore.copy();
        ItemStack frozenCarried = carriedBefore.copy();
        return (context, pending) -> {
            var menu = context.player().containerMenu;
            if (menu.containerId != pending.containerId()) return Outcome.PENDING;
            if (menu.getStateId() != pending.beforeStateId()) return Outcome.APPLIED;
            boolean slotChanged = slot >= 0 && slot < menu.slots.size()
                    && !ItemStack.matches(menu.getSlot(slot).getItem(), frozenSlot);
            boolean cursorChanged = !ItemStack.matches(menu.getCarried(), frozenCarried);
            return slotChanged || cursorChanged ? Outcome.APPLIED : Outcome.PENDING;
        };
    }

    static MenuConfirmation inventorySwap(
            int sourceInventorySlot,
            int hotbarSlot,
            ItemStack sourceBefore,
            ItemStack hotbarBefore) {
        return inventorySwap(sourceInventorySlot, hotbarSlot, sourceBefore, hotbarBefore, MenuConfirmation::same);
    }

    /** 动态电量等由对应模组定义可变化字段；交换仍须同时核对两端物品数量与其余身份。 */
    static MenuConfirmation inventorySwap(int sourceInventorySlot, int hotbarSlot,
            ItemStack sourceBefore, ItemStack hotbarBefore, BiPredicate<ItemStack, ItemStack> equivalent) {
        // 保存交换前两叠物品，之后区分已对调、完全没变和出现第三种情况。
        ItemStack frozenSource = sourceBefore.copy();
        ItemStack frozenHotbar = hotbarBefore.copy();
        return (context, pending) -> {
            Player player = context.player();
            ItemStack source = player.getInventory().getItem(sourceInventorySlot);
            ItemStack hotbar = player.getInventory().getItem(hotbarSlot);
            if (equivalent.test(source, frozenHotbar) && equivalent.test(hotbar, frozenSource)) return Outcome.APPLIED;
            if (equivalent.test(source, frozenSource) && equivalent.test(hotbar, frozenHotbar)) return Outcome.NOT_APPLIED;
            return Outcome.DIVERGED;
        };
    }

    static MenuConfirmation closedToInventory() {
        // 仅在关闭玩家自带随身背包（containerId == 0）时才要求 2×2 合成格一并清空；
        // 纯服务端角色没有客户端渲染屏幕，屏幕状态恒视为已关闭。
        return (context, pending) -> {
            Player player = context.player();
            boolean screenClosed = player instanceof ServerPlayer || ClientScreenVisibility.isScreenClosed();
            return isClosedToInventory(
                    player.containerMenu == player.inventoryMenu,
                    screenClosed,
                    player.inventoryMenu.getCarried().isEmpty(),
                    pending.containerId() == 0,
                    inventoryGridOccupied(player))
                    ? Outcome.APPLIED : Outcome.PENDING;
        };
    }

    /** 检查角色自带背包 2×2 合成格是否还有未退回背包的残料（双端安全，零客户端类依赖）。 */
    static boolean inventoryGridOccupied(Player player) {
        if (player == null || player.inventoryMenu == null || player.inventoryMenu.slots == null
                || player.inventoryMenu.slots.size() < 5) {
            return false;
        }
        for (int slot = 1; slot <= 4; slot++) {
            if (!player.inventoryMenu.getSlot(slot).getItem().isEmpty()) return true;
        }
        return false;
    }

    /**
     * 关界面是否已确认回到世界画面的纯判断（离线可测）：
     * 回到默认背包菜单、屏幕已关闭且光标为空是共同条件；只有被关闭的菜单本身就是随身背包（containerId == 0）时，
     * 才额外要求 2×2 合成格退料清空。
     */
    static boolean isClosedToInventory(boolean onInventoryMenu, boolean screenClosed, boolean cursorEmpty,
            boolean closingInventoryMenu, boolean inventoryGridOccupied) {
        if (!onInventoryMenu || !screenClosed || !cursorEmpty) return false;
        return !closingInventoryMenu || !inventoryGridOccupied;
    }

    static MenuConfirmation pending() {
        return (context, pending) -> Outcome.PENDING;
    }

    private static boolean same(ItemStack left, ItemStack right) {
        return left.getCount() == right.getCount() && ItemStack.isSameItemSameComponents(left, right);
    }
}
