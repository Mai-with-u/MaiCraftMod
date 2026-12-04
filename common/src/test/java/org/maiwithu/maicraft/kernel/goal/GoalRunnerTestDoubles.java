// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.kernel.goal;

import java.util.ArrayList;
import java.util.List;

import org.maiwithu.maicraft.kernel.ability.AbilityRegistry;
import org.maiwithu.maicraft.kernel.goal.GoalTestAbility.TestInput;
import org.maiwithu.maicraft.kernel.result.Change;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.TaskFactories;
import org.maiwithu.maicraft.kernel.task.TickResult;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;

/** 目标推进器测试（GoalRunnerTest）的离线替身与搭台：世界记忆、下达与逐刻推进、起飞目标与成型的结果都从这里拿。 */
final class GoalRunnerTestDoubles {

    static final GoalTestTick TICK0 = new GoalTestTick(100);

    /** 替身的世界记忆：记下要记的地点。 */
    static final class TestMemory implements RemembersPlaces {
        final List<String> remembered = new ArrayList<>();

        @Override public void remember(String name, WorldPosition position) {
            remembered.add(name + "@" + position.x() + "," + position.y() + "," + position.z());
        }
    }

    static GoalRunner launch(Goal goal, GoalTestAbility ability, GoalRunStore store, RemembersPlaces memory) {
        TaskFactories factories = new TaskFactories();
        AbilityRegistry registry = new AbilityRegistry(factories);
        registry.register(ability);
        return GoalRunner.launch(goal, registry, store, memory);
    }

    /** 下达后逐刻推进到结束，返回目标的结果；刻数用完还没结束就让断言失败。 */
    static TaskResult drive(GoalRunner runner, int maxTicks) {
        return resultOfDrive(runner, maxTicks, true);
    }

    /** 从当前处境接着推进，不重新 start；恢复的目标用这个。 */
    static TaskResult resultOfDrive(GoalRunner runner) {
        return resultOfDrive(runner, 10, false);
    }

    static TaskResult resultOfDrive(GoalRunner runner, int maxTicks, boolean start) {
        long tick = start ? 100 : 200;
        if (start) {
            runner.start(new GoalTestTick(tick++));
        }
        TickResult tickResult = TickResult.RUNNING;
        for (int i = 0; i < maxTicks && tickResult instanceof TickResult.Running; i++) {
            tickResult = runner.tick(new GoalTestTick(tick++));
        }
        return assertInstanceOf(TickResult.Finished.class, tickResult).result();
    }

    /** 起一个一直在飞、停下要先落地的目标，推进过一刻。 */
    static GoalRunner flyingGoal(GoalTestAbility ability, InMemoryGoalRunStore store) {
        ability.shared().keepRunning("飞过去");
        ability.next(new StepDecision.Run(new TestInput("飞过去")));
        GoalRunner runner = launch(Goal.of("maicraft:test", null, null), ability, store, new TestMemory());
        runner.start(TICK0);
        runner.tick(new GoalTestTick(101));
        ability.shared().created.get("飞过去").needsSafeStop = true;
        return runner;
    }

    static TaskResult doneWith(String summary, String item) {
        return TaskResult.builder(TaskResult.Status.DONE, summary)
                .change(Change.of(Change.Kind.ITEM_GAINED, item, 1)).build();
    }
}
