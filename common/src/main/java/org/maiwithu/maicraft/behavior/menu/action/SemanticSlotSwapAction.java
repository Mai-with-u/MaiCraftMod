// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.menu.action;

import java.util.Objects;
import java.util.Optional;
import java.util.function.BiPredicate;

import org.maiwithu.maicraft.behavior.menu.MenuContent;
import org.maiwithu.maicraft.behavior.menu.MenuOpening;
import org.maiwithu.maicraft.behavior.menu.SlotSnapshot;
import org.maiwithu.maicraft.behavior.menu.spi.MenuSemanticSlots;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 按语义槽位（UPGRADE[i]、STORAGE_CELL[0] 这类模组槽位语义）往指定槽放入或取出物品的通用动作：
 * 目标槽已对就不动，槽里有别的东西先快速移回背包，再从背包找一件匹配物移进去，
 * 逐刻等槽位变成目标样子后刷新缓存关窗；等不到、移不动、背包里没有匹配物都如实收场。
 * 语义槽位的列法由联动模组经 {@link MenuSemanticSlots} 实现（处理网络工具箱动态插槽这类偏移），
 * 这里只写公共流程。
 */
public final class SemanticSlotSwapAction extends MenuWork {

    private enum Step { ACT, WAIT_CONFIRM }

    private final MenuSemanticSlots semanticSlots;
    private final String semanticId;
    private final int semanticIndex;
    /** 期望放入的物品匹配器（第二个参数是玩家上下文，供按世界判断的匹配用）；为空表示取出该槽原有物品。 */
    private final BiPredicate<SlotSnapshot, PlayerContext> wantedMatcher;
    private final String wantedLabel;
    private final Runnable cacheRecorder;
    private final String label;

    private Step step = Step.ACT;
    private int targetSlotId = -1;
    private boolean clickedTakeOut;

    /**
     * @param semanticSlots 语义槽位查询
     * @param semanticId    语义槽名，例如 "UPGRADE"
     * @param semanticIndex 同类语义槽里的序号
     * @param wantedMatcher 期望放入的物品匹配器；为空表示把槽里的东西取出来放空
     * @param wantedLabel   目标物品在说明与失败原因里的叫法
     * @param cacheRecorder 每次核对目标槽后刷新本地缓存
     * @param label         这个槽在说明与失败原因里的叫法，例如"反应仓升级槽"
     */
    public SemanticSlotSwapAction(MenuOpening opening, MenuSemanticSlots semanticSlots, String semanticId,
            int semanticIndex, BiPredicate<SlotSnapshot, PlayerContext> wantedMatcher, String wantedLabel,
            Runnable cacheRecorder, String label) {
        super(opening, label + " 界面没打开");
        this.semanticSlots = Objects.requireNonNull(semanticSlots, "semanticSlots");
        this.semanticId = Objects.requireNonNull(semanticId, "semanticId");
        this.semanticIndex = semanticIndex;
        this.wantedMatcher = wantedMatcher;
        this.wantedLabel = Objects.requireNonNull(wantedLabel, "wantedLabel");
        this.cacheRecorder = Objects.requireNonNull(cacheRecorder, "cacheRecorder");
        this.label = Objects.requireNonNull(label, "label");
    }

    @Override protected ActionStatus work(TickContext tick) {
        return switch (step) {
            case ACT -> act(tick.player());
            case WAIT_CONFIRM -> waitConfirm(tick.player());
        };
    }

    // 先定位语义槽：若是取出或槽内已有其他物，先快速移回背包；再把背包匹配物快速移入机器。
    private ActionStatus act(PlayerContext player) {
        Optional<MenuContent.Reading> reading = menu().reading();
        if (reading.isEmpty()) {
            if (!syncWaitElapsed()) return ActionStatus.running();
            return closeWith(Problem.of(Problem.Kind.STUCK, label + " 界面内容同步超时"));
        }
        var slots = semanticSlots.slotsOf(semanticId);
        if (semanticIndex < 0 || semanticIndex >= slots.size()) {
            return closeWith(Problem.of(Problem.Kind.NOT_POSSIBLE_HERE,
                    label + " 没有第 " + semanticIndex + " 个 " + semanticId + " 槽位"));
        }
        targetSlotId = slots.get(semanticIndex);
        SlotSnapshot current = reading.get().containerSnapshot(targetSlotId);
        if (matchesGoal(current, player)) {
            cacheRecorder.run();
            return closeWith(null);
        }
        if (!current.isEmpty()) {
            if (!menu().quickMove(targetSlotId)) {
                if (!syncWaitElapsed()) return ActionStatus.running();
                return closeWith(Problem.of(Problem.Kind.STUCK, "无法从 " + label + " 移出原占位物品"));
            }
            clickedTakeOut = true;
            resetWait();
            step = Step.WAIT_CONFIRM;
            return ActionStatus.progressed();
        }
        // 目标槽已空且我们要放入指定物品：在玩家背包找一件匹配物移进去。
        int playerSlot = reading.get().matchingPlayerSlotId(snap -> wantedMatcher.test(snap, player));
        if (playerSlot < 0) {
            cacheRecorder.run();
            return closeWith(Problem.of(Problem.Kind.NEED_ITEM,
                    "背包里没有 " + wantedLabel + "，无法放入 " + label));
        }
        if (!menu().quickMove(playerSlot)) {
            if (!syncWaitElapsed()) return ActionStatus.running();
            return closeWith(Problem.of(Problem.Kind.STUCK, "无法将 " + wantedLabel + " 移入 " + label));
        }
        clickedTakeOut = false;
        resetWait();
        step = Step.WAIT_CONFIRM;
        return ActionStatus.progressed();
    }

    private ActionStatus waitConfirm(PlayerContext player) {
        Optional<MenuContent.Reading> reading = menu().reading();
        if (reading.isPresent()) {
            SlotSnapshot current = reading.get().containerSnapshot(targetSlotId);
            if (matchesGoal(current, player)) {
                cacheRecorder.run();
                return closeWith(null);
            }
            // 先清掉旧占位物后槽变空了，若还要放新物则回到放入步骤把新物移入。
            if (clickedTakeOut && current.isEmpty() && wantedMatcher != null) {
                step = Step.ACT;
                resetWait();
                return ActionStatus.progressed();
            }
        }
        if (!syncWaitElapsed()) return ActionStatus.running();
        cacheRecorder.run();
        return closeWith(Problem.of(Problem.Kind.REFUSED_BY_GAME,
                label + " 的 " + semanticId + " 槽未变成 " + wantedLabel + "（可能背包满或该槽不接受此物）"));
    }

    private boolean matchesGoal(SlotSnapshot snapshot, PlayerContext player) {
        if (wantedMatcher == null) return snapshot.isEmpty();
        return !snapshot.isEmpty() && wantedMatcher.test(snapshot, player);
    }

    @Override protected String doing() {
        return "调整 " + label + " 为 " + wantedLabel;
    }
}
