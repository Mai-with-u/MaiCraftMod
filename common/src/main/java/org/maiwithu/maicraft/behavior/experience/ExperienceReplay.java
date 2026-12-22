// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.experience;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 按真实时间顺序回放已选尝试：预测只能用决策刻之前已经完成的记录，
 * 同一刻完成的结果先预测再一起学，不能把事后结算信息提前写进先前的现场。
 */
public final class ExperienceReplay {

    /** 一次回放的真实选中样本指标：未收尾的尝试单列，不混进误差和白跑概率。 */
    public record Result(int scored, int omitted, double rawError, double modelError,
                         double rawP50, double modelP50, double rawP90, double modelP90,
                         double brier, double p90Cover) {}

    private ExperienceReplay() {}

    /** 按选择刻和编号排序，从真实现场逐步释放记录并输出校准指标。 */
    public static Result replay(List<ActionAttempt> samples, long cut, ExperienceModel model) {
        if (samples == null || model == null) throw new IllegalArgumentException("回放缺少样本或模型");
        List<ActionAttempt> ordered = samples.stream()
                .sorted(Comparator.comparingLong(ActionAttempt::decisionTick).thenComparing(ActionAttempt::id))
                .toList();
        List<ActionAttempt> past = new ArrayList<>();
        List<Double> rawErrors = new ArrayList<>();
        List<Double> modelErrors = new ArrayList<>();
        int omitted = 0;
        double brier = 0;
        int covered = 0;
        for (ActionAttempt sample : ordered) {
            if (sample.rawTicks() <= 0) continue;
            var prior = List.of(new AttemptAtom(1, CostAmount.time(sample.rawTicks()), AttemptEnd.DONE));
            CostView view = model.predict(sample.key(), sample.decisionTick(), sample.rawTicks(), prior, past);
            past.add(sample);
            if (sample.decisionTick() < cut) continue;
            if (!sample.resolved()) {
                omitted++;
                continue;
            }
            double actual = sample.cost().ticks();
            rawErrors.add(Math.abs(sample.rawTicks() - actual));
            modelErrors.add(Math.abs(view.meanTicks() - actual));
            brier += Math.pow(view.failure() - (sample.end() == AttemptEnd.DONE ? 0 : 1), 2);
            if (actual <= view.quantile(.9)) covered++;
        }
        int scored = rawErrors.size();
        if (scored == 0) throw new IllegalArgumentException("验证集没有可评分样本");
        return new Result(scored, omitted, mean(rawErrors), mean(modelErrors),
                quantile(rawErrors, .5), quantile(modelErrors, .5),
                quantile(rawErrors, .9), quantile(modelErrors, .9),
                brier / scored, covered / (double) scored);
    }

    private static double mean(List<Double> values) {
        double sum = 0;
        for (double value : values) sum += value;
        return sum / values.size();
    }

    private static double quantile(List<Double> values, double q) {
        List<Double> sorted = values.stream().sorted().toList();
        int index = (int) Math.ceil(q * sorted.size()) - 1;
        return sorted.get(Math.clamp(index, 0, sorted.size() - 1));
    }
}
