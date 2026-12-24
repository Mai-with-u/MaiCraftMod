// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.interaction;

import java.util.function.Consumer;

import org.maiwithu.maicraft.game.player.PlayerContext;

/**
 * 一次交互提交从交出到有确认结论的逐刻推进，把提交入口的三条约定收在同一个地方：
 * 交出的这一刻没被收下（交互机会被占用或上一动作还没结清）不算失败，下一刻原样重交；
 * 收下之后逐刻结算，直到确认条件给出结论或到期限；任务在结论之前结束时，
 * 按动作种类交边界路由收场（挖掘发停手、物品使用按玩家变更结算、其余按不确定交还）。
 * 调用方只说两件事：提交什么（{@link Attempt} 里调交互提交入口的哪个方法）与怎样算生效
 * （确认条件和期限随提交方法一起给）；每刻调 {@link #submit} 或 {@link #poll} 推进一刻。
 *
 * <p>同一组约定在提交入口实现侧的单刻形状（闸门、通道出错收场、提交当刻先结算一次）
 * 也收在这里（{@link #submitOnce}）：交互提交入口的每个提交方法不再各写一遍。
 */
public final class InteractionSubmission {

    /** 调用方给的提交动作：调 {@link InteractionSender} 的某个提交方法，带上确认条件与期限。 */
    @FunctionalInterface
    public interface Attempt {
        PendingInteraction submit(PlayerContext context);
    }

    private PendingInteraction pending;

    /**
     * 试着交出一次交互：还没有在途提交时才调用提交动作，收下时返回新的等待记录，
     * 调用方据此记账（冻结现场、写状态说明）。本刻没被收下返回 null，不算失败，
     * 下一刻原样重交；已有在途提交或已有没取走的结论时也返回 null，不重复提交。
     */
    public PendingInteraction submit(PlayerContext context, Attempt attempt) {
        if (pending != null) return null;
        pending = attempt.submit(context);
        return pending;
    }

    /**
     * 逐刻结算在途提交：确认条件给出了结论（包含提交当刻同步到达终态的记录）就取走并复位到未提交状态，
     * 返回该结论；还在等、本刻没轮到或没有在途提交时返回 null。取走之前每刻原样返回 null，结论不丢。
     */
    public PendingInteraction poll(PlayerContext context) {
        if (pending == null) return null;
        if (!pending.terminal()) {
            pending = context.interactionSender().poll(context, pending);
            if (!pending.terminal()) return null;
        }
        PendingInteraction settled = pending;
        pending = null;
        return settled;
    }

    /** 还有没被调用方取走结算的提交记录（包含当刻同步已达终态的记录）时为真：驱动结算分支看它，不漏结同步终态。 */
    public boolean hasPending() {
        return pending != null;
    }

    /** 已交出去还没等到确认结论时为真：这时停下任务，结论会留在不确定里，由边界收尾处理。 */
    public boolean awaitingConfirmation() {
        return pending != null && !pending.terminal();
    }

    /** 任务边界收尾：还没等到确认的在途提交按动作种类交边界路由结算，之后回到未提交状态。 */
    public void settleForTaskBoundary(PlayerContext context, String boundaryReason) {
        if (pending != null && !pending.terminal()) {
            context.interactionSender().settleForTaskBoundary(context, pending, boundaryReason);
        }
        pending = null;
    }

    /**
     * 一次性提交在提交入口实现侧共用的单刻排布，提交方法的第 1、3、4 步：
     * 闸门与建记录（{@code attempt}）交回 null 表示本刻不收，原样交回 null 不算失败、下一刻原样重交；
     * 通道动作（{@code nativeCall}，带着刚建好的等待记录）抛错按没能确认收场——这一下可能已经
     * 发出去了，生效没有不知道，不自动再做一次；收下当刻先结算一次（经传入的提交入口分派到它
     * 自己的 {@link InteractionSender#poll}），同步到达终态的记录立即可读。
     * 提交方法自己的前置校验（抛异常的那些）留在方法体或回调内，顺序不动。
     */
    public static PendingInteraction submitOnce(
            PlayerContext context,
            Attempt attempt,
            Consumer<PendingInteraction> nativeCall,
            String failureDetail,
            InteractionSender sender) {
        return submitOnce(context, attempt, nativeCall, null, failureDetail, sender);
    }

    /**
     * 同上，另接一个出错时的日志动作（{@code failureLog}）：通道出错的异常先交给它（通常记一条
     * 带异常堆栈的告警，堆栈不进等待记录），再做没能确认收场。出错路径要不要打日志、打什么格式，
     * 是各提交入口自己的惯例，不走共通排布，没有就传 null。
     */
    public static PendingInteraction submitOnce(
            PlayerContext context,
            Attempt attempt,
            Consumer<PendingInteraction> nativeCall,
            Consumer<RuntimeException> failureLog,
            String failureDetail,
            InteractionSender sender) {
        PendingInteraction pending = attempt.submit(context);
        if (pending == null) return null;
        try {
            nativeCall.accept(pending);
        } catch (RuntimeException failure) {
            if (failureLog != null) failureLog.accept(failure);
            pending.finish(PendingInteraction.Status.UNCERTAIN, failureDetail);
        }
        return sender.poll(context, pending);
    }
}
