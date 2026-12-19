// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.kernel.ability;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.goal.Goal;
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
}
