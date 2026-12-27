// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.experience;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 条件经验分布模型：按维度、任务、做法与装备硬匹配，区域按相近程度折扣，
 * 用世界运行刻的时间衰减、规模相似度和先验收缩把历史联合观测合成下一次预测。
 * 成功耗时向本次规模线性缩放，失败损失按已经付出的原值保留，取消与未知单列权重。
 */
public final class ExperienceModel {
    /** 时间衰减的半衰期（刻）：样本年龄每越过这么多刻，分量减半；旧倍率模型与本模型共用这一份，只在此处定义。 */
    public static final double HALF_LIFE_TICKS = 24_000;
    /** 先验收缩的强度：样本还没积累时预测向原价收缩的分量大小；旧倍率模型与本模型共用这一份。 */
    public static final double PRIOR_STRENGTH = 3;

    private final double halfLifeTicks;
    private final double priorStrength;
    private final double otherAreaWeight;
    private final double minScale;
    private final double maxScale;

    public ExperienceModel() {
        this(HALF_LIFE_TICKS, PRIOR_STRENGTH, 0.2, 0.5, 2);
    }

    public ExperienceModel(double halfLifeTicks, double priorStrength, double otherAreaWeight,
                           double minScale, double maxScale) {
        if (!Double.isFinite(halfLifeTicks) || halfLifeTicks <= 0 || !Double.isFinite(priorStrength)
                || priorStrength <= 0 || !Double.isFinite(otherAreaWeight) || otherAreaWeight < 0
                || otherAreaWeight > 1 || !Double.isFinite(minScale) || minScale <= 0
                || !Double.isFinite(maxScale) || maxScale < minScale) {
            throw new IllegalArgumentException("模型参数不合法");
        }
        this.halfLifeTicks = halfLifeTicks;
        this.priorStrength = priorStrength;
        this.otherAreaWeight = otherAreaWeight;
        this.minScale = minScale;
        this.maxScale = maxScale;
    }

    /**
     * 用当前时刻以前已经确认的样本预测本次尝试。
     *
     * @param key      本次询问的硬匹配键与软区域
     * @param now      本次决策的世界运行刻；完成刻不早于此刻的记录不会被看到
     * @param rawTicks 本次未经校准的报价，必须为正
     * @param baseline 本次原价与已有领域概率组成的先验分布
     * @param history 已确认的全部尝试（调用方负责同世界、同角色隔离）
     */
    public CostView predict(AttemptKey key, long now, double rawTicks,
                            List<AttemptAtom> baseline, List<ActionAttempt> history) {
        return predict(key, now, rawTicks, baseline, history, false);
    }

    /** 同上；线上预测刚完成在同一刻的尝试也可用，离线回放仍只释放严格更早完成的结果。 */
    public CostView predictIncludingNow(AttemptKey key, long now, double rawTicks,
                                        List<AttemptAtom> baseline, List<ActionAttempt> history) {
        return predict(key, now, rawTicks, baseline, history, true);
    }

    private CostView predict(AttemptKey key, long now, double rawTicks,
                             List<AttemptAtom> baseline, List<ActionAttempt> history, boolean includeNow) {
        if (key == null) throw new IllegalArgumentException("缺少询问的匹配键");
        if (now < 0 || !Double.isFinite(rawTicks) || rawTicks <= 0) {
            throw new IllegalArgumentException("查询时间或原价无效");
        }
        if (baseline == null || baseline.isEmpty()) throw new IllegalArgumentException("缺少基线分布");
        double priorMass = 0;
        for (AttemptAtom atom : baseline) priorMass += atom.probability();
        if (Math.abs(priorMass - 1) > 1e-9) throw new IllegalArgumentException("基线概率和应为一");

        List<AttemptAtom> atoms = new ArrayList<>();
        for (AttemptAtom atom : baseline) {
            atoms.add(new AttemptAtom(priorStrength * atom.probability(), atom.cost(), atom.end()));
        }
        double sum = 0;
        double squares = 0;
        double excluded = 0;
        int matched = 0;
        Set<String> seen = new HashSet<>();
        if (history != null) {
            for (ActionAttempt row : history) {
                if (row == null || row.completedTick() > now || (!includeNow && row.completedTick() == now)
                        || !key.compatible(row.key())
                        || !seen.add(row.id())) {
                    continue;
                }
                boolean scaled = row.rawTicks() > 0;
                double scale = scaled ? rawTicks / row.rawTicks() : 1;
                double weight = weight(key, now, row, scale);
                if (weight == 0) continue;
                if (!row.resolved() || !row.attributable()) {
                    excluded += weight;
                    continue;
                }
                CostAmount cost = row.cost();
                if (row.end() == AttemptEnd.DONE && scaled) cost = cost.withTicks(cost.ticks() * scale);
                atoms.add(new AttemptAtom(weight, cost, row.end()));
                sum += weight;
                squares += weight * weight;
                matched++;
            }
        }
        double norm = priorStrength + sum;
        List<AttemptAtom> normalized = atoms.stream()
                .map(atom -> new AttemptAtom(atom.probability() / norm, atom.cost(), atom.end()))
                .toList();
        double effective = squares == 0 ? 0 : sum * sum / squares;
        return new CostView(normalized, sum, effective, excluded, matched);
    }

    /**
     * 等待能与别的工作重叠时，估计仍要角色亲手做的部分。包含刻已经计入走路与备料子动作。
     * 没有分开计时的记录不能证明整段都在操作，只用确实留出等待的成功记录。
     */
    double occupied(AttemptKey key, long now, double raw, double prior, List<ActionAttempt> history) {
        double ticks = priorStrength * prior;
        double mass = priorStrength;
        for (ActionAttempt row : history) {
            if (row.end() != AttemptEnd.DONE || !row.attributable() || !key.compatible(row.key())
                    || row.completedTick() > now || row.rawTicks() <= 0 || row.includedTicks() <= 0
                    || row.includedTicks() >= row.cost().ticks()) continue;
            double weight = weight(key, now, row, raw / row.rawTicks());
            // 操作机器的时间按每趟实付收缩，不能把多等的加工时间按比例放大成多点了几次界面。
            ticks += weight * row.includedTicks();
            mass += weight;
        }
        return ticks / mass;
    }

    private double weight(AttemptKey key, long now, ActionAttempt row, double scale) {
        if (scale < minScale || scale > maxScale) return 0;
        return ageWeight(now - row.completedTick()) * Math.min(scale, 1 / scale) * areaWeight(key, row.key());
    }

    private double ageWeight(long ageTicks) {
        if (ageTicks < 0) return 0;
        return Math.pow(0.5, ageTicks / halfLifeTicks);
    }

    private double areaWeight(AttemptKey asked, AttemptKey recorded) {
        return asked.area().equals(recorded.area()) ? 1 : otherAreaWeight;
    }
}
