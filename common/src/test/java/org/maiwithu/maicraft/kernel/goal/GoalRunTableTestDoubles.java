// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.kernel.goal;

import org.maiwithu.maicraft.kernel.interrupt.SurvivalNeed;
import org.maiwithu.maicraft.kernel.param.ParamValues;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.CloseReason;
import org.maiwithu.maicraft.kernel.task.Interruptibility;
import org.maiwithu.maicraft.kernel.task.Task;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.kernel.task.TickResult;
import org.maiwithu.maicraft.kernel.task.Urgency;

import java.util.List;

/** 目标运行表测试（GoalRunTableTest）的离线替身：控制权交接、死亡恢复动作与占身体的临时任务都从这里拿。 */
final class GoalRunTableTestDoubles {

    static final String ABILITY = "maicraft:test";
    static final Goal GOAL = Goal.of(ABILITY, null, ParamValues.EMPTY);

    /** 死亡恢复的原生动作替身：记下请求了几次，发不发得出去可以拨。 */
    static final class RecordingDeathActions implements DeathRecoveryActions {
        int respawnRequests;
        int spectateRequests;
        boolean sends = true;

        @Override public boolean requestRespawn() {
            respawnRequests++;
            return sends;
        }

        @Override public boolean requestSpectate() {
            spectateRequests++;
            return sends;
        }
    }

    /** 控制权交接的替身：记下请求了几次，控制权此刻在谁手上可以拨。 */
    static final class RecordingHandover implements PlayerControlHandover {
        int requests;
        boolean automationOwns = true;
        boolean humanTookOver;

        @Override public boolean automationOwnsControls() {
            return automationOwns;
        }

        @Override public void requestControl() {
            requests++;
        }

        @Override public boolean humanTookOver() {
            return humanTookOver;
        }
    }

    /** 占着身体不走的临时任务替身：一直推进、不给结果，一熬就是很久；叫它收场才结束。 */
    static final class HoldingTask implements Task {
        private final String name;
        private boolean finishing;

        HoldingTask(String name) {
            this.name = name;
        }

        void finishNow() {
            finishing = true;
        }

        @Override public void start(TickContext context) {}

        @Override public TickResult tick(TickContext context) {
            return finishing ? TickResult.finished(TaskResult.done(name + "结束")) : TickResult.RUNNING;
        }

        @Override public void pause() {}

        @Override public TaskResult close(CloseReason reason) {
            return TaskResult.done(name + "收尾");
        }

        @Override public Interruptibility interruptibility(TickContext context) {
            return Interruptibility.WORKING;
        }

        @Override public String describe() {
            return name;
        }
    }

    /** 总是插进来的生存需求替身：创建的任务永远是同一份占着身体的。 */
    static final class OccupyingNeed implements SurvivalNeed {
        private final HoldingTask task;

        OccupyingNeed(HoldingTask task) {
            this.task = task;
        }

        @Override public String name() {
            return "夜晚";
        }

        @Override public Urgency urgency(TickContext context) {
            return Urgency.SOON;
        }

        @Override public Task createTask(TickContext context) {
            return task;
        }
    }
}
