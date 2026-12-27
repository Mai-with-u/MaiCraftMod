// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.kernel.ability;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.goal.Goal;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 按能力把一个目标估一遍：单件事问那项能力的估算口，sequence 逐步估（步骤本身是 sequence 的再套一层）。
 * 前一步做完后的变化由能力自己的估算钩子交出，终点与耗时再由估算本身带着往后推：
 * 后面的步骤从推演到的位置和时刻起算，按推演下来的变化估。
 * 推演只活在这次估算里，不改真实背包、世界记忆或任务。只问价不动手，在客户端线程上调。
 */
public final class GoalEstimates {

    /**
     * sequence 里一步的估算。
     *
     * @param index    第几步（从 0 数）
     * @param goal     这一步的目标
     * @param estimate 这一步的估算；这一步本身是 sequence 时为 null，看 steps
     * @param steps    这一步本身是 sequence 时它的各步；否则为空
     */
    public record StepEstimate(int index, Goal goal, GoalEstimate estimate, List<StepEstimate> steps) {
        public StepEstimate {
            steps = steps == null ? List.of() : List.copyOf(steps);
        }

        /** 这一步（连同套在里面的各步）有没有因为附近还没看完而估不了的。 */
        public boolean stillLooking() {
            return estimate != null ? estimate.stillLooking() : steps.stream().anyMatch(StepEstimate::stillLooking);
        }
    }

    private final AbilityRegistry registry;

    public GoalEstimates(AbilityRegistry registry) {
        this.registry = Objects.requireNonNull(registry, "registry");
    }

    /** 单件事：问那项能力的估算口，没实现的说"这项能力还不估"；估算口出了错也只说估不了，不影响下单。 */
    public GoalEstimate single(Goal goal, TickContext tick) {
        return single(goal, tick, EstimationState.empty());
    }

    /** 单件事，带着前面步骤推演下来的变化估。 */
    public GoalEstimate single(Goal goal, TickContext tick, EstimationState before) {
        String what = describe(goal);
        if (!(registry.find(goal.ability()).orElse(null) instanceof EstimatesGoal estimates)) {
            return GoalEstimate.notEstimated(what);
        }
        try {
            return estimates.estimate(goal, tick, before);
        } catch (RuntimeException failed) {
            return GoalEstimate.unknown(what, "估算时出错：" + failed.getMessage());
        }
    }

    /** sequence 从第 from 步（从 0 数）起逐步估到最后一步。 */
    public List<StepEstimate> steps(Goal sequence, int from, TickContext tick) {
        return walk(sequence, from, tick, EstimationState.empty()).steps();
    }

    // 一步步往下估并接着推演：每步按前面推演下来的变化估，估完问能力这一步会改变什么，再交给下一步。
    // 套在里面的 sequence 共用同一份推演状态，里面的步骤做完的变化也会交给外层后面的步骤。
    private Walk walk(Goal sequence, int from, TickContext tick, EstimationState before) {
        List<StepEstimate> steps = new ArrayList<>();
        EstimationState after = before;
        for (int index = Math.max(0, from); index < sequence.steps().size(); index++) {
            Goal step = sequence.steps().get(index);
            if (step.steps().isEmpty()) {
                // 前面步骤估几刻，后面的估算就把钟拨到几刻以后：依赖时间或设施批次完成时刻的判断才看得到真实起算点。
                GoalEstimate estimate = single(step, shifted(tick, after.elapsedTicks()), after);
                steps.add(new StepEstimate(index, step, estimate, List.of()));
                after = advance(step, estimate, after);
            } else {
                Walk nested = walk(step, 0, tick, after);
                steps.add(new StepEstimate(index, step, null, nested.steps()));
                after = nested.after();
            }
        }
        return new Walk(steps, after);
    }

    // 这一步做完后的推演：先让能力补上物品等变化，再把估算自己带的终点与耗时接上。
    // 终点不明时 advance 保留原来的位置和范围，不把角色当成回到出发点。
    private EstimationState advance(Goal goal, GoalEstimate estimate, EstimationState before) {
        return project(goal, estimate, before).advance(estimate.ending());
    }

    // 这一步估完以后交给能力自己的钩子推演下一步的变化；钩子出错只当没推演，不让估算整件失败。
    private EstimationState project(Goal goal, GoalEstimate estimate, EstimationState before) {
        if (!(registry.find(goal.ability()).orElse(null) instanceof EstimatesGoal estimates)) return before;
        try {
            return estimates.project(goal, estimate, before);
        } catch (RuntimeException failed) {
            return before;
        }
    }

    // 估算按推算出来的时刻往外看：基础刻号加上前面步骤已经估出的耗时，角色仍是此刻的同一个。
    private static TickContext shifted(TickContext base, long elapsedTicks) {
        if (elapsedTicks == 0) return base;
        return new ShiftedTick(base, elapsedTicks);
    }

    private record ShiftedTick(TickContext base, long offset) implements TickContext {
        @Override public long gameTick() {
            return Math.addExact(base.gameTick(), offset);
        }

        @Override public PlayerContext player() {
            return base.player();
        }
    }

    /** 一段步骤估完后的结果：各步估算与推演到最后的变化。 */
    private record Walk(List<StepEstimate> steps, EstimationState after) {}

    /**
     * sequence 第 finished 步（从 0 数）刚做完：后面还没开始的步骤里，此刻不用走路就能做的那几步。
     * 只看这件 sequence 自己写的步骤；套在里面的 sequence 整体没有一个档位，不列。
     */
    public List<StepEstimate> readyAfter(Goal sequence, int finished, TickContext tick) {
        // 这里问的是此刻能做什么，每步只读真实现场。未来某步还没拿到的东西不能提前借用。
        List<StepEstimate> ready = new ArrayList<>();
        for (int index = Math.max(0, finished + 1); index < sequence.steps().size(); index++) {
            Goal step = sequence.steps().get(index);
            if (!step.steps().isEmpty()) continue;
            GoalEstimate estimate = single(step, tick);
            if (estimate.effort() == GoalEstimate.Effort.READY && !estimate.uncertainQuantity()) {
                ready.add(new StepEstimate(index, step, estimate, List.of()));
            }
        }
        return List.copyOf(ready);
    }

    /** 估的是什么：能力，写了目的就带上目的。 */
    private static String describe(Goal goal) {
        return goal.purpose() == null || goal.purpose().isBlank()
                ? goal.ability() : goal.ability() + "（" + goal.purpose() + "）";
    }
}
