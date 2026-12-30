// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat;

import java.util.List;
import java.util.Objects;

import org.maiwithu.maicraft.behavior.inventory.containers.FeedReport;
import org.maiwithu.maicraft.behavior.menu.take.OutputLook;
import org.maiwithu.maicraft.ability.machine.spi.FullRun;
import org.maiwithu.maicraft.ability.machine.spi.InstallReport;
import org.maiwithu.maicraft.kernel.result.Change;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.Interruptibility;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 联动模组交出的动作，登记表给它包的一层：动作推进到一半时模组停用、或碰到模组接口对不上，
 * 按"不支持"如实收场并写明原因，不让它变成任务的内部错误。模组装错版本不是程序错误。
 */
class CompatAction implements Action {

    private final CompatModule module;
    private final Action action;

    CompatAction(CompatModule module, Action action) {
        this.module = Objects.requireNonNull(module, "module");
        this.action = Objects.requireNonNull(action, "action");
    }

    /**
     * 包一层；投料动作带着投料实情（扔进去几件、没进去的在哪）的、装安装段的动作带着附带变化的，
     * 包出来的这一层照样交得出来。
     */
    static CompatAction of(CompatModule module, Action action) {
        if (action instanceof OutputLook look) return new Collecting(module, look);
        if (action instanceof FeedReport report) return new Reporting(module, action, report);
        if (action instanceof InstallReport report) return new Installing(module, action, report);
        return new CompatAction(module, action);
    }

    /** 转交动作在机器前确认的件数，避免把走近时捡到的物品算进收货。 */
    private static final class Collecting extends CompatAction implements OutputLook {
        private final OutputLook look;

        Collecting(CompatModule module, OutputLook look) {
            super(module, look);
            this.look = look;
        }

        @Override public int seen() { return look.seen(); }
        @Override public int taken() { return look.taken(); }
        @Override public List<String> notes() { return look.notes(); }
    }

    /** 带附带变化的安装段动作：变化照转；读的是动作自己记下的，不碰模组。 */
    private static final class Installing extends CompatAction implements InstallReport {

        private final InstallReport report;

        Installing(CompatModule module, Action action, InstallReport report) {
            super(module, action);
            this.report = report;
        }

        @Override public List<Change> changes() {
            return report.changes();
        }
    }

    /** 机器从头做到尾的一次运行包一层：做出几件、做全没有、说明照转。 */
    static FullRun fullRun(CompatModule module, FullRun run) {
        return new WholeRun(module, run);
    }

    /** 机器自己做到底的一次运行：读结论只读动作自己记下的件数与说明，不碰模组。 */
    private static final class WholeRun extends CompatAction implements FullRun {

        private final FullRun run;

        WholeRun(CompatModule module, FullRun run) {
            super(module, run);
            this.run = run;
        }

        @Override public int produced() {
            return run.produced();
        }

        @Override public boolean complete() {
            return run.complete();
        }

        @Override public List<String> notes() {
            return run.notes();
        }
    }

    /** 带投料实情的动作：实情照转；读实情只读动作自己记下的件数与说明，不碰模组。 */
    private static final class Reporting extends CompatAction implements FeedReport {

        private final FeedReport report;

        Reporting(CompatModule module, Action action, FeedReport report) {
            super(module, action);
            this.report = report;
        }

        @Override public List<Change> recovered() {
            return report.recovered();
        }

        @Override public int delivered() {
            return report.delivered();
        }

        @Override public List<String> notes() {
            return report.notes();
        }
    }

    public ActionStatus tick(TickContext context) {
        return DegradedAnswer.ask(module, () -> action.tick(context),
                why -> ActionStatus.failed(Problem.of(Problem.Kind.UNSUPPORTED, why, null)));
    }

    // 暂停与收尾也可能碰到模组：对不上时不再往外抛，收尾照常结束。
    @Override public void pause() {
        try {
            action.pause();
        } catch (ModApiMismatch ignored) {
            // 已经停用，联动入口的日志里写过原因。
        }
    }

    @Override public void close() {
        try {
            action.close();
        } catch (ModApiMismatch ignored) {
            // 已经停用，联动入口的日志里写过原因。
        }
    }

    // 先到安全的地方再停照转给模组的动作；对不上时按现在就能停，下一刻推进时按不支持收场。
    @Override public boolean stopSafely() {
        try {
            return action.stopSafely();
        } catch (ModApiMismatch ignored) {
            return false;
        }
    }

    @Override public boolean stoppedSafely() {
        try {
            return action.stoppedSafely();
        } catch (ModApiMismatch ignored) {
            return true;
        }
    }

    @Override public Interruptibility interruptibility() {
        return action.interruptibility();
    }

    @Override public String describe() {
        return action.describe();
    }
}
