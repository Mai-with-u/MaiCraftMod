// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.experience;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * 影子排名：在原选择照常执行之前，用同一份不可变经验快照算出新模型会怎样排列同一批既有候选。
 * 这里只做只读判断，不生成新候选，也不改变原顺序；冷启动没有证据时原样保留原序。
 */
public final class ShadowRanking {

    /** 一个已经过许可与范围筛选的候选：编号、硬匹配键、冻结原价和原报价基线。 */
    public record Candidate(String id, AttemptKey key, double rawTicks, List<AttemptAtom> baseline) {
        public Candidate {
            if (id == null || id.isBlank()) throw new IllegalArgumentException("缺少候选编号");
            if (key == null || !Double.isFinite(rawTicks) || rawTicks <= 0) {
                throw new IllegalArgumentException("候选匹配键或原价无效");
            }
            baseline = List.copyOf(baseline);
            if (baseline.isEmpty()) throw new IllegalArgumentException("候选缺少基线分布");
        }
    }

    /** 评分口径：资源补回价格、残余损失、期限、尾部置信水平与风险权重。 */
    public record Goal(ResourcePrices prices, double unfinished, double death, double deadline,
                       double latePrice, double alpha, double risk) {
        public Goal {
            if (prices == null) throw new IllegalArgumentException("缺少资源价格");
            for (double value : new double[] {unfinished, death, deadline, latePrice, alpha, risk}) {
                if (!Double.isFinite(value) || value < 0) throw new IllegalArgumentException("评分参数非法");
            }
            if (alpha >= 1 || risk > 1) throw new IllegalArgumentException("风险参数非法");
        }
    }

    /** 一个候选的预测：均值、未达成概率、最差尾部与综合评分，连同支撑证据量。 */
    public record Scored(String id, double mean, double failure, double tail, double score,
                         double weight, double effective, int matched) {}

    /** 原序、影子序与两者是否不同；原序保持不变，影子序只作比较。 */
    public record Ranking(List<Scored> original, List<Scored> shadow, boolean changed) {}

    private ShadowRanking() {}

    /** 用 asOf 以前的确认样本给同一批候选打分并按评分稳定重排影子序。 */
    public static Ranking rank(ActionExperience history, long asOf, List<Candidate> candidates, Goal goal) {
        if (history == null || candidates == null || candidates.isEmpty() || goal == null) {
            throw new IllegalArgumentException("影子排名参数不全");
        }
        List<Scored> original = new ArrayList<>();
        boolean anyEvidence = false;
        for (Candidate candidate : candidates) {
            CostView view = history.predict(candidate.key(), candidate.rawTicks(), candidate.baseline(), asOf);
            original.add(score(candidate, view, goal));
            anyEvidence |= view.weight() > 0;
        }
        List<Scored> shadow = new ArrayList<>(original);
        if (anyEvidence) {
            shadow.sort(Comparator.comparingDouble(Scored::score)
                    .thenComparingInt(scored -> indexOf(original, scored.id())));
        }
        boolean changed = !shadow.equals(original);
        return new Ranking(List.copyOf(original), List.copyOf(shadow), changed);
    }

    private static Scored score(Candidate candidate, CostView view, Goal goal) {
        double mean = 0;
        double tail = CostView.tail(view.atoms(), AttemptAtom::probability,
                atom -> loss(atom, goal), goal.alpha());
        for (AttemptAtom atom : view.atoms()) mean += atom.probability() * loss(atom, goal);
        double scored = (1 - goal.risk()) * mean + goal.risk() * tail;
        return new Scored(candidate.id(), mean, view.failure(), tail, scored,
                view.weight(), view.effective(), view.matched());
    }

    /** 单份预测按同一口径算均值和尾部加权评分，供领域在同一档候选内排序。 */
    public static double scored(CostView view, Goal goal) {
        if (view == null || goal == null) throw new IllegalArgumentException("缺少预测或评分口径");
        double mean = 0;
        for (AttemptAtom atom : view.atoms()) mean += atom.probability() * loss(atom, goal);
        double tail = CostView.tail(view.atoms(), AttemptAtom::probability,
                atom -> loss(atom, goal), goal.alpha());
        return (1 - goal.risk()) * mean + goal.risk() * tail;
    }

    private static double loss(AttemptAtom atom, Goal goal) {
        double residual = switch (atom.end()) {
            case DIED -> goal.death();
            case DONE -> 0;
            default -> goal.unfinished();
        };
        return atom.cost().value(goal.prices()) + residual
                + goal.latePrice() * Math.max(0, atom.cost().ticks() - goal.deadline());
    }

    private static int indexOf(List<Scored> scored, String id) {
        for (int index = 0; index < scored.size(); index++) {
            if (scored.get(index).id().equals(id)) return index;
        }
        return scored.size();
    }

    /**
     * 把同一批既有候选按经验预测重排；冷启动、无证据或编号重复时原样返回。
     * 调用方只在扩展开学习档位为正式参与时调用，候选的许可、范围与硬约束已由原路径筛好。
     */
    public static <T> List<T> reorder(ActionExperience history, long asOf, List<T> candidates,
                                      Function<T, String> id, Function<T, Candidate> describe, Goal goal) {
        if (history == null || candidates == null || candidates.size() < 2) return candidates == null ? List.of() : candidates;
        Map<String, T> byId = new HashMap<>();
        List<Candidate> described = new ArrayList<>();
        for (T candidate : candidates) {
            String key = id.apply(candidate);
            if (key == null || key.isBlank() || byId.putIfAbsent(key, candidate) != null) return candidates;
            described.add(describe.apply(candidate));
        }
        Ranking ranking = rank(history, asOf, described, goal);
        if (!ranking.changed()) return candidates;
        List<T> ordered = new ArrayList<>();
        for (Scored scored : ranking.shadow()) ordered.add(byId.get(scored.id()));
        return List.copyOf(ordered);
    }
}
