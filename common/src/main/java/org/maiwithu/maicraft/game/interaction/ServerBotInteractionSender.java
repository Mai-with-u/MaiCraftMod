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
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

import org.maiwithu.maicraft.game.menu.MenuActions;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 纯服务端角色的 {@link InteractionSender} 实现：面向 {@link ServerPlayer} 与 {@link ServerLevel}
 * 执行切换快捷栏、持续挖掘（含逐刻破坏裂纹动画、真实工具耗时与消耗结算）、持续使用物品（进食/饮用/拉弓/举盾与松手）、
 * 投掷主手物品、近战攻击、实体右键与方块右键，通过原版服务端入口完成权威结算与第三人称动画广播，零客户端类依赖。
 */
public final class ServerBotInteractionSender implements InteractionSender {
    private static final Logger LOG = LoggerFactory.getLogger(ServerBotInteractionSender.class);

    /** 当前持续挖掘的进度与第三人称裂纹状态。 */
    private static final class BreakingProgress {
        final int playerId;
        final ServerLevel level;
        final BlockPos pos;
        BlockState state;
        float progress;
        int lastStage = -1;

        BreakingProgress(int playerId, ServerLevel level, BlockPos pos, BlockState state) {
            this.playerId = playerId;
            this.level = level;
            this.pos = pos;
            this.state = state;
        }
    }

    private final MenuActions menuActions;
    private PendingInteraction active;
    private PendingInteraction auxiliary;
    private BreakingProgress breaking;
    private boolean activeItemUseWasHeld;
    private boolean deferredMainHandCancel;

    /** 构造服务端交互提交入口，与同角色的服务端菜单操作入口共享每刻交互互斥语义。 */
    public ServerBotInteractionSender(MenuActions menuActions) {
        this.menuActions = Objects.requireNonNull(menuActions, "menuActions");
    }

    /**
     * 服务端判断本次原版交互是否应向周围广播第三人称挥手动画：
     * 原版 {@code InteractionResult.sidedSuccess(false)} 在服务端返回 {@code CONSUME}（{@code shouldSwing()} 为假），
     * 正常玩家由客户端补发挥手包；纯服务端角色无客户端，因此凡消费了动作且未进入持续持用（进食、拉弓、举盾、刷子）时主动挥手。
     */
    static boolean shouldSwingOnServer(InteractionResult result, boolean currentlyUsingItem) {
        return result != null && (result.shouldSwing() || (result.consumesAction() && !currentlyUsingItem));
    }

    /** 根据累计破坏进度换算原版 0~9 破坏裂纹阶段；未起进度返回 -1（无裂纹）。 */
    static int destroyStage(float progress) {
        if (!Float.isFinite(progress) || progress <= 0.0F) return -1;
        return Math.min(9, (int) (progress * 10.0F));
    }

    /** 累计破坏进度是否达到破坏完成阈值（1.0）。 */
    static boolean breakCompleted(float progress) {
        return Float.isFinite(progress) && progress >= 1.0F;
    }

    /** 同一目标、同一角色且未过期的近战攻击是否仍在等待确认，避免同目标重复挥击。 */
    static boolean sameTargetAttackAwaiting(PendingInteraction current, PlayerContext context, int targetId) {
        return current != null && !current.terminal()
                && current.kind() == PendingInteraction.Kind.ATTACK_ENTITY
                && current.attackTargetId() == targetId
                && current.fromSamePlayer(context)
                && context.gameTick() < current.deadlineTick();
    }

    @Override
    public PendingInteraction tryAuxiliaryBlockUse(PlayerContext context, BlockHitResult hit,
                                                   InteractionConfirmation confirmation, int timeoutTicks) {
        if (context == null || !context.canInteractThisTick()
                || (active != null && !active.terminal())
                || menuActions.hasPendingTransaction()
                || (auxiliary != null && !auxiliary.terminal())) {
            return null;
        }
        PendingInteraction previous = active;
        auxiliary = useBlock(context, InteractionHand.OFF_HAND, hit, confirmation, timeoutTicks);
        active = previous;
        return auxiliary;
    }

    @Override
    public PendingInteraction selectHotbar(PlayerContext context, int slot, int timeoutTicks) {
        int selectionLimit = Inventory.getSelectionSize();
        if (slot < 0 || slot >= selectionLimit) {
            throw new IllegalArgumentException("快捷栏格号要在 0 到 " + (selectionLimit - 1) + " 之间");
        }
        return InteractionSubmission.submitOnce(context,
                c -> installOnce(PendingInteraction.Kind.SELECT_HOTBAR, c,
                        InteractionConfirmation.hotbarSelected(slot), timeoutTicks),
                pending -> {
                    ServerPlayer player = requireServerPlayer(context);
                    player.getInventory().selected = slot;
                    player.inventoryMenu.broadcastChanges();
                },
                failure -> LOG.warn("服务端角色切换快捷栏失败（slot={}）", slot, failure),
                "切快捷栏时服务端出错，没能确认切没切过去", this);
    }

    @Override
    public PendingInteraction useItem(PlayerContext context, InteractionHand hand,
                                      InteractionConfirmation confirmation, int timeoutTicks) {
        Objects.requireNonNull(hand, "hand");
        Objects.requireNonNull(confirmation, "confirmation");
        return InteractionSubmission.submitOnce(context, c -> {
            if (!acceptSubmission(c)) return null;
            requireServerLevel(c);
            return createPending(
                    PendingInteraction.Kind.USE_ITEM, c, confirmation, timeoutTicks, null, null);
        }, pending -> {
            // 调原版服务端 useItem 启动进食/饮用/穿甲/拉弓/举盾/甩竿收竿，后续每刻由 ServerBotPlayer.doTick 自然推进。
            ServerPlayer player = requireServerPlayer(context);
            ServerLevel level = requireServerLevel(context);
            player.resetLastActionTime();
            ItemStack stack = player.getItemInHand(hand);
            InteractionResult result = player.gameMode.useItem(player, level, stack, hand);
            activeItemUseWasHeld = player.isUsingItem();
            if (shouldSwingOnServer(result, activeItemUseWasHeld)) {
                player.swing(hand, true);
            }
            broadcastMenus(player);
        }, failure -> LOG.warn("服务端角色使用手持物品失败（hand={}）", hand, failure),
                "使用手上的东西时服务端出错，没能确认这一下生效没有", this);
    }

    @Override
    public PendingInteraction releaseUsingItem(PlayerContext context, PendingInteraction pending) {
        return InteractionSubmission.submitOnce(context, c -> {
            // 持续动作的收尾只占用本刻交互机会，不查旧动作是否结清：松手本来就是对在途动作的结清。
            if (!claimSubmission(c)) return null;
            if (pending == null || (pending != active && pending != auxiliary)
                    || (pending.kind() != PendingInteraction.Kind.USE_ITEM
                    && pending.kind() != PendingInteraction.Kind.USE_BLOCK)) {
                throw new IllegalArgumentException("这条等待记录不是正在等确认的那一下");
            }
            // 松手闸门只占机会，不查旧动作，现场核对留在建记录前。
            requireServerPlayer(c);
            PendingInteraction release = createPending(
                    PendingInteraction.Kind.RELEASE_ITEM, c,
                    InteractionConfirmation.itemUseStopped(), 10, null, null);
            activeItemUseWasHeld = false;
            return release;
        }, release -> {
            ServerPlayer player = requireServerPlayer(context);
            player.resetLastActionTime();
            if (player.isUsingItem()) {
                player.releaseUsingItem();
            }
            player.inventoryMenu.broadcastChanges();
        }, failure -> LOG.warn("服务端角色松开使用物品失败", failure),
                "松开使用键时服务端出错，没能确认松没松开", this);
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
        return InteractionSubmission.submitOnce(context, c -> {
            if (!acceptSubmission(c)) return null;
            ServerPlayer player = requireServerPlayer(c);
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
            return createPending(
                    PendingInteraction.Kind.DROP_SELECTED, c, confirmation, timeoutTicks, null, null);
        }, pending -> {
            ServerPlayer player = requireServerPlayer(context);
            boolean dropped = player.drop(fullStack);
            if (dropped) {
                player.swing(InteractionHand.MAIN_HAND, true);
                player.inventoryMenu.broadcastChanges();
            } else {
                pending.finish(PendingInteraction.Status.CONFIRMED_NOT_APPLIED,
                        "原版没把手上这一组丢出去，东西还在原处");
            }
        }, failure -> LOG.warn("服务端角色投掷主手物品失败", failure),
                "丢东西时服务端出错，没能确认丢没丢出去", this);
    }

    @Override
    public PendingInteraction attack(PlayerContext context, Entity target,
                                     InteractionConfirmation confirmation, int timeoutTicks) {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(confirmation, "confirmation");
        if (context == null || !context.isCurrent()) {
            throw new IllegalStateException("不能用过期的角色上下文提交交互");
        }
        // 同一目标的挥击仍在等确认时直接复用现有等待，避免连挥。
        if (sameTargetAttackAwaiting(active, context, target.getId())) {
            return active;
        }
        return InteractionSubmission.submitOnce(context, c -> {
            PendingInteraction pending =
                    installOnce(PendingInteraction.Kind.ATTACK_ENTITY, c, confirmation, timeoutTicks);
            if (pending != null) pending.attachAttackTarget(target.getId());
            return pending;
        }, pending -> {
            ServerPlayer player = requireServerPlayer(context);
            // 原版 ServerPlayer.attack 内部结算攻击冷却倍率、附魔、击退与武器耐久，并重置攻击冷却计数。
            player.resetLastActionTime();
            player.attack(target);
            player.swing(InteractionHand.MAIN_HAND, true);
            player.inventoryMenu.broadcastChanges();
        }, failure -> LOG.warn("服务端角色攻击实体失败（target={}）", target.getId(), failure),
                "攻击实体时服务端出错，没能确认打没打中", this);
    }

    @Override
    public PendingInteraction interact(PlayerContext context, Entity target, InteractionHand hand,
                                       InteractionConfirmation confirmation, int timeoutTicks) {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(hand, "hand");
        Objects.requireNonNull(confirmation, "confirmation");
        return InteractionSubmission.submitOnce(context,
                c -> installOnce(PendingInteraction.Kind.INTERACT_ENTITY, c, confirmation, timeoutTicks),
                pending -> {
                    ServerPlayer player = requireServerPlayer(context);
                    // 记录右键实体的双端手势现场（潜行、距离、乘客、泡水时长），交互未生效时提供完整诊断。
                    pending.noteEntityUseScene(EntityUseScene.of(player, target));
                    // 参照原版右键实体顺序：先试带局部命中点的 interactAt，不消费再走标准 interactOn。
                    Vec3 localHit = target.getBoundingBox().getCenter().subtract(target.position());
                    InteractionResult result = target.interactAt(player, localHit, hand);
                    if (!result.consumesAction()) {
                        result = player.interactOn(target, hand);
                    }
                    pending.noteNativeAnswer(result.consumesAction());
                    if (shouldSwingOnServer(result, player.isUsingItem())) {
                        player.swing(hand, true);
                    }
                    broadcastMenus(player);
                },
                failure -> LOG.warn("服务端角色右键实体失败（target={}）", target.getId(), failure),
                "右键实体时服务端出错，没能确认这一下生效没有", this);
    }

    @Override
    public PendingInteraction useBlock(PlayerContext context, InteractionHand hand, BlockHitResult hit,
                                       InteractionConfirmation confirmation, int timeoutTicks) {
        Objects.requireNonNull(hand, "hand");
        Objects.requireNonNull(hit, "hit");
        Objects.requireNonNull(confirmation, "confirmation");
        return InteractionSubmission.submitOnce(context, c -> {
            if (!acceptSubmission(c)) return null;
            requireServerLevel(c);
            return createPending(
                    PendingInteraction.Kind.USE_BLOCK, c, confirmation, timeoutTicks, null, null);
        }, pending -> {
            ServerPlayer player = requireServerPlayer(context);
            ServerLevel level = requireServerLevel(context);
            player.resetLastActionTime();
            ItemStack stack = player.getItemInHand(hand);
            InteractionResult result = player.gameMode.useItemOn(player, level, stack, hand, hit);
            pending.noteNativeAnswer(result.consumesAction());
            activeItemUseWasHeld = player.isUsingItem();
            if (shouldSwingOnServer(result, activeItemUseWasHeld)) {
                player.swing(hand, true);
            }
            broadcastMenus(player);
        }, failure -> LOG.warn("服务端角色右键方块失败（pos={}）", hit.getBlockPos(), failure),
                "右键方块时服务端出错，没能确认这一下生效没有", this);
    }

    @Override
    public PendingInteraction wakeFromBed(PlayerContext context, InteractionConfirmation confirmation,
                                          int timeoutTicks) {
        Objects.requireNonNull(confirmation, "confirmation");
        return InteractionSubmission.submitOnce(context,
                c -> installOnce(PendingInteraction.Kind.WAKE_FROM_BED, c, confirmation, timeoutTicks),
                pending -> {
                    ServerPlayer player = requireServerPlayer(context);
                    if (player.isSleeping()) {
                        player.stopSleepInBed(true, true);
                    }
                },
                failure -> LOG.warn("服务端角色起床失败", failure),
                "起床时服务端出错，没能确认起没起来", this);
    }

    @Override
    public PendingInteraction startBreaking(PlayerContext context, BlockHitResult hit, int timeoutTicks) {
        Objects.requireNonNull(hit, "hit");
        if (!acceptSubmission(context)) return null;
        ServerPlayer player = requireServerPlayer(context);
        ServerLevel level = requireServerLevel(context);
        BlockPos pos = hit.getBlockPos().immutable();
        BlockState before = level.isLoaded(pos) ? level.getBlockState(pos) : null;
        PendingInteraction pending = createPending(
                PendingInteraction.Kind.BREAK_BLOCK, context,
                before == null ? InteractionConfirmation.pending()
                        : InteractionConfirmation.blockBecomesAir(pos, before),
                timeoutTicks, pos, hit.getDirection());
        if (before == null || before.isAir()) {
            return poll(context, pending);
        }
        // 按原版规则核对游戏模式限制与方块硬度，不绕过基岩或冒险模式规则。
        if (player.blockActionRestricted(level, pos, player.gameMode.getGameModeForPlayer())) {
            pending.finish(PendingInteraction.Status.CONFIRMED_NOT_APPLIED, "当前游戏模式不允许破坏该方块");
            clearIfActive(pending);
            return pending;
        }
        boolean creative = player.getAbilities().instabuild;
        float stepProgress = before.getDestroyProgress(player, level, pos);
        if (!creative && (before.getDestroySpeed(level, pos) < 0.0F || stepProgress <= 0.0F)) {
            pending.finish(PendingInteraction.Status.CONFIRMED_NOT_APPLIED, "该方块无法被破坏");
            clearIfActive(pending);
            return pending;
        }
        try {
            player.resetLastActionTime();
            player.swing(InteractionHand.MAIN_HAND, true);
            if (creative || breakCompleted(stepProgress)) {
                finishBreakOnServer(context, player, level, pos, before, pending);
            } else {
                BreakingProgress session = new BreakingProgress(player.getId(), level, pos, before);
                session.progress = stepProgress;
                breaking = session;
                updateBreakCrack(session);
            }
        } catch (RuntimeException failure) {
            LOG.warn("服务端角色开挖方块失败（pos={}）", pos, failure);
            clearBreakingCrack();
            pending.finish(PendingInteraction.Status.UNCERTAIN, "开挖方块时服务端出错，没能确认挖没挖动");
            clearIfActive(pending);
        }
        return poll(context, pending);
    }

    @Override
    public PendingInteraction continueBreaking(PlayerContext context, PendingInteraction pending) {
        Objects.requireNonNull(context, "context");
        Objects.requireNonNull(pending, "pending");
        if (!context.isCurrent()) {
            throw new IllegalStateException("不能用过期的角色上下文继续挖掘");
        }
        if (pending.terminal()) return pending;
        if (pending != active || pending.kind() != PendingInteraction.Kind.BREAK_BLOCK) {
            throw new IllegalArgumentException("这条等待记录不是正在等确认的挖掘");
        }
        poll(context, pending);
        if (pending.terminal() || pending.lastNativeTick() == context.gameTick()) {
            if (pending.terminal()) clearBreakingCrack();
            return pending;
        }
        if (!claimSubmission(context)) return pending;
        ServerPlayer player = requireServerPlayer(context);
        ServerLevel level = requireServerLevel(context);
        BlockPos pos = pending.breakTarget();
        if (pos == null || !level.isLoaded(pos)) return poll(context, pending);
        BlockState live = level.getBlockState(pos);
        if (live.isAir()) {
            clearBreakingCrack();
            return poll(context, pending);
        }
        boolean creative = player.getAbilities().instabuild;
        float delta = live.getDestroyProgress(player, level, pos);
        if (!creative && (live.getDestroySpeed(level, pos) < 0.0F || delta <= 0.0F)) {
            clearBreakingCrack();
            pending.finish(PendingInteraction.Status.CONFIRMED_NOT_APPLIED, "当前无法继续破坏该方块");
            clearIfActive(pending);
            return pending;
        }
        try {
            BreakingProgress session = ensureBreakingSession(player, level, pos, live);
            session.progress += delta;
            pending.nativeAdvanced(context.gameTick());
            player.resetLastActionTime();
            player.swing(InteractionHand.MAIN_HAND, true);
            if (creative || breakCompleted(session.progress)) {
                finishBreakOnServer(context, player, level, pos, live, pending);
            } else {
                updateBreakCrack(session);
            }
        } catch (RuntimeException failure) {
            LOG.warn("服务端角色持续挖掘方块失败（pos={}）", pos, failure);
            clearBreakingCrack();
            pending.finish(PendingInteraction.Status.UNCERTAIN, "接着挖方块时服务端出错，没能确认这一格挖没挖开");
            clearIfActive(pending);
        }
        return poll(context, pending);
    }

    @Override
    public PendingInteraction cancelBreaking(PlayerContext context, PendingInteraction pending) {
        clearBreakingCrack();
        if (pending != null && !pending.terminal()) {
            pending.finish(PendingInteraction.Status.CANCELLED, "服务端角色已停止挖掘");
        }
        if (pending == active) active = null;
        return pending;
    }

    @Override
    public PendingInteraction cancelBreakingForTaskBoundary(
            PlayerContext context, PendingInteraction pending, String boundaryReason) {
        clearBreakingCrack();
        if (pending != null && !pending.terminal()) {
            pending.finish(PendingInteraction.Status.CANCELLED, normalizeReason(boundaryReason, "任务结束停止挖掘"));
        }
        if (pending == active) active = null;
        return pending;
    }

    private BreakingProgress ensureBreakingSession(ServerPlayer player, ServerLevel level, BlockPos pos, BlockState live) {
        if (breaking == null || !pos.equals(breaking.pos) || breaking.level != level) {
            clearBreakingCrack();
            breaking = new BreakingProgress(player.getId(), level, pos, live);
        } else if (!breaking.state.equals(live)) {
            // 中途方块种类变化时按新方块重新累计破坏进度，避免沿用旧方块的进度条。
            breaking.state = live;
            breaking.progress = 0.0F;
        }
        return breaking;
    }

    private void finishBreakOnServer(PlayerContext context, ServerPlayer player, ServerLevel level,
                                     BlockPos pos, BlockState before, PendingInteraction pending) {
        clearBreakingCrack();
        // 通过原版 ServerPlayerGameMode.destroyBlock 真实触发掉落、工具耐久消耗与模组事件。
        boolean broken = player.gameMode.destroyBlock(pos);
        player.inventoryMenu.broadcastChanges();
        if (!broken && level.getBlockState(pos).equals(before)) {
            pending.finish(PendingInteraction.Status.CONFIRMED_NOT_APPLIED, "服务端拒绝破坏该方块，方块仍在原位");
            clearIfActive(pending);
        }
    }

    private void updateBreakCrack(BreakingProgress session) {
        int stage = destroyStage(session.progress);
        if (stage != session.lastStage) {
            session.lastStage = stage;
            session.level.destroyBlockProgress(session.playerId, session.pos, stage);
        }
    }

    private void clearBreakingCrack() {
        BreakingProgress current = breaking;
        breaking = null;
        if (current != null && current.lastStage >= 0) {
            current.level.destroyBlockProgress(current.playerId, current.pos, -1);
        }
    }

    @Override
    public PendingInteraction creativeSetSlot(PlayerContext context, int inventorySlot,
                                              ItemStack expected, int timeoutTicks) {
        // 冻结的物品快照在闸门之后创建，容器把它带进通道回调：写进背包的是它的另一份副本。
        ItemStack[] frozenHolder = new ItemStack[1];
        return InteractionSubmission.submitOnce(context, c -> {
            if (!acceptSubmission(c)) return null;
            ServerPlayer player = requireServerPlayer(c);
            if (!player.getAbilities().instabuild) {
                throw new IllegalStateException("不在创造模式，不能凭空往背包里放东西");
            }
            ItemStack frozen = expected.copy();
            frozenHolder[0] = frozen;
            return createPending(
                    PendingInteraction.Kind.CREATIVE_SET_SLOT, c,
                    InteractionConfirmation.inventorySlot(inventorySlot, frozen), timeoutTicks, null, null);
        }, pending -> {
            ServerPlayer player = requireServerPlayer(context);
            player.getInventory().setItem(inventorySlot, frozenHolder[0].copy());
            player.inventoryMenu.broadcastChanges();
        }, "创造模式设置物品格时服务端出错", this);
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
        // 出错时的说明以调用方给的这一下叫什么开头，没给就按模组协议的一下说。
        String label = operation == null || operation.isBlank() ? "执行自定义操作" : operation;
        return InteractionSubmission.submitOnce(context,
                c -> installOnce(PendingInteraction.Kind.MOD_PROTOCOL, c, confirmation, timeoutTicks),
                pending -> submission.run(),
                label + "时服务端出错，没能确认生效没有", this);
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
        clearBreakingCrack();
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
        InteractionConfirmation.Outcome outcome = confirmation == null
                ? InteractionConfirmation.Outcome.APPLIED
                : confirmation.observe(context);
        settleOutcome(context, pending, confirmation, outcome);
        return pending;
    }

    private void settleOutcome(PlayerContext context, PendingInteraction pending,
                               InteractionConfirmation confirmation,
                               InteractionConfirmation.Outcome outcome) {
        switch (outcome) {
            case APPLIED -> {
                // 服务端本身为权威结算端，确认条件成立即可当刻直接终结，避免同刻前序 poll 置位稳定刻号引发竞态。
                pending.finish(PendingInteraction.Status.CONFIRMED_APPLIED, "服务端已确认操作生效");
                clearIfActive(pending);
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
        if (auxiliary != null && !auxiliary.terminal()) {
            poll(context, auxiliary);
        }
    }

    @Override
    public void revokeForBoundary(String reason) {
        clearBreakingCrack();
        if (active != null && !active.terminal()) {
            active.finish(PendingInteraction.Status.UNCERTAIN, normalizeReason(reason, "会话边界已回收旧交互"));
        }
        if (auxiliary != null && !auxiliary.terminal()) {
            auxiliary.finish(PendingInteraction.Status.UNCERTAIN, normalizeReason(reason, "会话边界已回收旧交互"));
        }
        active = null;
        auxiliary = null;
        activeItemUseWasHeld = false;
        deferredMainHandCancel = false;
    }

    private boolean acceptSubmission(PlayerContext context) {
        if (context == null || !context.isCurrent()) {
            throw new IllegalStateException("不能用过期的角色上下文提交交互");
        }
        if (active != null && !active.terminal()) return false;
        if (menuActions.hasPendingTransaction()) return false;
        if (!context.tryClaimInteraction()) return false;
        // 机会占用后再核对是服务端角色的现场：过闸即通过，通道回调里只管取值；
        // 顺序与各提交方法先闸门后核对的写法一致——本刻不收时不做这项核对。
        requireServerPlayer(context);
        return true;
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

    /** 一次性提交的闸门与建记录：本刻不收时交回 null，由调用方下一刻原样重交。 */
    private PendingInteraction installOnce(PendingInteraction.Kind kind, PlayerContext context,
                                           InteractionConfirmation confirmation, int timeoutTicks) {
        return acceptSubmission(context)
                ? createPending(kind, context, confirmation, timeoutTicks, null, null) : null;
    }

    private void clearIfActive(PendingInteraction pending) {
        if (pending == active && pending.kind() == PendingInteraction.Kind.BREAK_BLOCK) {
            clearBreakingCrack();
        }
        if (pending == active && pending.kind() != PendingInteraction.Kind.USE_ITEM
                && pending.kind() != PendingInteraction.Kind.USE_BLOCK) {
            active = null;
        }
    }

    // 同步随身背包与刚打开的外部容器/工作站/交易菜单变化，避免上层读到未刷新的旧槽位。
    private static void broadcastMenus(ServerPlayer player) {
        player.inventoryMenu.broadcastChanges();
        if (player.containerMenu != player.inventoryMenu) {
            player.containerMenu.broadcastChanges();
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
