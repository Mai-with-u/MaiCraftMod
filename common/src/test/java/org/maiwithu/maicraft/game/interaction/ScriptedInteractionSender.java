// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.interaction;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.BlockHitResult;

import org.maiwithu.maicraft.game.player.PlayerContext;

/**
 * 测试用的交互提交替身：按脚本返回确认结果，记录每次提交的现场，不接触真实客户端。
 * 测试先提交动作，再设置下一次查询返回的终态，就能驱动"提交 → 逐刻确认"的编排走完。
 */
public final class ScriptedInteractionSender implements InteractionSender {

    /** 一次提交的现场：提交了什么、带的确认条件与期限。 */
    public record Submission(PendingInteraction.Kind kind, BlockHitResult hit,
                             InteractionConfirmation confirmation, int timeoutTicks) {}

    public final List<Submission> submissions = new ArrayList<>();
    /** 最近一次提交（含松手）的确认记录；测试据此设置脚本结果。 */
    public PendingInteraction last;
    /** 下一次 poll 返回的终态与原因；置 null 表示继续等。 */
    public PendingInteraction.Status nextStatus;
    public String nextDetail = "";
    /** 持续使用是否仍归提交方管；测试用它模拟归属变化。 */
    public boolean ownsUse = true;
    public boolean retireCalled;
    public int settleItemUseCalled;
    public int releaseCalls;
    /** 提交当刻立刻落定的同步终态（模拟 dropSelected / selectHotbar 当刻确认）；置 null 表示跨刻等待。 */
    public PendingInteraction.Status immediateStatus;
    public String immediateDetail = "";
    /** 提交 dropSelected 时执行的副作用（例如同步清空主手物品）。 */
    public Runnable onDrop = () -> {};
    /** 本刻不收：置真时一次性提交交回 null，模拟交互机会被占用或上一动作还在等确认。 */
    public boolean busyThisTick;
    /** 控制协议提交时是否真的执行提交动作（按使用键这类会碰客户端单例的替身世界置假，只记提交现场）。 */
    public boolean runControlSubmissions = true;

    @Override public PendingInteraction useBlock(PlayerContext context, InteractionHand hand, BlockHitResult hit,
                                                 InteractionConfirmation confirmation, int timeoutTicks) {
        // 本刻不收：交回显式结论 null，不记提交现场，调用方下一刻原样重试。
        if (busyThisTick) return null;
        PendingInteraction pending = new PendingInteraction(
                PendingInteraction.Kind.USE_BLOCK, context, timeoutTicks, 1,
                confirmation, hit.getBlockPos(), hit.getDirection());
        submissions.add(new Submission(pending.kind(), hit, confirmation, timeoutTicks));
        last = pending;
        return pending;
    }

    @Override public PendingInteraction useItem(PlayerContext context, InteractionHand hand,
                                                InteractionConfirmation confirmation, int timeoutTicks) {
        // 本刻不收：交回显式结论 null，不记提交现场，调用方下一刻原样重试。
        if (busyThisTick) return null;
        PendingInteraction pending = new PendingInteraction(
                PendingInteraction.Kind.USE_ITEM, context, timeoutTicks, 1, confirmation, null, null);
        submissions.add(new Submission(pending.kind(), null, confirmation, timeoutTicks));
        last = pending;
        return pending;
    }

    @Override public PendingInteraction releaseUsingItem(PlayerContext context, PendingInteraction pending) {
        releaseCalls++;
        PendingInteraction release = new PendingInteraction(
                PendingInteraction.Kind.RELEASE_ITEM, context, 10, 1,
                InteractionConfirmation.itemUseStopped(), null, null);
        last = release;
        return release;
    }

    @Override public PendingInteraction poll(PlayerContext context, PendingInteraction pending) {
        if (pending.terminal()) return pending;
        if (nextStatus != null && pending == last) {
            pending.finish(nextStatus, nextDetail);
            nextStatus = null;
        }
        return pending;
    }

    @Override public boolean ownsItemUse(PendingInteraction pending) {
        return ownsUse;
    }

    @Override public void deferBreakCancellationForTaskBoundary(PendingInteraction pending, String boundaryReason) {}

    @Override public void abandonOneShotForTaskBoundary(PendingInteraction pending, String boundaryReason) {
        if (!pending.terminal()) {
            pending.finish(PendingInteraction.Status.UNCERTAIN, boundaryReason);
        }
    }

    @Override public PendingInteraction retireOneShotForTaskBoundary(
            PlayerContext context, PendingInteraction pending, String boundaryReason) {
        retireCalled = true;
        if (!pending.terminal()) {
            pending.finish(PendingInteraction.Status.UNCERTAIN, boundaryReason);
        }
        return pending;
    }

    @Override public PendingInteraction startBreaking(PlayerContext context, BlockHitResult hit, int timeoutTicks) {
        throw new UnsupportedOperationException("替身没有实现这个入口");
    }

    @Override public PendingInteraction cancelBreaking(PlayerContext context, PendingInteraction pending) {
        throw new UnsupportedOperationException("替身没有实现这个入口");
    }

    @Override public PendingInteraction cancelBreakingForTaskBoundary(
            PlayerContext context, PendingInteraction pending, String boundaryReason) {
        throw new UnsupportedOperationException("替身没有实现这个入口");
    }

    @Override public PendingInteraction settleItemUseForTaskBoundary(
            PlayerContext context, PendingInteraction pending, String boundaryReason) {
        // 与一次性收场同一套脚本语义：按效果不确定交还，测试据此核对任务边界后等待被放掉。
        settleItemUseCalled++;
        if (!pending.terminal()) {
            pending.finish(PendingInteraction.Status.UNCERTAIN, boundaryReason);
        }
        return pending;
    }

    @Override public PendingInteraction continueBreaking(PlayerContext context, PendingInteraction pending) {
        throw new UnsupportedOperationException("替身没有实现这个入口");
    }

    @Override public PendingInteraction cancelMainHandUse(PlayerContext context, PendingInteraction pending) {
        throw new UnsupportedOperationException("替身没有实现这个入口");
    }

    @Override public PendingInteraction dropSelected(
            PlayerContext context, ItemStack expectedSelected, boolean fullStack,
            InteractionConfirmation confirmation, int timeoutTicks) {
        // 本刻不收：交回 null，由调用方下一刻再丢。
        if (busyThisTick) return null;
        PendingInteraction pending = new PendingInteraction(
                PendingInteraction.Kind.DROP_SELECTED, context, timeoutTicks, 1, confirmation, null, null);
        submissions.add(new Submission(pending.kind(), null, confirmation, timeoutTicks));
        last = pending;
        onDrop.run();
        if (immediateStatus != null) {
            pending.finish(immediateStatus, immediateDetail);
        }
        return pending;
    }

    @Override public PendingInteraction selectHotbar(PlayerContext context, int slot, int timeoutTicks) {
        throw new UnsupportedOperationException("替身没有实现这个入口");
    }

    @Override public PendingInteraction creativeSetSlot(
            PlayerContext context, int inventorySlot, ItemStack expected, int timeoutTicks) {
        throw new UnsupportedOperationException("替身没有实现这个入口");
    }

    @Override public PendingInteraction submitProtocol(
            PlayerContext context, String operation, Runnable submission,
            InteractionConfirmation confirmation, int timeoutTicks) {
        throw new UnsupportedOperationException("替身没有实现这个入口");
    }

    /** 经控制协议提交过的操作说明，按先后。 */
    public final List<String> controlOperations = new ArrayList<>();

    @Override public PendingInteraction submitControlProtocol(
            PlayerContext context, String operation, Runnable submission,
            InteractionConfirmation confirmation, int timeoutTicks) {
        // 本刻不收：交回 null，不发包，调用方下一刻原样重试。
        if (busyThisTick) return null;
        if (runControlSubmissions) submission.run();
        PendingInteraction pending = new PendingInteraction(
                PendingInteraction.Kind.MOD_PROTOCOL, context, timeoutTicks, 1, confirmation, null, null);
        submissions.add(new Submission(pending.kind(), null, confirmation, timeoutTicks));
        controlOperations.add(operation);
        last = pending;
        return pending;
    }

    @Override public PendingInteraction attack(
            PlayerContext context, Entity target, InteractionConfirmation confirmation, int timeoutTicks) {
        throw new UnsupportedOperationException("替身没有实现这个入口");
    }

    @Override public PendingInteraction interact(
            PlayerContext context, Entity target, InteractionHand hand,
            InteractionConfirmation confirmation, int timeoutTicks) {
        // 本刻不收：交回显式结论 null，不记提交现场，调用方下一刻原样重试。
        if (busyThisTick) return null;
        // 右键实体（骑乘、剪毛、交易）与右键方块同一套编排：记下现场、按脚本给结论。
        PendingInteraction pending = new PendingInteraction(
                PendingInteraction.Kind.INTERACT_ENTITY, context, timeoutTicks, 1, confirmation, null, null);
        submissions.add(new Submission(pending.kind(), null, confirmation, timeoutTicks));
        last = pending;
        return pending;
    }
}
