// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.kernel.interrupt;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.event.TaskEvent;
import org.maiwithu.maicraft.kernel.event.TaskEventSink;
import org.maiwithu.maicraft.kernel.result.Change;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.CloseReason;
import org.maiwithu.maicraft.kernel.task.Interruptibility;
import org.maiwithu.maicraft.kernel.task.KeepsTempTaskFacts;
import org.maiwithu.maicraft.kernel.task.Task;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.kernel.task.TickResult;
import org.maiwithu.maicraft.kernel.task.Urgency;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/** 控制循环测试（ControlLoopTest）的离线替身：任务、生存需求、本刻上下文与事件收件都从这里拿，替身行为只在这一处定义。 */
final class ControlLoopTestDoubles {

    /** 本刻上下文替身：离线测试不碰游戏。 */

    /** 许可里写了 survival_needs=off 的目标外壳替身：只关起居类需求，眼前危险的反应照插。 */
    static final class RoutineOffTask extends FakeTask implements RoutineNeedsOff {
        RoutineOffTask(Interruptibility interruptibility) {
            super("干活", interruptibility);
        }

        @Override public boolean routineNeedsOff() {
            return true;
        }
    }

    /** 自己声明一个生存需求都不要的主任务替身（寻死这类）。 */
    static final class SurvivalOffTask extends FakeTask implements SurvivalNeedsOff {
        SurvivalOffTask() {
            super("寻死", Interruptibility.WORKING);
        }

        @Override public boolean survivalNeedsOff() {
            return true;
        }
    }

    /** 会收临时任务事实的主任务替身。 */
    static final class RecordingMain extends FakeTask implements KeepsTempTaskFacts {
        final List<TaskResult> received = new ArrayList<>();

        RecordingMain() {
            super("出行", Interruptibility.WORKING);
        }

        @Override public void keepTempTaskFacts(TaskResult result) {
            received.add(result);
        }
    }

    /** 顺手插一支火把的临时任务替身：推进一刻、第二刻做成并交代一条方块变化。 */
    static final class TorchPlacingTask extends FakeTask {
        TorchPlacingTask() {
            super("顺手插火把", Interruptibility.WORKING);
        }

        @Override public TickResult tick(TickContext context) {
            ticks++;
            if (ticks < 2) return TickResult.RUNNING;
            return TickResult.finished(TaskResult.builder(TaskResult.Status.DONE, "顺手插了一支火把照亮脚下")
                    .change(new Change(Change.Kind.BLOCK_PLACED, "minecraft:torch", 1, "顺手插在 (1, 64, 1)"))
                    .build());
        }
    }

    /** 一推进就失败的临时任务：模拟刨不动、换不上气这类自救没成功的处境。 */
    static class FailingTask extends FakeTask {
        FailingTask(String name) {
            super(name, Interruptibility.UNSAFE_TO_STOP);
        }

        @Override public TickResult tick(TickContext context) {
            ticks++;
            return TickResult.finished(TaskResult.failed("没做成", Problem.of(Problem.Kind.NOT_POSSIBLE_HERE, "做不了")));
        }
    }

    /** 本刻上下文替身：离线测试不碰游戏。 */
    record TestContext(long gameTick) implements TickContext {
        @Override public PlayerContext player() {
            return null;
        }
    }

    /** 任务替身：按脚本报告可打断性，做到指定刻数后结束；记下被 start、推进、暂停、收尾的次数。 */

    /** 睡着等天亮的临时任务替身：占着身体不动，被新指令叫起时没做完就收场。 */
    static final class SleepingTempTask implements Task, WakesForNewOrders {
        boolean roused;

        @Override public TickResult tick(TickContext context) {
            return roused
                    ? TickResult.finished(TaskResult.builder(TaskResult.Status.PARTIAL, "被新指令叫醒，起身让出身体").build())
                    : TickResult.RUNNING;
        }

        @Override public void pause() {}

        @Override public TaskResult close(CloseReason reason) {
            return TaskResult.cancelled("睡着时被收尾：" + reason);
        }

        @Override public Interruptibility interruptibility(TickContext context) {
            return Interruptibility.WORKING;
        }

        @Override public boolean wakeForNewOrders() {
            roused = true;
            return true;
        }

        @Override public String describe() {
            return "夜间休息";
        }
    }

    /** 任务替身：按脚本报告可打断性，做到指定刻数后结束；记下被 start、推进、暂停、收尾的次数。 */
    static class FakeTask implements Task {
        private final String name;
        private final List<Interruptibility> script;
        private long finishAfterTicks = Long.MAX_VALUE;
        int started;
        int ticks;
        int pauses;
        boolean closed;
        CloseReason closeReason;

        FakeTask(String name, Interruptibility... interruptibility) {
            this.name = name;
            this.script = List.of(interruptibility);
        }

        FakeTask finishingAfter(long ticks) {
            this.finishAfterTicks = ticks;
            return this;
        }

        @Override public void start(TickContext context) {
            started++;
        }

        @Override public TickResult tick(TickContext context) {
            ticks++;
            return ticks >= finishAfterTicks
                    ? TickResult.finished(TaskResult.done(name + "做完了"))
                    : TickResult.RUNNING;
        }

        @Override public void pause() {
            pauses++;
        }

        @Override public TaskResult close(CloseReason reason) {
            closed = true;
            closeReason = reason;
            return TaskResult.done(name + "收尾");
        }

        @Override public Interruptibility interruptibility(TickContext context) {
            return script.get(Math.min(ticks, script.size() - 1));
        }

        @Override public String describe() {
            return name;
        }
    }

    /** 被撤离的临时任务替身：第二刻做完，收尾时人已经回不到原来的岗位。 */
    static final class MovedTask extends FakeTask implements DisplacedTask {
        private final boolean waitsForOrders;

        MovedTask(String name) {
            this(name, false);
        }

        /** @param waitsForOrders 要等 LLM 发话（被陌生玩家打了）：主任务在哪做都一样也停下 */
        MovedTask(String name, boolean waitsForOrders) {
            super(name, Interruptibility.WORKING);
            this.waitsForOrders = waitsForOrders;
            finishingAfter(2);
        }

        @Override public boolean cannotResumeInPlace() {
            return true;
        }

        @Override public boolean waitsForOrders() {
            return waitsForOrders;
        }

        @Override public String stoppedWhere() {
            return "离打点 20 格";
        }
    }

    /** 飞着的任务替身：停下不安全；被叫先落地后，落稳了就能打断；暂停时不再收尾。 */
    static final class LandingTask extends FakeTask {
        int stopAsks;
        boolean stopping;
        boolean landed;

        LandingTask(String name) {
            super(name, Interruptibility.UNSAFE_TO_STOP);
        }

        @Override public boolean stopSafely() {
            stopAsks++;
            stopping = true;
            return true;
        }

        @Override public boolean stoppedSafely() {
            return !stopping || landed;
        }

        @Override public void pause() {
            super.pause();
            stopping = false;
        }

        @Override public Interruptibility interruptibility(TickContext context) {
            return landed ? Interruptibility.WORKING : Interruptibility.UNSAFE_TO_STOP;
        }
    }

    /** 生存需求替身：按调用次序回答急迫程度，脚本用完后重复最后一个（null 表示不再需要处理）。 */
    static class FakeNeed implements SurvivalNeed {
        private final String name;
        private final Urgency[] script;
        private final Supplier<Task> factory;
        private int calls;
        int created;
        /** 是不是眼前危险的反应替身（自卫、换气这类）：survival_needs=off 也照插。 */
        private boolean danger;

        FakeNeed(String name, Urgency[] script, Supplier<Task> factory) {
            this.name = name;
            this.script = script;
            this.factory = factory;
        }

        /** 每刻都以同样的急迫程度需要处理。 */
        static FakeNeed always(String name, Urgency urgency) {
            return of(name, urgency);
        }

        static FakeNeed always(String name, Urgency urgency, Supplier<Task> factory) {
            return of(name, factory, urgency);
        }

        /** 从不需要处理。 */
        static FakeNeed never(String name) {
            return of(name, new Urgency[0]);
        }

        /** 眼前危险的反应替身（自卫、换气这类）：主目标声明 survival_needs=off 也照插。 */
        static FakeNeed danger(String name, Urgency urgency) {
            FakeNeed need = always(name, urgency);
            need.danger = true;
            return need;
        }

        /** 按次序回答急迫程度，脚本用完后重复最后一个；写 null 表示那一次不再需要处理。 */
        static FakeNeed of(String name, Urgency... script) {
            return new FakeNeed(name, script, () -> new FakeTask(name + "临时", Interruptibility.WORKING));
        }

        static FakeNeed of(String name, Supplier<Task> factory, Urgency... script) {
            return new FakeNeed(name, script, factory);
        }

        @Override public String name() {
            return name;
        }

        @Override public Urgency urgency(TickContext context) {
            if (script.length == 0) return null;
            Urgency urgency = script[Math.min(calls, script.length - 1)];
            calls++;
            return urgency;
        }

        @Override public boolean reactsToImmediateDanger() {
            return danger;
        }

        @Override public Task createTask(TickContext context) {
            created++;
            return factory.get();
        }
    }

    /** 记下发过的事件：核对临时任务占身的成对事件用。 */
    static final class RecordingEvents implements TaskEventSink {
        final List<String> published = new ArrayList<>();

        @Override public void publish(TaskEvent.Kind kind, String message) {
            published.add(kind + ":" + message);
        }
    }
}
