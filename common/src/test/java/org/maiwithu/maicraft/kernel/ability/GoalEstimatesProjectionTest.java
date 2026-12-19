// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.kernel.ability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.goal.Goal;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.goal.StepContext;
import org.maiwithu.maicraft.kernel.goal.StepDecision;
import org.maiwithu.maicraft.kernel.param.ParamSpecs;
import org.maiwithu.maicraft.kernel.param.ParamValues;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.TaskFactories;
import org.maiwithu.maicraft.kernel.task.TickContext;

/** 多步估算用能力自己的钩子往下推演：前面步骤交出的变化交给后面步骤，内核不认能力名字。 */
class GoalEstimatesProjectionTest {

    private record Tick(long gameTick) implements TickContext {
        @Override public PlayerContext player() {
            return null;
        }
    }

    /** 假能力：估之前看推演里有没有这一步要的东西，做完交出下一步的变化。 */
    private static final class Produces implements AbilityModule, EstimatesGoal {
        private final String produces;
        private final AbilitySpec spec;

        Produces(String id, String produces) {
            this.produces = produces;
            this.spec = new AbilitySpec(id, "假能力", AbilityDoc.forAbility(id.substring(id.indexOf(':') + 1)),
                    ParamSpecs.EMPTY, Set.of(), ExecutionMode.CONTROLS_PLAYER, Set.of(), List.of(), Listing.LISTED);
        }

        @Override public AbilitySpec spec() {
            return spec;
        }

        @Override public StepDecision decide(StepContext step) {
            return new StepDecision.Finish(TaskResult.done("做完"));
        }

        @Override public GoalEstimate estimate(Goal goal, TickContext tick) {
            return new GoalEstimate(GoalEstimate.Effort.NEARBY, "缺", "还得去拿", 10.0, 10, List.of(), false);
        }

        @Override public GoalEstimate estimate(Goal goal, TickContext tick, EstimationState before) {
            if (before.extra(produces) > 0) {
                return new GoalEstimate(GoalEstimate.Effort.READY, "有", "前面步骤已备好", null, 5, List.of(), false);
            }
            return estimate(goal, tick);
        }

        @Override public EstimationState project(Goal goal, GoalEstimate estimate, EstimationState before) {
            if (estimate.effort() == GoalEstimate.Effort.NEARBY) return before.plus(produces, 1);
            return before;
        }
    }

    /** 假能力：记下估这一样时看到的前面推演，再交出自己的终点与耗时。 */
    private static final class Walks implements AbilityModule, EstimatesGoal {
        private final AbilitySpec spec;
        private final GoalEstimate.Ending ending;
        EstimationState seenState;
        TickContext seenTick;

        Walks(String id, GoalEstimate.Ending ending) {
            this.spec = new AbilitySpec(id, "假能力", AbilityDoc.forAbility(id.substring(id.indexOf(':') + 1)),
                    ParamSpecs.EMPTY, Set.of(), ExecutionMode.CONTROLS_PLAYER, Set.of(), List.of(), Listing.LISTED);
            this.ending = ending;
        }

        @Override public AbilitySpec spec() {
            return spec;
        }

        @Override public StepDecision decide(StepContext step) {
            return new StepDecision.Finish(TaskResult.done("做完"));
        }

        @Override public GoalEstimate estimate(Goal goal, TickContext tick) {
            return estimate(goal, tick, EstimationState.empty());
        }

        @Override public GoalEstimate estimate(Goal goal, TickContext tick, EstimationState before) {
            seenState = before;
            seenTick = tick;
            return new GoalEstimate(GoalEstimate.Effort.NEARBY, "走", "走过去", 10.0, 5, List.of(), false, false,
                    ending);
        }
    }

    /** 假能力：估到「走到终点、花这些刻」，并交出会多出一件东西的变化；弄不到的写法什么都不交。 */
    private static final class ProducesAndEnds implements AbilityModule, EstimatesGoal {
        private final AbilitySpec spec;
        private final WorldPosition at;
        private final long ticks;
        GoalEstimate given;
        EstimationState seenState;

        ProducesAndEnds(String id, WorldPosition at, long ticks) {
            this.spec = new AbilitySpec(id, "假能力", AbilityDoc.forAbility(id.substring(id.indexOf(':') + 1)),
                    ParamSpecs.EMPTY, Set.of(), ExecutionMode.CONTROLS_PLAYER, Set.of(), List.of(), Listing.LISTED);
            this.at = at;
            this.ticks = ticks;
        }

        @Override public AbilitySpec spec() {
            return spec;
        }

        @Override public StepDecision decide(StepContext step) {
            return new StepDecision.Finish(TaskResult.done("做完"));
        }

        @Override public GoalEstimate estimate(Goal goal, TickContext tick) {
            return estimate(goal, tick, EstimationState.empty());
        }

        @Override public GoalEstimate estimate(Goal goal, TickContext tick, EstimationState before) {
            seenState = before;
            given = at == null
                    ? new GoalEstimate(GoalEstimate.Effort.BLOCKED, "缺", "弄不到", null, null, List.of(), false)
                    : new GoalEstimate(GoalEstimate.Effort.NEARBY, "拿", "走过去拿", 10.0, 10, List.of(), false,
                            false, GoalEstimate.Ending.at(at, ticks), Map.of("test:thing", 1L));
            return given;
        }

        @Override public EstimationState project(Goal goal, GoalEstimate estimate, EstimationState before) {
            // 物品变化只在估得出这条路时交出去；弄不到时推演账原样往后传。
            return at == null ? before : before.plus("test:thing", 1);
        }
    }

    @Test
    void 多步估算把落脚点与物品变化交给下一步_弄不到时后面收到空推演() {
        WorldPosition end = new WorldPosition(30, 64, 0, null);
        AbilityRegistry registry = new AbilityRegistry(new TaskFactories());
        ProducesAndEnds first = new ProducesAndEnds("maicraft:use", end, 200);
        ProducesAndEnds second = new ProducesAndEnds("maicraft:obtain", end, 60);
        registry.register(first);
        registry.register(second);
        Goal sequence = new Goal("maicraft:sequence", null, null, ParamValues.EMPTY, null,
                List.of(Goal.of("maicraft:use", null, ParamValues.EMPTY),
                        Goal.of("maicraft:obtain", null, ParamValues.EMPTY)), null);

        new GoalEstimates(registry).steps(sequence, 0, new Tick(1));

        // ① 第一步的终点与终点刻交给第二步：位置与已推演刻都按第一步的落点算。
        assertEquals(end, second.seenState.position().orElseThrow());
        assertEquals(200, second.seenState.elapsedTicks());
        // ② 第一步交出的物品变化进了推演账：第二步按身上已经多出一件来估。
        assertEquals(1, second.seenState.extra("test:thing"));
        // ④ 外层聚合取最重档、秒数相加。
        GoalEstimate combined = GoalEstimate.several("两步", List.of(first.given, second.given));
        assertEquals("nearby", combined.effort().wireName());
        assertEquals(20, combined.roughSeconds(), "两步各 10 秒，外层相加");
        // ③ 第一步弄不到时：推演账不往前带，整件不给秒数。
        AbilityRegistry failing = new AbilityRegistry(new TaskFactories());
        ProducesAndEnds blocked = new ProducesAndEnds("maicraft:use", null, 0);
        ProducesAndEnds after = new ProducesAndEnds("maicraft:obtain", end, 60);
        failing.register(blocked);
        failing.register(after);
        Goal stuck = new Goal("maicraft:sequence", null, null, ParamValues.EMPTY, null,
                List.of(Goal.of("maicraft:use", null, ParamValues.EMPTY),
                        Goal.of("maicraft:obtain", null, ParamValues.EMPTY)), null);
        new GoalEstimates(failing).steps(stuck, 0, new Tick(1));
        assertEquals(EstimationState.empty(), after.seenState, "弄不到的一步不往推演账里带任何东西");
        assertNull(GoalEstimate.several("两步", List.of(blocked.given, after.given)).roughSeconds(),
                "有一部弄不到，整件不给秒数");
    }

    @Test
    void 第一步估出来的东西交给第二步_套在里面的步骤也接着同一份推演() {
        AbilityRegistry registry = new AbilityRegistry(new TaskFactories());
        registry.register(new Produces("maicraft:use", "test:thing"));
        registry.register(new Produces("maicraft:obtain", "test:inner"));
        registry.register(new Produces("maicraft:sleep", "test:thing"));
        Goal first = Goal.of("maicraft:use", null, ParamValues.EMPTY);
        Goal innerStep = Goal.of("maicraft:obtain", null, ParamValues.EMPTY);
        Goal second = Goal.of("maicraft:sleep", null, ParamValues.EMPTY);
        Goal inner = new Goal("maicraft:sequence", null, null, ParamValues.EMPTY, null, List.of(innerStep), null);
        Goal sequence = new Goal("maicraft:sequence", null, null, ParamValues.EMPTY, null,
                List.of(first, inner, second), null);

        List<GoalEstimates.StepEstimate> steps = new GoalEstimates(registry).steps(sequence, 0, new Tick(1));

        assertEquals("nearby", steps.get(0).estimate().effort().wireName(), "第一步还没推演出东西");
        assertEquals("nearby", steps.get(1).steps().getFirst().estimate().effort().wireName(),
                "套在里面的第一步同样还没推演戏出东西");
        assertEquals("ready", steps.get(2).estimate().effort().wireName(), "前面两步推演出来的东西够第二步用");
    }

    @Test
    void 此刻顺手能做的事不能依赖还没开始的取货() {
        AbilityRegistry registry = new AbilityRegistry(new TaskFactories());
        registry.register(new Produces("maicraft:obtain", "test:thing"));
        registry.register(new Produces("maicraft:sleep", "test:thing"));
        Goal take = Goal.of("maicraft:obtain", null, ParamValues.EMPTY);
        Goal sleep = Goal.of("maicraft:sleep", null, ParamValues.EMPTY);
        Goal sequence = new Goal("maicraft:sequence", null, null, ParamValues.EMPTY, null,
                List.of(sleep, take, sleep), null);
        assertEquals(List.of(), new GoalEstimates(registry).readyAfter(sequence, 0, new Tick(1)));
    }

    @Test
    void 后面的估算从前面推演到的位置和时刻起算() {
        AbilityRegistry registry = new AbilityRegistry(new TaskFactories());
        WorldPosition at = new WorldPosition(10, 64, 0, null);
        registry.register(new Walks("maicraft:use", GoalEstimate.Ending.at(at, 200)));
        Walks second = new Walks("maicraft:obtain", GoalEstimate.Ending.within(at, 4, 60));
        registry.register(second);
        Goal first = Goal.of("maicraft:use", null, ParamValues.EMPTY);
        Goal next = Goal.of("maicraft:obtain", null, ParamValues.EMPTY);
        Goal sequence = new Goal("maicraft:sequence", null, null, ParamValues.EMPTY, null,
                List.of(first, next), null);

        new GoalEstimates(registry).steps(sequence, 0, new Tick(1));

        assertEquals(at, second.seenState.position().orElseThrow(), "前一步的终点交给后面步骤");
        assertEquals(0, second.seenState.positionSpreadBlocks());
        assertEquals(200, second.seenState.elapsedTicks());
        assertEquals(201, second.seenTick.gameTick(), "依赖时间的判断按推演后的时刻看");
    }

    @Test
    void 终点不明时保留已经扩大的位置范围_不把角色当成回到原点() {
        AbilityRegistry registry = new AbilityRegistry(new TaskFactories());
        WorldPosition center = new WorldPosition(0, 64, 0, null);
        registry.register(new Walks("maicraft:use", GoalEstimate.Ending.within(center, 12, 60)));
        Walks second = new Walks("maicraft:obtain", GoalEstimate.Ending.within(center, 25, 40));
        registry.register(second);
        Walks third = new Walks("maicraft:sleep", GoalEstimate.Ending.NONE);
        registry.register(third);
        Goal sequence = new Goal("maicraft:sequence", null, null, ParamValues.EMPTY, null,
                List.of(Goal.of("maicraft:use", null, ParamValues.EMPTY),
                        Goal.of("maicraft:obtain", null, ParamValues.EMPTY),
                        Goal.of("maicraft:sleep", null, ParamValues.EMPTY)), null);

        new GoalEstimates(registry).steps(sequence, 0, new Tick(1));

        assertEquals(center, third.seenState.position().orElseThrow());
        assertEquals(25, third.seenState.positionSpreadBlocks());
        assertEquals(100, third.seenState.elapsedTicks());
        assertEquals(101, third.seenTick.gameTick());
    }
}
