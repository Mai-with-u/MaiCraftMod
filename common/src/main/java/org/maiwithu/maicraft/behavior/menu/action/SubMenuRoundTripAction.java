// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.menu.action;

import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;

import org.maiwithu.maicraft.behavior.menu.MenuOpening;
import org.maiwithu.maicraft.behavior.menu.OpenedMenu;
import org.maiwithu.maicraft.behavior.menu.spi.SubMenu;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 进入机器界面的子界面改一个值再返回的通用动作（优先级子界面、输出方向子界面这类）：
 * 打开子界面 → 等子界面读数就绪 → 已是目标值就直接返回 → 发一次修改并等读数变到目标 →
 * 返回主界面并关窗。打不开、子界面半路关了、发不出去、等不到变化都如实收场。
 * 各步的发包与读法由联动模组经 {@link SubMenu} 实现，这里只写往返的公共流程。
 * 主界面与子界面之间的换页由本动作声明跟随，避免切页时误判界面丢失。
 */
public final class SubMenuRoundTripAction<T> extends MenuWork {

    private enum Step { OPEN_SUB, WAIT_SUB, SET_VALUE, WAIT_CONFIRM, WAIT_BACK }

    private final SubMenu<T> subMenu;
    private final T wanted;
    private final Consumer<T> valueRecorder;
    private final String label;

    private Step step = Step.OPEN_SUB;

    /**
     * @param subMenu       子界面往返控制（含读法与发包）
     * @param wanted        目标值
     * @param valueRecorder 每次读到子界面当前值时记下来（刷新缓存用）
     * @param label         这次调整在说明与失败原因里的叫法，例如"设置样板供应器优先级为 12"
     */
    public SubMenuRoundTripAction(MenuOpening opening, SubMenu<T> subMenu, T wanted,
            Consumer<T> valueRecorder, String label) {
        super(opening, label + " 界面没打开");
        this.subMenu = Objects.requireNonNull(subMenu, "subMenu");
        this.wanted = Objects.requireNonNull(wanted, "wanted");
        this.valueRecorder = Objects.requireNonNull(valueRecorder, "valueRecorder");
        this.label = Objects.requireNonNull(label, "label");
    }

    // 声明跟随主界面与子界面之间的换页，避免关闭时误判界面丢失。
    @Override protected void menuOpened(OpenedMenu menu) {
        menu.followPageSwaps((from, to) -> true);
    }

    @Override protected ActionStatus work(TickContext tick) {
        return switch (step) {
            case OPEN_SUB -> openSub();
            case WAIT_SUB -> waitSub();
            case SET_VALUE -> setValue();
            case WAIT_CONFIRM -> waitConfirm();
            case WAIT_BACK -> waitBack();
        };
    }

    private ActionStatus openSub() {
        if (!subMenu.open()) {
            return closeWith(Problem.of(Problem.Kind.REFUSED_BY_GAME, label + "，无法打开子界面"));
        }
        resetWait();
        step = Step.WAIT_SUB;
        return ActionStatus.progressed();
    }

    private ActionStatus waitSub() {
        Optional<T> current = subMenu.showing();
        if (current.isPresent()) {
            valueRecorder.accept(current.get());
            step = Step.SET_VALUE;
            return ActionStatus.progressed();
        }
        if (!syncWaitElapsed()) return ActionStatus.running();
        return closeWith(Problem.of(Problem.Kind.STUCK, label + "，切到子界面后没等到子界面读数"));
    }

    private ActionStatus setValue() {
        Optional<T> current = subMenu.showing();
        if (current.isEmpty()) {
            return closeWith(Problem.of(Problem.Kind.TARGET_GONE, label + "，子界面已关闭"));
        }
        valueRecorder.accept(current.get());
        if (subMenu.reached(current.get(), wanted)) {
            subMenu.returnToParent();
            resetWait();
            step = Step.WAIT_BACK;
            return ActionStatus.progressed();
        }
        if (!subMenu.sendChange(wanted)) {
            return closeWith(Problem.of(Problem.Kind.REFUSED_BY_GAME, label + "，在子界面发送修改失败"));
        }
        resetWait();
        step = Step.WAIT_CONFIRM;
        return ActionStatus.progressed();
    }

    private ActionStatus waitConfirm() {
        Optional<T> current = subMenu.showing();
        if (current.isPresent()) {
            valueRecorder.accept(current.get());
            if (subMenu.reached(current.get(), wanted)) {
                subMenu.returnToParent();
                resetWait();
                step = Step.WAIT_BACK;
                return ActionStatus.progressed();
            }
        }
        if (!syncWaitElapsed()) return ActionStatus.running();
        return closeWith(Problem.of(Problem.Kind.STUCK, label + "，在子界面修改后没等到读数变化"));
    }

    private ActionStatus waitBack() {
        // 返回以子界面读数消失为准；等满同步上限就按已返回收场，不把收尾耗死在关窗上。
        if (subMenu.showing().isEmpty() || syncWaitElapsed()) {
            return closeWith(null);
        }
        return ActionStatus.running();
    }

    @Override protected String doing() {
        return label;
    }
}
