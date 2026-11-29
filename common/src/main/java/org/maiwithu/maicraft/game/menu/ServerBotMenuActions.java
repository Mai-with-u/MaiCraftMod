// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.menu;

import java.util.Objects;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.MerchantMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeHolder;

import org.maiwithu.maicraft.game.player.PlayerContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 纯服务端角色的 {@link MenuActions} 实现：面向 {@link ServerPlayer} 直接操作背包格、快捷栏、副手与
 * {@link AbstractContainerMenu} 并通过 {@code broadcastChanges()} 同步给周围与底层菜单，
 * 无需渲染帧等待，让装备穿卸、换手、散堆合并与分堆丢弃在纯服务端模式开箱即用。
 */
public final class ServerBotMenuActions implements MenuActions {
    private static final Logger LOG = LoggerFactory.getLogger(ServerBotMenuActions.class);

    private PendingMenuAction active;

    @Override
    public boolean hasPendingTransaction() {
        return active != null && !active.terminal();
    }

    @Override
    public boolean ensureVisible(PlayerContext context) {
        // 纯服务端无客户端界面渲染延迟，仍要求上下文有效、本刻有剩余交互机会且无挂起事务。
        return context != null && context.isCurrent() && context.canInteractThisTick() && !hasPendingTransaction();
    }

    @Override
    public boolean ensureWorldVisible(PlayerContext context) {
        if (context == null || !context.isCurrent()) return false;
        if (hasPendingTransaction()) {
            poll(context, active);
            if (hasPendingTransaction()) return false;
        }
        ServerPlayer player = requireServerPlayer(context);
        // 有非背包菜单或光标/合成格残料时在服务端权威退回并关闭，保证世界动作不留悬空物品。
        if (player.containerMenu != player.inventoryMenu) {
            player.closeContainer();
        }
        returnCarriedAndCraftGrid(player);
        return true;
    }

    @Override
    public boolean blocksWorld(PlayerContext context) {
        if (context == null || !(context.player() instanceof ServerPlayer player)) {
            return false;
        }
        return player.containerMenu != player.inventoryMenu || !player.containerMenu.getCarried().isEmpty();
    }

    @Override
    public void interactionSubmitted(PlayerContext context) {
        // 服务端菜单变更即时同步，无需标记客户端渲染重绘等待。
    }

    @Override
    public PendingMenuAction click(PlayerContext context, int slot, int button, ClickType clickType,
                                   MenuConfirmation confirmation, int timeoutTicks) {
        requireSubmission(context);
        requireIdle();
        Objects.requireNonNull(clickType, "clickType");
        Objects.requireNonNull(confirmation, "confirmation");
        ServerPlayer player = requireServerPlayer(context);
        AbstractContainerMenu menu = player.containerMenu;
        boolean outsideDrop = slot == -999 && clickType == ClickType.PICKUP && (button == 0 || button == 1);
        if (!outsideDrop && (slot < 0 || slot >= menu.slots.size())) {
            throw new IllegalArgumentException("界面格号超出了这个界面的格子：" + slot);
        }
        PendingMenuAction pending = create(PendingMenuAction.Kind.CLICK, context, menu, slot, timeoutTicks,
                false, confirmation);
        try {
            // 调用原版服务端容器点击方法并广播变化，兼容背包护甲/副手/主包/快捷栏与外部容器。
            menu.clicked(slot, button, clickType, player);
            menu.broadcastChanges();
            if (menu != player.inventoryMenu) {
                player.inventoryMenu.broadcastChanges();
            }
        } catch (RuntimeException failure) {
            LOG.warn("服务端角色点击菜单槽位失败（slot={}，type={}）", slot, clickType, failure);
            pending.finish(PendingMenuAction.Status.UNCERTAIN, "点界面格子时服务端出错，没能确认点没点上");
        }
        return poll(context, pending);
    }

    @Override
    public PendingMenuAction swapInventoryToHotbar(PlayerContext context, int sourceInventorySlot,
                                                   int hotbarSlot, int timeoutTicks) {
        requireSubmission(context);
        if (sourceInventorySlot < 9 || sourceInventorySlot > 35) {
            throw new IllegalArgumentException("要换到快捷栏的东西得在背包主格（快捷栏以外）里");
        }
        if (hotbarSlot < 0 || hotbarSlot > 8) {
            throw new IllegalArgumentException("快捷栏格号要在 0 到 8 之间");
        }
        ServerPlayer player = requireServerPlayer(context);
        if (player.containerMenu != player.inventoryMenu) {
            throw new IllegalStateException("换到快捷栏要在常规背包状态下做");
        }
        requireIdle();
        Inventory inventory = player.getInventory();
        ItemStack sourceBefore = inventory.getItem(sourceInventorySlot).copy();
        ItemStack hotbarBefore = inventory.getItem(hotbarSlot).copy();
        MenuConfirmation confirmation = MenuConfirmation.inventorySwap(
                sourceInventorySlot, hotbarSlot, sourceBefore, hotbarBefore);
        PendingMenuAction pending = create(PendingMenuAction.Kind.SWAP_TO_HOTBAR, context,
                player.inventoryMenu, sourceInventorySlot, timeoutTicks, false, confirmation);
        try {
            // 直接对调主背包格与快捷栏格并同步装备/背包状态。
            inventory.setItem(sourceInventorySlot, hotbarBefore);
            inventory.setItem(hotbarSlot, sourceBefore);
            inventory.setChanged();
            player.inventoryMenu.broadcastChanges();
        } catch (RuntimeException failure) {
            LOG.warn("服务端角色交换背包格与快捷栏失败（{} <-> {}）", sourceInventorySlot, hotbarSlot, failure);
            pending.finish(PendingMenuAction.Status.UNCERTAIN, "把东西换到快捷栏时服务端出错，没能确认换没换过去");
        }
        return poll(context, pending);
    }

    @Override
    public PendingMenuAction swapInventoryToOffhand(PlayerContext context, int inventorySlot, int timeoutTicks) {
        requireSubmission(context);
        ServerPlayer player = requireServerPlayer(context);
        if (inventorySlot < 0 || inventorySlot >= 36
                || player.containerMenu != player.inventoryMenu
                || !player.inventoryMenu.getCarried().isEmpty()
                || player.isUsingItem()) {
            throw new IllegalStateException("换到副手需要常规背包状态、光标不挂东西且未在持续使用");
        }
        requireIdle();
        Inventory inventory = player.getInventory();
        ItemStack sourceBefore = inventory.getItem(inventorySlot).copy();
        ItemStack offhandBefore = inventory.getItem(40).copy();
        MenuConfirmation confirmation = MenuConfirmation.inventorySwap(
                inventorySlot, 40, sourceBefore, offhandBefore);
        int menuSlot = inventorySlot < 9 ? inventorySlot + 36 : inventorySlot;
        PendingMenuAction pending = create(PendingMenuAction.Kind.CLICK, context,
                player.inventoryMenu, menuSlot, timeoutTicks, false, confirmation);
        try {
            inventory.setItem(inventorySlot, offhandBefore);
            inventory.setItem(40, sourceBefore);
            inventory.setChanged();
            player.inventoryMenu.broadcastChanges();
        } catch (RuntimeException failure) {
            LOG.warn("服务端角色交换背包格与副手失败（slot={}）", inventorySlot, failure);
            pending.finish(PendingMenuAction.Status.UNCERTAIN, "把东西换到副手时服务端出错，没能确认换没换过去");
        }
        return poll(context, pending);
    }

    @Override
    public PendingMenuAction pressButton(PlayerContext context, int button,
                                         MenuConfirmation confirmation, int timeoutTicks) {
        requireSubmission(context);
        requireIdle();
        Objects.requireNonNull(confirmation, "confirmation");
        ServerPlayer player = requireServerPlayer(context);
        AbstractContainerMenu menu = player.containerMenu;
        PendingMenuAction pending = create(PendingMenuAction.Kind.BUTTON, context, menu, button, timeoutTicks,
                false, confirmation);
        try {
            if (!menu.clickMenuButton(player, button)) {
                pending.finish(PendingMenuAction.Status.CONFIRMED_NOT_APPLIED, "界面当场不接受这个按钮");
                return pending;
            }
            menu.broadcastChanges();
        } catch (RuntimeException failure) {
            pending.finish(PendingMenuAction.Status.UNCERTAIN, "按界面按钮时服务端出错");
        }
        return poll(context, pending);
    }

    @Override
    public PendingMenuAction selectTradeOffer(PlayerContext context, int offerIndex,
                                              MenuConfirmation confirmation, int timeoutTicks) {
        requireSubmission(context);
        requireIdle();
        Objects.requireNonNull(confirmation, "confirmation");
        ServerPlayer player = requireServerPlayer(context);
        AbstractContainerMenu menu = player.containerMenu;
        PendingMenuAction pending = create(PendingMenuAction.Kind.BUTTON, context, menu, offerIndex, timeoutTicks,
                false, confirmation);
        try {
            if (!(menu instanceof MerchantMenu merchant)) {
                pending.finish(PendingMenuAction.Status.CONFIRMED_NOT_APPLIED, "当前打开的不是交易界面");
                return pending;
            }
            merchant.setSelectionHint(offerIndex);
            merchant.tryMoveItems(offerIndex);
            merchant.broadcastChanges();
        } catch (RuntimeException failure) {
            pending.finish(PendingMenuAction.Status.UNCERTAIN, "选择交易报价时服务端出错");
        }
        return poll(context, pending);
    }

    @Override
    public PendingMenuAction submitModAction(PlayerContext context, String what, Runnable send,
                                             MenuConfirmation confirmation, int timeoutTicks) {
        return submitModAction(context, what, send, confirmation, timeoutTicks, false);
    }

    @Override
    public PendingMenuAction submitModAction(PlayerContext context, String what, Runnable send,
                                             MenuConfirmation confirmation, int timeoutTicks,
                                             boolean allowContainerChange) {
        requireSubmission(context);
        requireIdle();
        Objects.requireNonNull(send, "send");
        Objects.requireNonNull(confirmation, "confirmation");
        if (!context.tryClaimInteraction()) {
            return null;
        }
        ServerPlayer player = requireServerPlayer(context);
        AbstractContainerMenu menu = player.containerMenu;
        PendingMenuAction pending = create(PendingMenuAction.Kind.MOD_ACTION, context, menu, -1, timeoutTicks,
                allowContainerChange, confirmation);
        try {
            send.run();
            player.containerMenu.broadcastChanges();
        } catch (RuntimeException failure) {
            pending.finish(PendingMenuAction.Status.UNCERTAIN,
                    (what == null || what.isBlank() ? "界面操作" : what) + "时服务端出错");
        }
        return poll(context, pending);
    }

    @Override
    public PendingMenuAction placeRecipe(PlayerContext context, RecipeHolder<?> recipe, boolean shift,
                                         MenuConfirmation confirmation, int timeoutTicks) {
        requireSubmission(context);
        requireIdle();
        Objects.requireNonNull(confirmation, "confirmation");
        ServerPlayer player = requireServerPlayer(context);
        AbstractContainerMenu menu = player.containerMenu;
        PendingMenuAction pending = create(PendingMenuAction.Kind.PLACE_RECIPE, context, menu, -1, timeoutTicks,
                false, confirmation);
        pending.finish(PendingMenuAction.Status.CONFIRMED_NOT_APPLIED, "纯服务端暂不支持配方簿摆料");
        return pending;
    }

    @Override
    public PendingMenuAction close(PlayerContext context, int timeoutTicks) {
        requireSubmission(context);
        requireIdle();
        ServerPlayer player = requireServerPlayer(context);
        AbstractContainerMenu menu = player.containerMenu;
        PendingMenuAction pending = create(PendingMenuAction.Kind.CLOSE, context, menu, -1, timeoutTicks,
                true, MenuConfirmation.closedToInventory());
        try {
            if (menu != player.inventoryMenu) {
                player.closeContainer();
            }
            returnCarriedAndCraftGrid(player);
            pending.finish(PendingMenuAction.Status.CONFIRMED_APPLIED, "服务端菜单已关闭并归还残料");
        } catch (RuntimeException failure) {
            LOG.warn("服务端角色关闭菜单失败", failure);
            pending.finish(PendingMenuAction.Status.UNCERTAIN, "关界面时服务端出错，没能确认关没关上");
        }
        return pending;
    }

    @Override
    public PendingMenuAction closeForTaskBoundary(PlayerContext context, int timeoutTicks, String boundaryReason) {
        requireSubmission(context);
        if (active != null && !active.terminal() && active.kind() == PendingMenuAction.Kind.CLOSE) {
            return active;
        }
        if (active != null && !active.terminal()) {
            active.finish(PendingMenuAction.Status.UNCERTAIN,
                    boundaryReason == null || boundaryReason.isBlank()
                            ? "任务在界面操作确认前就结束了" : boundaryReason);
        }
        // 任务边界收尾时角色可能已离场或尚未具备服务端玩家实体，直接按无需关闭安全结束而不中断收尾。
        if (!(context.player() instanceof ServerPlayer)) {
            PendingMenuAction done = new PendingMenuAction(PendingMenuAction.Kind.CLOSE, context, 0, 0, -1,
                    Math.max(1, timeoutTicks), true, MenuConfirmation.closedToInventory());
            done.finish(PendingMenuAction.Status.CONFIRMED_APPLIED, "角色已离场，无需关闭服务端菜单");
            active = null;
            return done;
        }
        return close(context, timeoutTicks);
    }

    @Override
    public PendingMenuAction poll(PlayerContext context, PendingMenuAction pending) {
        Objects.requireNonNull(context, "context");
        Objects.requireNonNull(pending, "pending");
        if (pending.terminal()) return pending;
        if (!context.isCurrent()) {
            throw new IllegalStateException("不能用过期的角色上下文查询菜单确认");
        }
        if (!pending.fromSamePlayer(context)) {
            pending.finish(PendingMenuAction.Status.UNCERTAIN, "角色对象已经变更，旧菜单操作无法再确认");
            clearIfActive(pending);
            return pending;
        }
        ServerPlayer player = requireServerPlayer(context);
        if (!pending.allowContainerChange() && !pending.matchesSubmittedMenu(player.containerMenu)) {
            pending.finish(PendingMenuAction.Status.DIVERGED, "操作期间容器菜单已被替换");
            clearIfActive(pending);
            return pending;
        }
        MenuConfirmation.Verdict verdict = pending.confirmation() == null
                ? MenuConfirmation.Verdict.APPLIED
                : pending.confirmation().observe(context, pending);
        switch (verdict) {
            case APPLIED -> {
                pending.finish(PendingMenuAction.Status.CONFIRMED_APPLIED, "服务端已确认菜单操作生效");
                clearIfActive(pending);
            }
            case NOT_APPLIED -> {
                pending.finish(PendingMenuAction.Status.CONFIRMED_NOT_APPLIED, "服务端确认菜单操作未生效");
                clearIfActive(pending);
            }
            case DIVERGED -> {
                pending.finish(PendingMenuAction.Status.DIVERGED, "服务端菜单状态与预期不符");
                clearIfActive(pending);
            }
            case PENDING -> {
                if (context.gameTick() >= pending.deadlineTick()) {
                    pending.finish(PendingMenuAction.Status.UNCERTAIN, "等待服务端菜单确认超时");
                    clearIfActive(pending);
                }
            }
        }
        return pending;
    }

    @Override
    public void advance(PlayerContext context) {
        if (context == null || !context.isCurrent()) return;
        if (active != null && !active.terminal()) {
            poll(context, active);
        }
    }

    @Override
    public void revokeForBoundary(String reason) {
        if (active != null && !active.terminal()) {
            active.finish(PendingMenuAction.Status.UNCERTAIN,
                    reason == null || reason.isBlank() ? "会话边界已回收旧菜单操作" : reason);
        }
        active = null;
    }

    // 归还光标上的物品与随身 2×2 合成格残料，防止关闭后物品悬空丢失。
    private static void returnCarriedAndCraftGrid(ServerPlayer player) {
        ItemStack carried = player.inventoryMenu.getCarried();
        if (!carried.isEmpty()) {
            player.inventoryMenu.setCarried(ItemStack.EMPTY);
            player.getInventory().placeItemBackInInventory(carried);
        }
        if (player.inventoryMenu.slots != null && player.inventoryMenu.slots.size() >= 5) {
            for (int slot = 1; slot <= 4; slot++) {
                ItemStack residue = player.inventoryMenu.getSlot(slot).getItem();
                if (!residue.isEmpty()) {
                    player.inventoryMenu.getSlot(slot).set(ItemStack.EMPTY);
                    player.getInventory().placeItemBackInInventory(residue);
                }
            }
        }
        player.getInventory().setChanged();
        player.inventoryMenu.broadcastChanges();
    }

    private PendingMenuAction create(PendingMenuAction.Kind kind, PlayerContext context,
                                     AbstractContainerMenu menu, int slot, int timeoutTicks,
                                     boolean allowContainerChange, MenuConfirmation confirmation) {
        context.tryClaimInteraction();
        PendingMenuAction pending = PendingMenuAction.forMenu(
                kind, context, menu, slot, timeoutTicks, allowContainerChange, confirmation);
        active = pending;
        return pending;
    }

    private void clearIfActive(PendingMenuAction pending) {
        if (pending == active) {
            active = null;
        }
    }

    private void requireSubmission(PlayerContext context) {
        if (context == null || !context.isCurrent()) {
            throw new IllegalStateException("不能用过期的角色上下文提交菜单操作");
        }
    }

    private void requireIdle() {
        if (hasPendingTransaction()) {
            throw new IllegalStateException("上一项菜单操作还没结清，不能提交下一次");
        }
    }

    private static ServerPlayer requireServerPlayer(PlayerContext context) {
        if (context.player() instanceof ServerPlayer serverPlayer) {
            return serverPlayer;
        }
        throw new IllegalStateException("纯服务端菜单入口需要服务端玩家上下文");
    }
}
