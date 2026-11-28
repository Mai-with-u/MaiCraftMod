// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.inventory.drops;

import java.util.Objects;
import java.util.function.Function;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;

import org.maiwithu.maicraft.behavior.interaction.FirstPersonScene;
import org.maiwithu.maicraft.game.interaction.InteractionConfirmation;
import org.maiwithu.maicraft.game.interaction.InteractionSubmission;
import org.maiwithu.maicraft.game.interaction.PendingInteraction;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.Interruptibility;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 原生丢出的动作：手里握着要丢的东西，用原生的 Q 投掷逐份丢出去，每一份都等游戏确认扣减。
 *
 * <p>一整格都该丢时整份一抛（Ctrl+Q）；只丢这一格里的一部分时打开背包分出这几件再整份丢，
 * 不一件一件按 Q——原先零头一件一件丢，丢四十件就是四十下。
 * 抛掷没有等到确认就收尾（超时或被顶掉）时如实报告"没能确认"，把计划丢的件数交给调用方
 * 记进没确认的交互里；丢弃不可逆，没等到确认不等于确定没丢，也不盲目再丢一次。
 * 主手上不是要丢的东西时按缺料失败：换到主手是调用方的前置阶段。
 */
public final class ThrowsItems implements Action {

    /** 等一次投掷被游戏确认的期限；投掷本身即时结算，超时多半是断线或高延迟。 */
    private static final int CONFIRM_TIMEOUT_TICKS = 20;

    private final String itemId;
    private final Function<PlayerContext, FirstPersonScene> scenes;

    private final int planned;
    private int remaining;
    /** 提交了却没等到确认的那一下计划丢几件：丢弃不可逆，调用方按没能确认记账。 */
    private int unconfirmed;
    /** 投掷那一下的提交与确认：收下、逐刻结算与收尾都由它推进。 */
    private final InteractionSubmission submission = new InteractionSubmission();
    /** 这次提交时计划丢出的件数：整份抛是一格的数量，零头抛是 1。 */
    private int plannedThisThrow;
    private Problem failure;
    /** 只丢一部分时的分堆丢：打开背包分出这几件一次丢掉。 */
    private MenuDropBatch batch;

    /**
     * @param itemId 要丢的物品注册 ID
     * @param count  要丢几件
     * @param scenes 第一人称现场的取法，用来核对手上握着的是不是这件东西
     */
    public ThrowsItems(String itemId, int count, Function<PlayerContext, FirstPersonScene> scenes) {
        this.itemId = Objects.requireNonNull(itemId, "itemId");
        if (count < 1) throw new IllegalArgumentException("要丢的数量至少为 1：" + count);
        this.planned = count;
        this.remaining = count;
        this.scenes = Objects.requireNonNull(scenes, "scenes");
    }

    /** 还剩几件没丢出去。 */
    public int remaining() {
        return remaining;
    }

    /** 确认丢出去了几件。 */
    public int thrown() {
        return planned - remaining;
    }

    /** 提交了却没等到确认的件数：可能丢了也可能没丢，不能当成没发生，也不能当成丢了。 */
    public int unconfirmed() {
        return unconfirmed;
    }

    /** 收尾时的问题；动作以失败结束时非空。 */
    public Problem failure() {
        return failure;
    }

    /** 此刻是不是有一次投掷提交了、还在等游戏确认：这时停下，那一下丢没丢出去说不清。 */
    public boolean awaitingConfirmation() {
        return submission.awaitingConfirmation();
    }

    @Override
    public ActionStatus tick(TickContext context) {
        PlayerContext player = context.player();
        if (!player.isCurrent() || player.interactionSender() == null) {
            return ActionStatus.running();
        }
        // 还有没取走结算的提交（含提交当刻同步达终态）时先结清，避免跳过扣数把已丢空的主手误判成缺料。
        if (submission.hasPending()) {
            return awaitConfirmation(player);
        }
        if (batch != null) {
            return awaitBatch(context);
        }
        if (remaining <= 0) {
            return ActionStatus.done();
        }
        return throwNext(player);
    }

    // 每次投掷前先核对主手：不是这件东西就按缺料失败，换到主手是调用方的前置阶段。
    private ActionStatus throwNext(PlayerContext player) {
        ItemStack held = scenes.apply(player).heldItem(InteractionHand.MAIN_HAND);
        if (held == null || held.isEmpty() || !itemIdOf(held).equals(itemId)) {
            return ActionStatus.failed(new Problem(Problem.Kind.NEED_ITEM,
                    "主手上没有" + itemId + "，丢东西要先把要丢的换到主手", null));
        }
        // 丢一下也是一次交互：本刻机会已经用掉（或角色不归自动化控制）就等下一刻。
        if (!player.canInteractThisTick()) {
            return ActionStatus.running();
        }
        if (held.getCount() > remaining && remaining > 1 && player.localPlayer() != null) {
            // 只丢这一格里的一部分：打开背包分出这几件，一次整份丢掉。
            plannedThisThrow = remaining;
            batch = new MenuDropBatch(player.localPlayer().getInventory().selected, remaining);
            return ActionStatus.progressed();
        }
        // 上一件事留下的界面（工作台、箱子、过滤器）还开着、光标上还挂着东西：先关上回到世界里再丢，像人先按 Esc。
        // 原先直接丢，程序报错，腾地方、拿东西接连失败。
        try {
            if (player.localPlayer() != null && player.menuActions() != null
                    && !player.menuActions().ensureWorldVisible(player)) return ActionStatus.running();
        } catch (RuntimeException stuck) {
            return ActionStatus.failed(Problem.of(Problem.Kind.REFUSED_BY_GAME, "开着的界面关不掉，丢不了：" + stuck.getMessage()));
        }
        plannedThisThrow = held.getCount() <= remaining ? held.getCount() : 1;
        ItemStack before = held.copy();
        InteractionConfirmation confirmation =
                InteractionConfirmation.heldItemChanged(InteractionHand.MAIN_HAND, before);
        PendingInteraction submitted = submission.submit(player, c ->
                c.interactionSender().dropSelected(c, before, plannedThisThrow > 1, confirmation,
                        CONFIRM_TIMEOUT_TICKS));
        // 提交入口这一刻不收：东西留在手上，下一刻原样再交。
        if (submitted == null) return ActionStatus.running();
        // 原生丢东西当刻就同步出结果时立刻取走结账，既扣减剩余数也腾空提交占位，不留到下一刻误判。
        if (submitted.terminal()) return awaitConfirmation(player);
        return ActionStatus.progressed();
    }

    private ActionStatus awaitConfirmation(PlayerContext player) {
        PendingInteraction settled = submission.poll(player);
        if (settled == null) return ActionStatus.running();
        return switch (settled.status()) {
            case CONFIRMED_APPLIED -> {
                remaining -= plannedThisThrow;
                yield remaining <= 0 ? ActionStatus.done() : ActionStatus.progressed();
            }
            case CONFIRMED_NOT_APPLIED -> ActionStatus.failed(new Problem(Problem.Kind.REFUSED_BY_GAME,
                    "游戏没有接受这次投掷：" + settled.detail(), null));
            default -> {
                unconfirmed = plannedThisThrow;
                yield ActionStatus.failed(stuck("投掷提交了但没等到确认，不能确定丢没丢出去，不盲目再丢"));
            }
        };
    }

    // 分堆丢推进：丢出去了按这几件记账；最后丢的那一下没等到确认，照实记成没能确认。
    private ActionStatus awaitBatch(TickContext context) {
        ActionStatus status = batch.tick(context);
        if (status instanceof ActionStatus.Running) return status;
        MenuDropBatch finished = batch;
        batch = null;
        if (finished.thrown()) {
            remaining -= plannedThisThrow;
            return remaining <= 0 ? ActionStatus.done() : ActionStatus.progressed();
        }
        if (finished.throwUncertain()) unconfirmed = plannedThisThrow;
        Problem problem = status instanceof ActionStatus.Failed failed ? failed.problem()
                : Problem.of(Problem.Kind.STUCK, "分堆丢东西没做完");
        failure = new Problem(problem.kind(), problem.message() + "；还剩 " + remaining + " 件没确认丢出", null);
        return ActionStatus.failed(failure);
    }

    private Problem stuck(String message) {
        failure = new Problem(Problem.Kind.STUCK, message + "；还剩 " + remaining + " 件没确认丢出", null);
        return failure;
    }

    // 手上东西的注册 ID；投掷会改数量，只比物品种类。
    private static String itemIdOf(ItemStack held) {
        return BuiltInRegistries.ITEM.getKey(held.getItem()).toString();
    }

    @Override
    public void pause() {
        // 投掷是即时交互；被生存需求打断时让等待中的确认自然超时，已出手的照实记账。
    }

    @Override
    public void close() {
        // 任务收尾时还有没等完的投掷：如实留在"没能确认"里，由调用方记账。
    }

    @Override
    public Interruptibility interruptibility() {
        if (batch != null) return batch.interruptibility();
        return submission.awaitingConfirmation()
                ? Interruptibility.UNSAFE_TO_STOP
                : Interruptibility.WORKING;
    }

    @Override
    public String describe() {
        if (submission.awaitingConfirmation()) {
            return "等游戏确认这次投掷（" + itemId + "，还剩 " + remaining + " 件）";
        }
        return "正在丢" + itemId + "（还剩 " + remaining + " 件）";
    }
}
