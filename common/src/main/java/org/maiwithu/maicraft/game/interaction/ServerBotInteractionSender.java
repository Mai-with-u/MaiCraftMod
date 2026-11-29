// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.interaction;

import java.util.Objects;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

import org.maiwithu.maicraft.game.menu.MenuActions;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 纯服务端角色的 {@link InteractionSender} 实现：面向 {@link ServerPlayer} 与 {@link ServerLevel}
 * 执行切换快捷栏、持续使用物品（进食/饮用/持用）、投掷主手物品、近战攻击、实体右键与方块右键，
 * 通过原版服务端入口完成权威结算与第三人称动画广播，零客户端类依赖。
 */
public final class ServerBotInteractionSender implements InteractionSender {
    private static final Logger LOG = LoggerFactory.getLogger(ServerBotInteractionSender.class);

    private final MenuActions menuActions;
    private PendingInteraction active;
    private boolean activeItemUseWasHeld;
    private boolean deferredMainHandCancel;

    /** 构造服务端交互提交入口，与同角色的服务端菜单操作入口共享每刻交互互斥语义。 */
    public ServerBotInteractionSender(MenuActions menuActions) {
        this.menuActions = Objects.requireNonNull(menuActions, "menuActions");
    }

    @Override
    public PendingInteraction selectHotbar(PlayerContext context, int slot, int timeoutTicks) {
        int selectionLimit = Inventory.getSelectionSize();
        if (slot < 0 || slot >= selectionLimit) {
            throw new IllegalArgumentException("快捷栏格号要在 0 到 " + (selectionLimit - 1) + " 之间");
        }
        if (!acceptSubmission(context)) return null;
        ServerPlayer player = requireServerPlayer(context);
        PendingInteraction pending = createPending(
                PendingInteraction.Kind.SELECT_HOTBAR, context,
                InteractionConfirmation.hotbarSelected(slot), timeoutTicks, null, null);
        try {
            player.getInventory().selected = slot;
            player.inventoryMenu.broadcastChanges();
        } catch (RuntimeException failure) {
            LOG.warn("服务端角色切换快捷栏失败（slot={}）", slot, failure);
            pending.finish(PendingInteraction.Status.UNCERTAIN, "切快捷栏时服务端出错，没能确认切没切过去");
        }
        return poll(context, pending);
    }

    @Override
    public PendingInteraction useItem(PlayerContext context, InteractionHand hand,
                                      InteractionConfirmation confirmation, int timeoutTicks) {
        Objects.requireNonNull(hand, "hand");
        Objects.requireNonNull(confirmation, "confirmation");
        if (!acceptSubmission(context)) return null;
        ServerPlayer player = requireServerPlayer(context);
        ServerLevel level = requireServerLevel(context);
        PendingInteraction pending = createPending(
                PendingInteraction.Kind.USE_ITEM, context, confirmation, timeoutTicks, null, null);
        try {
            // 调原版服务端 useItem 启动进食/饮用/穿甲/持用，后续每刻由 ServerBotPlayer.doTick 自然推进到完成。
            ItemStack stack = player.getItemInHand(hand);
            InteractionResult result = player.gameMode.useItem(player, level, stack, hand);
            activeItemUseWasHeld = player.isUsingItem();
            if (result.shouldSwing()) {
                player.swing(hand, true);
            }
            player.inventoryMenu.broadcastChanges();
        } catch (RuntimeException failure) {
            LOG.warn("服务端角色使用手持物品失败（hand={}）", hand, failure);
            pending.finish(PendingInteraction.Status.UNCERTAIN, "使用手上的东西时服务端出错，没能确认这一下生效没有");
        }
        return poll(context, pending);
    }

    @Override
    public PendingInteraction releaseUsingItem(PlayerContext context, PendingInteraction pending) {
        if (!claimSubmission(context)) return null;
        if (pending == null || pending != active
                || (pending.kind() != PendingInteraction.Kind.USE_ITEM
                && pending.kind() != PendingInteraction.Kind.USE_BLOCK)) {
            throw new IllegalArgumentException("这条等待记录不是正在等确认的那一下");
        }
        ServerPlayer player = requireServerPlayer(context);
        PendingInteraction release = createPending(
                PendingInteraction.Kind.RELEASE_ITEM, context,
                InteractionConfirmation.itemUseStopped(), 10, null, null);
        try {
            if (player.isUsingItem()) {
                player.releaseUsingItem();
            }
            player.inventoryMenu.broadcastChanges();
        } catch (RuntimeException failure) {
            LOG.warn("服务端角色松开使用物品失败", failure);
            release.finish(PendingInteraction.Status.UNCERTAIN, "松开使用键时服务端出错，没能确认松没松开");
        }
        return poll(context, release);
    }

    @Override
    public PendingInteraction cancelMainHandUse(PlayerContext context, PendingInteraction pending) {
        if (!claimSubmission(context)) return null;
        if (pending == null || pending != active || pending.kind() != PendingInteraction.Kind.USE_ITEM) {
            throw new IllegalArgumentException("这条等待记录不是正在等确认的主手持用");
        }
        ServerPlayer player = requireServerPlayer(context);
        if (player.isUsingItem() && player.getUsedItemHand() != InteractionHand.MAIN_HAND) {
            throw new IllegalStateException("主手停手停不了副手正在用的东西");
        }
        deferredMainHandCancel = false;
        int replacement = UseCancelSlot.pick(player.getInventory());
        PendingInteraction cancel = createPending(
                PendingInteraction.Kind.SELECT_HOTBAR, context,
                InteractionConfirmation.hotbarSelected(replacement), 10, null, null);
        try {
            // 直接停止持用并切换快捷栏，不触发弓弩释放射击。
            if (player.isUsingItem()) {
                player.stopUsingItem();
            }
            player.getInventory().selected = replacement;
            player.inventoryMenu.broadcastChanges();
        } catch (RuntimeException failure) {
            LOG.warn("服务端角色取消主手持用失败", failure);
            cancel.finish(PendingInteraction.Status.UNCERTAIN, "取消主手持用时服务端出错");
        }
        return poll(context, cancel);
    }

    @Override
    public boolean deferMainHandUseCancellation(PlayerContext context, PendingInteraction pending) {
        if (context == null || !(context.player() instanceof ServerPlayer player) || !ownsItemUse(pending)
                || player.getUsedItemHand() != InteractionHand.MAIN_HAND) {
            return false;
        }
        deferredMainHandCancel = true;
        return true;
    }

    @Override
    public PendingInteraction dropSelected(PlayerContext context, ItemStack expectedSelected, boolean fullStack,
                                           InteractionConfirmation confirmation, int timeoutTicks) {
        if (!acceptSubmission(context)) return null;
        ServerPlayer player = requireServerPlayer(context);
        if (player.containerMenu != player.inventoryMenu
                || !player.containerMenu.getCarried().isEmpty()
                || player.isUsingItem()) {
            throw new IllegalStateException("丢手上的东西要先回到常规背包状态、光标不挂东西且未在持续使用");
        }
        if (player.getInventory().selected < 0 || player.getInventory().selected > 8
                || expectedSelected == null || expectedSelected.isEmpty()
                || !ItemStack.matches(player.getMainHandItem(), expectedSelected)) {
            throw new IllegalStateException("出手丢之前手上的东西已经变了");
        }
        Objects.requireNonNull(confirmation, "丢东西要给出手上扣数与东西落地的确认条件");
        PendingInteraction pending = createPending(
                PendingInteraction.Kind.DROP_SELECTED, context, confirmation, timeoutTicks, null, null);
        try {
            boolean dropped = player.drop(fullStack);
            if (dropped) {
                player.swing(InteractionHand.MAIN_HAND, true);
                player.inventoryMenu.broadcastChanges();
            } else {
                pending.finish(PendingInteraction.Status.CONFIRMED_NOT_APPLIED,
                        "原版没把手上这一组丢出去，东西还在原处");
            }
        } catch (RuntimeException failure) {
            LOG.warn("服务端角色投掷主手物品失败", failure);
            pending.finish(PendingInteraction.Status.UNCERTAIN, "丢东西时服务端出错，没能确认丢没丢出去");
        }
        return poll(context, pending);
    }

    @Override
    public PendingInteraction attack(PlayerContext context, Entity target,
                                     InteractionConfirmation confirmation, int timeoutTicks) {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(confirmation, "confirmation");
        if (!acceptSubmission(context)) return null;
        ServerPlayer player = requireServerPlayer(context);
        PendingInteraction pending = createPending(
                PendingInteraction.Kind.ATTACK_ENTITY, context, confirmation, timeoutTicks, null, null);
        pending.attachAttackTarget(target.getId());
        try {
            player.attack(target);
            player.swing(InteractionHand.MAIN_HAND, true);
        } catch (RuntimeException failure) {
            LOG.warn("服务端角色攻击实体失败（target={}）", target.getId(), failure);
            pending.finish(PendingInteraction.Status.UNCERTAIN, "攻击实体时服务端出错，没能确认打没打中");
        }
        return poll(context, pending);
    }

    @Override
    public PendingInteraction interact(PlayerContext context, Entity target, InteractionHand hand,
                                       InteractionConfirmation confirmation, int timeoutTicks) {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(hand, "hand");
        Objects.requireNonNull(confirmation, "confirmation");
        if (!acceptSubmission(context)) return null;
        ServerPlayer player = requireServerPlayer(context);
        PendingInteraction pending = createPending(
                PendingInteraction.Kind.INTERACT_ENTITY, context, confirmation, timeoutTicks, null, null);
        try {
            // 参照原版右键实体顺序：先试带局部命中点的 interactAt，不消费再走标准 interactOn。
            Vec3 localHit = target.getBoundingBox().getCenter().subtract(target.position());
            InteractionResult result = target.interactAt(player, localHit, hand);
            if (!result.consumesAction()) {
                result = player.interactOn(target, hand);
            }
            pending.noteNativeAnswer(result.consumesAction());
            if (result.shouldSwing()) {
                player.swing(hand, true);
            }
            player.inventoryMenu.broadcastChanges();
        } catch (RuntimeException failure) {
            LOG.warn("服务端角色右键实体失败（target={}）", target.getId(), failure);
            pending.finish(PendingInteraction.Status.UNCERTAIN, "右键实体时服务端出错，没能确认这一下生效没有");
        }
        return poll(context, pending);
    }

    @Override
    public PendingInteraction useBlock(PlayerContext context, InteractionHand hand, BlockHitResult hit,
                                       InteractionConfirmation confirmation, int timeoutTicks) {
        Objects.requireNonNull(hand, "hand");
        Objects.requireNonNull(hit, "hit");
        Objects.requireNonNull(confirmation, "confirmation");
        if (!acceptSubmission(context)) return null;
        ServerPlayer player = requireServerPlayer(context);
        ServerLevel level = requireServerLevel(context);
        PendingInteraction pending = createPending(
                PendingInteraction.Kind.USE_BLOCK, context, confirmation, timeoutTicks, null, null);
        try {
            ItemStack stack = player.getItemInHand(hand);
            InteractionResult result = player.gameMode.useItemOn(player, level, stack, hand, hit);
            if (result.shouldSwing()) {
                player.swing(hand, true);
            }
            player.inventoryMenu.broadcastChanges();
        } catch (RuntimeException failure) {
            LOG.warn("服务端角色右键方块失败（pos={}）", hit.getBlockPos(), failure);
            pending.finish(PendingInteraction.Status.UNCERTAIN, "右键方块时服务端出错，没能确认这一下生效没有");
        }
        return poll(context, pending);
    }

    @Override
    public PendingInteraction wakeFromBed(PlayerContext context, InteractionConfirmation confirmation,
                                          int timeoutTicks) {
        Objects.requireNonNull(confirmation, "confirmation");
        if (!acceptSubmission(context)) return null;
        ServerPlayer player = requireServerPlayer(context);
        PendingInteraction pending = createPending(
                PendingInteraction.Kind.WAKE_FROM_BED, context, confirmation, timeoutTicks, null, null);
        try {
            if (player.isSleeping()) {
                player.stopSleepInBed(true, true);
            }
        } catch (RuntimeException failure) {
            LOG.warn("服务端角色起床失败", failure);
            pending.finish(PendingInteraction.Status.UNCERTAIN, "起床时服务端出错，没能确认起没起来");
        }
        return poll(context, pending);
    }

    @Override
    public PendingInteraction startBreaking(PlayerContext context, BlockHitResult hit, int timeoutTicks) {
        Objects.requireNonNull(hit, "hit");
        if (!acceptSubmission(context)) return null;
        BlockPos pos = hit.getBlockPos().immutable();
        PendingInteraction pending = createPending(
                PendingInteraction.Kind.BREAK_BLOCK, context,
                InteractionConfirmation.blockBecomesAir(pos, requireServerLevel(context).getBlockState(pos)),
                timeoutTicks, pos, hit.getDirection());
        pending.finish(PendingInteraction.Status.CONFIRMED_NOT_APPLIED, "纯服务端持续挖掘尚未接入");
        return pending;
    }

    @Override
    public PendingInteraction continueBreaking(PlayerContext context, PendingInteraction pending) {
        return pending;
    }

    @Override
    public PendingInteraction cancelBreaking(PlayerContext context, PendingInteraction pending) {
        if (pending != null && !pending.terminal()) {
            pending.finish(PendingInteraction.Status.CANCELLED, "服务端角色已停止挖掘");
        }
        if (pending == active) active = null;
        return pending;
    }

    @Override
    public PendingInteraction cancelBreakingForTaskBoundary(
            PlayerContext context, PendingInteraction pending, String boundaryReason) {
        return cancelBreaking(context, pending);
    }

    @Override
    public PendingInteraction creativeSetSlot(PlayerContext context, int inventorySlot,
                                              ItemStack expected, int timeoutTicks) {
        if (!acceptSubmission(context)) return null;
        ServerPlayer player = requireServerPlayer(context);
        if (!player.getAbilities().instabuild) {
            throw new IllegalStateException("不在创造模式，不能凭空往背包里放东西");
        }
        ItemStack frozen = expected.copy();
        PendingInteraction pending = createPending(
                PendingInteraction.Kind.CREATIVE_SET_SLOT, context,
                InteractionConfirmation.inventorySlot(inventorySlot, frozen), timeoutTicks, null, null);
        try {
            player.getInventory().setItem(inventorySlot, frozen.copy());
            player.inventoryMenu.broadcastChanges();
        } catch (RuntimeException failure) {
            pending.finish(PendingInteraction.Status.UNCERTAIN, "创造模式设置物品格时服务端出错");
        }
        return poll(context, pending);
    }

    @Override
    public PendingInteraction submitProtocol(PlayerContext context, String operation, Runnable submission,
                                             InteractionConfirmation confirmation, int timeoutTicks) {
        return submitCustom(context, operation, submission, confirmation, timeoutTicks);
    }

    @Override
    public PendingInteraction submitControlProtocol(PlayerContext context, String operation, Runnable submission,
                                                    InteractionConfirmation confirmation, int timeoutTicks) {
        return submitCustom(context, operation, submission, confirmation, timeoutTicks);
    }

    private PendingInteraction submitCustom(PlayerContext context, String operation, Runnable submission,
                                            InteractionConfirmation confirmation, int timeoutTicks) {
        Objects.requireNonNull(submission, "submission");
        Objects.requireNonNull(confirmation, "confirmation");
        if (!acceptSubmission(context)) return null;
        PendingInteraction pending = createPending(
                PendingInteraction.Kind.MOD_PROTOCOL, context, confirmation, timeoutTicks, null, null);
        try {
            submission.run();
        } catch (RuntimeException failure) {
            String label = operation == null || operation.isBlank() ? "执行自定义操作" : operation;
            pending.finish(PendingInteraction.Status.UNCERTAIN, label + "时服务端出错，没能确认生效没有");
        }
        return poll(context, pending);
    }

    @Override
    public boolean ownsItemUse(PendingInteraction pending) {
        if (pending == null || pending != active) return false;
        if (pending.kind() == PendingInteraction.Kind.USE_ITEM) {
            return !pending.terminal() || pending.status() == PendingInteraction.Status.CONFIRMED_APPLIED;
        }
        return pending.kind() == PendingInteraction.Kind.USE_BLOCK
                && pending.status() == PendingInteraction.Status.CONFIRMED_APPLIED;
    }

    @Override
    public PendingInteraction retireOneShotForTaskBoundary(
            PlayerContext context, PendingInteraction pending, String boundaryReason) {
        if (pending == null) return null;
        if (!pending.terminal()) {
            pending.finish(PendingInteraction.Status.UNCERTAIN,
                    normalizeReason(boundaryReason, "任务在交互确认前就结束了"));
        }
        if (pending == active) active = null;
        return pending;
    }

    @Override
    public void deferBreakCancellationForTaskBoundary(PendingInteraction pending, String boundaryReason) {
        if (pending != null && !pending.terminal()) {
            pending.finish(PendingInteraction.Status.CANCELLED, normalizeReason(boundaryReason, "任务结束停止挖掘"));
        }
        if (pending == active) active = null;
    }

    @Override
    public void abandonOneShotForTaskBoundary(PendingInteraction pending, String boundaryReason) {
        retireOneShotForTaskBoundary(null, pending, boundaryReason);
    }

    @Override
    public PendingInteraction settleItemUseForTaskBoundary(
            PlayerContext context, PendingInteraction pending, String boundaryReason) {
        if (pending == null) return null;
        // 任务边界结束持用时主动停止正在进行的使用动作，防止下线或切换任务后角色继续吃喝蓄力。
        if (context != null && context.player() instanceof ServerPlayer player && player.isUsingItem()) {
            player.stopUsingItem();
            player.inventoryMenu.broadcastChanges();
        }
        if (!pending.terminal()) {
            pending.finish(PendingInteraction.Status.UNCERTAIN,
                    normalizeReason(boundaryReason, "任务在持用确认前就结束了"));
        }
        if (pending == active) {
            active = null;
            activeItemUseWasHeld = false;
            deferredMainHandCancel = false;
        }
        return pending;
    }

    @Override
    public PendingInteraction poll(PlayerContext context, PendingInteraction pending) {
        Objects.requireNonNull(context, "context");
        Objects.requireNonNull(pending, "pending");
        if (pending.terminal()) return pending;
        if (!context.isCurrent()) {
            throw new IllegalStateException("不能用过期的角色上下文查询交互确认");
        }
        if (!pending.fromSamePlayer(context)) {
            pending.finish(PendingInteraction.Status.UNCERTAIN, "角色对象已经变更，旧交互无法再确认");
            clearIfActive(pending);
            return pending;
        }
        InteractionConfirmation confirmation = pending.confirmation();
        InteractionConfirmation.Verdict verdict = confirmation == null
                ? InteractionConfirmation.Verdict.APPLIED
                : confirmation.observe(context);
        settleVerdict(context, pending, confirmation, verdict);
        return pending;
    }

    private void settleVerdict(PlayerContext context, PendingInteraction pending,
                               InteractionConfirmation confirmation,
                               InteractionConfirmation.Verdict verdict) {
        switch (verdict) {
            case APPLIED -> {
                if (pending.countStable(context.gameTick())) {
                    pending.finish(PendingInteraction.Status.CONFIRMED_APPLIED, "服务端已确认操作生效");
                }
            }
            case NOT_APPLIED -> {
                pending.finish(PendingInteraction.Status.CONFIRMED_NOT_APPLIED, "服务端确认该操作未生效");
                clearIfActive(pending);
            }
            case DIVERGED -> {
                pending.finish(PendingInteraction.Status.DIVERGED, "服务端世界状态与预期不一致");
                clearIfActive(pending);
            }
            case PENDING -> {
                pending.resetStable(context.gameTick());
                // 持续持用在服务端已自然结束但确认条件未成立时，不再干等到期限才收场。
                if (pending.kind() == PendingInteraction.Kind.USE_ITEM
                        && activeItemUseWasHeld
                        && context.player() != null
                        && !context.player().isUsingItem()) {
                    pending.finish(
                            confirmation != null && confirmation.expiryMeansNotApplied()
                                    ? PendingInteraction.Status.CONFIRMED_NOT_APPLIED
                                    : PendingInteraction.Status.UNCERTAIN,
                            "持续使用已结束，但未观察到预期变化");
                    clearIfActive(pending);
                } else if (context.gameTick() >= pending.deadlineTick()) {
                    pending.finish(
                            confirmation != null && confirmation.expiryMeansNotApplied()
                                    ? PendingInteraction.Status.CONFIRMED_NOT_APPLIED
                                    : PendingInteraction.Status.UNCERTAIN,
                            "等待服务端确认超时");
                    clearIfActive(pending);
                }
            }
        }
    }

    @Override
    public void advance(PlayerContext context) {
        if (context == null || !context.isCurrent()) return;
        if (deferredMainHandCancel && context.player() instanceof ServerPlayer player) {
            deferredMainHandCancel = false;
            if (player.isUsingItem()) {
                player.stopUsingItem();
                player.inventoryMenu.broadcastChanges();
            }
            if (active != null && !active.terminal()) {
                active.finish(PendingInteraction.Status.CANCELLED, "已在下一刻取消主手持用");
            }
            active = null;
            activeItemUseWasHeld = false;
            return;
        }
        if (active != null && !active.terminal()) {
            poll(context, active);
        }
    }

    @Override
    public void revokeForBoundary(String reason) {
        if (active != null && !active.terminal()) {
            active.finish(PendingInteraction.Status.UNCERTAIN, normalizeReason(reason, "会话边界已回收旧交互"));
        }
        active = null;
        activeItemUseWasHeld = false;
        deferredMainHandCancel = false;
    }

    private boolean acceptSubmission(PlayerContext context) {
        if (context == null || !context.isCurrent()) {
            throw new IllegalStateException("不能用过期的角色上下文提交交互");
        }
        if (active != null && !active.terminal()) return false;
        if (menuActions.hasPendingTransaction()) return false;
        return context.tryClaimInteraction();
    }

    private boolean claimSubmission(PlayerContext context) {
        if (context == null || !context.isCurrent()) {
            throw new IllegalStateException("不能用过期的角色上下文提交交互");
        }
        return context.tryClaimInteraction();
    }

    private PendingInteraction createPending(PendingInteraction.Kind kind, PlayerContext context,
                                             InteractionConfirmation confirmation, int timeoutTicks,
                                             BlockPos breakTarget, Direction breakFace) {
        // 服务端本身就是权威结算端，无需额外跨刻等待预测回滚，1 刻满足确认条件即落定。
        PendingInteraction pending = new PendingInteraction(
                kind, context, timeoutTicks, 1, confirmation, breakTarget, breakFace);
        active = pending;
        if (kind != PendingInteraction.Kind.USE_ITEM) {
            activeItemUseWasHeld = false;
        }
        return pending;
    }

    private void clearIfActive(PendingInteraction pending) {
        if (pending == active && pending.kind() != PendingInteraction.Kind.USE_ITEM
                && pending.kind() != PendingInteraction.Kind.USE_BLOCK) {
            active = null;
        }
    }

    private static ServerPlayer requireServerPlayer(PlayerContext context) {
        if (context.player() instanceof ServerPlayer serverPlayer) {
            return serverPlayer;
        }
        throw new IllegalStateException("纯服务端交互入口需要服务端玩家上下文");
    }

    private static ServerLevel requireServerLevel(PlayerContext context) {
        if (context.gameLevel() instanceof ServerLevel serverLevel) {
            return serverLevel;
        }
        throw new IllegalStateException("纯服务端交互入口需要服务端世界上下文");
    }

    private static String normalizeReason(String reason, String fallback) {
        return reason == null || reason.isBlank() ? fallback : reason;
    }
}
