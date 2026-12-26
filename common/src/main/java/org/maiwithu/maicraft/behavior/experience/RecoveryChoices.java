// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.experience;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 同一目标换做法。一次失手只排除刚试过的做法，保留每次真实损耗，按整条路径的尾部选第一步。 */
public final class RecoveryChoices {
    // 计算预算沿用取货与换面的现场上限。三种做法最多六种先后顺序，路径太多时整次保留原选择。
    public static final int LIMIT = 3;
    public static final int BUDGET = 4000;
    private static final Logger LOG = LoggerFactory.getLogger(RecoveryChoices.class);

    private RecoveryChoices() {}

    /** 每个可选做法用自己的原价估成功时间，风险与缺料的额外费用在这一步只收一次。 */
    public record Choice(AttemptKey key, double raw, double extra) {}

    /** 候选按原优先级传入。没有证据、无法推演死亡后的处境或算不完时，仍从第一个开始。 */
    public static int first(AttemptCollector attempts, List<Choice> choices, int budget) {
        long now = attempts.now();
        if (!attempts.mode().applies() || now < 0 || choices.size() < 2 || choices.size() > LIMIT) return 0;
        try {
            var outcomes = new ArrayList<List<RecoveryPlanner.Outcome>>();
            boolean evidence = false;
            double unfinished = Double.POSITIVE_INFINITY;
            for (Choice choice : choices) {
                var prior = List.of(new AttemptAtom(1, CostAmount.time(choice.raw()), AttemptEnd.DONE));
                CostView view = attempts.predict(choice.key(), choice.raw(), prior, now);
                if (view.probability(AttemptEnd.DIED) > 0) return 0;
                evidence |= view.matched() > 0;
                outcomes.add(outcomes(view, choice.extra()));
                unfinished = Math.min(unfinished, choice.raw());
            }
            if (!evidence) return 0;
            var goal = new RecoveryPlanner.Goal(ResourcePrices.timeOnly(), unfinished, 0, 0, 0,
                    ExperienceScore.TAIL_ALPHA, ExperienceScore.TAIL_RISK);
            return best(outcomes, goal, budget);
        } catch (RecoveryPlanner.BudgetExhausted | IllegalArgumentException failure) {
            LOG.warn("换做法时保留原顺序，恢复路径未算完：{}", failure.getMessage());
            return 0;
        }
    }

    /** 多次花费完全相同且结局相同才合并概率。把所有成功先取均值会漏掉偶尔绕很远的路线。 */
    private static List<RecoveryPlanner.Outcome> outcomes(CostView view, double extra) {
        var masses = new LinkedHashMap<Loss, Double>();
        for (AttemptAtom atom : view.atoms()) {
            var cost = atom.cost().withTicks(atom.cost().ticks() + extra);
            masses.merge(new Loss(cost, atom.end()), atom.probability(), Double::sum);
        }
        var results = new ArrayList<RecoveryPlanner.Outcome>();
        masses.forEach((loss, mass) -> results.add(new RecoveryPlanner.Outcome(mass, loss.cost(), loss.end())));
        return results;
    }

    /** 只有已确认的消耗与结局都一样，才是同一笔损失。 */
    private record Loss(CostAmount cost, AttemptEnd end) {}

    /** 同一轮现场和许可固定，节点只需区分还没试过哪些做法。已付多少不改变可观察的后继。 */
    private static int best(List<List<RecoveryPlanner.Outcome>> outcomes, RecoveryPlanner.Goal goal, int budget) {
        int full = (1 << outcomes.size()) - 1;
        var graph = new HashMap<String, List<RecoveryPlanner.Move>>();
        for (int mask = 1; mask <= full; mask++) {
            var moves = new ArrayList<RecoveryPlanner.Move>();
            for (int i = 0; i < outcomes.size(); i++) {
                if ((mask & (1 << i)) == 0) continue;
                int rest = mask & ~(1 << i);
                Map<String, String> next = rest == 0 ? Map.of() : Map.of(
                        AttemptEnd.BLOCKED.name(), Integer.toString(rest),
                        AttemptEnd.EMPTY.name(), Integer.toString(rest));
                moves.add(new RecoveryPlanner.Move(Integer.toString(i), outcomes.get(i), next));
            }
            graph.put(Integer.toString(mask), moves);
        }
        String start = Integer.toString(full);
        var plans = RecoveryPlanner.exact(graph, start, goal, budget);
        double best = plans.getFirst().score();
        // 同分时按原先选出的完整方案优先，不让分支枚举顺序或浮点误差改变第一步。
        return plans.stream().takeWhile(plan -> plan.score() <= best + 1e-9)
                .mapToInt(plan -> Integer.parseInt(plan.policy().get(start))).min().orElse(0);
    }
}
