// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.menu.action;

import java.util.Objects;
import java.util.function.BooleanSupplier;

import org.maiwithu.maicraft.behavior.menu.MenuOpening;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 界面里发一次模组自己的协议包并等确认的通用动作（例如 ExtendedAE 的通用动作包）：
 * 等界面状态同步就绪 → 已达成就直接完成 → 发一次包 → 等确认条件回真 → 超时报卡住。
 * 就绪、已达、发包与确认四个判据由调用方按自家协议给闭包，同步等待与收场由骨架负责。
 */
public final class MenuModAction extends MenuWork {

    private enum Step { SEND, WAIT_CONFIRM }

    private final BooleanSupplier readyCheck;
    private final BooleanSupplier alreadyDoneCheck;
    private final BooleanSupplier sender;
    private final BooleanSupplier confirmCheck;
    private final Runnable cacheRecorder;
    private final String label;

    private Step step = Step.SEND;

    /**
     * @param readyCheck      界面状态同步就绪的判据（就绪前不发包）
     * @param alreadyDoneCheck 目标已达成、不用发包的判据
     * @param sender          发一次模组协议包，发不出去给假
     * @param confirmCheck    发包生效的判据（界面读数变成目标样子）
     * @param cacheRecorder   就绪核对与确认核对后刷新本地缓存
     * @param label           这次操作在说明与失败原因里的叫法
     */
    public MenuModAction(MenuOpening opening, BooleanSupplier readyCheck, BooleanSupplier alreadyDoneCheck,
            BooleanSupplier sender, BooleanSupplier confirmCheck, Runnable cacheRecorder, String label) {
        super(opening, label + " 界面没打开");
        this.readyCheck = Objects.requireNonNull(readyCheck, "readyCheck");
        this.alreadyDoneCheck = Objects.requireNonNull(alreadyDoneCheck, "alreadyDoneCheck");
        this.sender = Objects.requireNonNull(sender, "sender");
        this.confirmCheck = Objects.requireNonNull(confirmCheck, "confirmCheck");
        this.cacheRecorder = Objects.requireNonNull(cacheRecorder, "cacheRecorder");
        this.label = Objects.requireNonNull(label, "label");
    }

    @Override protected ActionStatus work(TickContext tick) {
        return switch (step) {
            case SEND -> send();
            case WAIT_CONFIRM -> waitConfirm();
        };
    }

    private ActionStatus send() {
        if (!readyCheck.getAsBoolean()) {
            if (!syncWaitElapsed()) return ActionStatus.running();
            return closeWith(Problem.of(Problem.Kind.STUCK, label + " 界面已开但同步状态未就绪"));
        }
        cacheRecorder.run();
        if (alreadyDoneCheck.getAsBoolean()) return closeWith(null);
        if (!sender.getAsBoolean()) {
            return closeWith(Problem.of(Problem.Kind.REFUSED_BY_GAME, label + " 发包失败"));
        }
        resetWait();
        step = Step.WAIT_CONFIRM;
        return ActionStatus.progressed();
    }

    private ActionStatus waitConfirm() {
        if (confirmCheck.getAsBoolean()) {
            cacheRecorder.run();
            return closeWith(null);
        }
        if (!syncWaitElapsed()) return ActionStatus.running();
        cacheRecorder.run();
        return closeWith(Problem.of(Problem.Kind.STUCK, label + " 发包后未等到界面状态更新"));
    }

    @Override protected String doing() { return label; }
}
