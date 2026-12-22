// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.experience;

import java.util.Comparator;
import java.util.List;
import java.util.function.ToDoubleFunction;

/**
 * 针对一次询问的联合代价分布：每个分支同时带着发生概率、完整代价向量和确定结局。
 * 均值、失败概率、分位与最差尾部都从同一组原子计算，不能在几个分支之间各取最坏再拼起来。
 */
public record CostView(List<AttemptAtom> atoms, double weight, double effective, double excludedWeight, int matched) {

    public CostView {
        atoms = List.copyOf(atoms);
        if (atoms.isEmpty()) throw new IllegalArgumentException("预测至少需要一份基线分布");
        double mass = 0;
        for (AttemptAtom atom : atoms) {
            if (atom == null) throw new IllegalArgumentException("分支不能为空");
            mass += atom.probability();
        }
        if (Math.abs(mass - 1) > 1e-9) throw new IllegalArgumentException("分支概率和应为一");
        if (!Double.isFinite(weight) || weight < 0 || !Double.isFinite(effective) || effective < 0
                || !Double.isFinite(excludedWeight) || excludedWeight < 0 || matched < 0) {
            throw new IllegalArgumentException("证据统计必须有限且非负");
        }
    }

    /** 预期时间（刻）的加权均值。 */
    public double meanTicks() {
        double sum = 0;
        for (AttemptAtom atom : atoms) sum += atom.probability() * atom.cost().ticks();
        return sum;
    }

    /** 按调用方给出的补回价格折算后的期望代价。 */
    public double expectedCost(ResourcePrices prices) {
        double sum = 0;
        for (AttemptAtom atom : atoms) sum += atom.probability() * atom.cost().value(prices);
        return sum;
    }

    /** 目标没有达成的概率（失败与死亡都计入，取消与未知不在原子里）。 */
    public double failure() {
        double sum = 0;
        for (AttemptAtom atom : atoms) {
            if (atom.end() != AttemptEnd.DONE) sum += atom.probability();
        }
        return sum;
    }

    /** 某一确定结局的概率。 */
    public double probability(AttemptEnd end) {
        double sum = 0;
        for (AttemptAtom atom : atoms) {
            if (atom.end() == end) sum += atom.probability();
        }
        return sum;
    }

    /** 按耗时从小到大累计概率，返回首先跨过分位点的那个耗时；不插值出没观测过的值。 */
    public double quantile(double q) {
        if (!(q > 0 && q <= 1)) throw new IllegalArgumentException("分位数应在零到一之间");
        List<AttemptAtom> sorted = atoms.stream()
                .sorted(Comparator.comparingDouble(atom -> atom.cost().ticks())).toList();
        double mass = 0;
        for (AttemptAtom atom : sorted) {
            mass += atom.probability();
            if (mass >= q - 1e-12) return atom.cost().ticks();
        }
        return sorted.getLast().cost().ticks();
    }

    /** 以时间本身为损失的最差尾部均值。 */
    public double tailTicks(double alpha) {
        return tail(atoms, AttemptAtom::probability, atom -> atom.cost().ticks(), alpha);
    }

    /**
     * 以完整代价折算值加未完成或死亡残余为损失的最差尾部均值；
     * 分位点上的概率只取跨过它的那一部分，不把整个临界值组都算进去。
     */
    public double tailLoss(double alpha, ResourcePrices prices, double unfinished, double death) {
        return tail(atoms, AttemptAtom::probability,
                atom -> loss(atom, prices, unfinished, death), alpha);
    }

    /** 均值与最差尾部的加权评分：风险权重为一退化成均值，为零退化成尾部。 */
    public double score(double alpha, double risk, ResourcePrices prices, double unfinished, double death) {
        if (!Double.isFinite(risk) || risk < 0 || risk > 1) throw new IllegalArgumentException("风险权重应在零到一之间");
        double died = probability(AttemptEnd.DIED);
        double mean = expectedCost(prices) + unfinished * (failure() - died) + death * died;
        double tail = tailLoss(alpha, prices, unfinished, death);
        return (1 - risk) * mean + risk * tail;
    }

    private static double loss(AttemptAtom atom, ResourcePrices prices, double unfinished, double death) {
        double residual = switch (atom.end()) {
            case DONE -> 0;
            case DIED -> death;
            default -> unfinished;
        };
        return atom.cost().value(prices) + residual;
    }

    /** 离散最差尾部：从最大损失向下只取满 1-alpha 的概率质量，未取满说明输入概率不守恒。 */
    public static <T> double tail(List<T> events, ToDoubleFunction<T> mass,
                                  ToDoubleFunction<T> loss, double alpha) {
        if (!(alpha >= 0 && alpha < 1)) throw new IllegalArgumentException("置信水平不合法");
        double left = 1 - alpha;
        double sum = 0;
        List<T> sorted = events.stream()
                .sorted(Comparator.comparingDouble(loss).reversed()).toList();
        for (T event : sorted) {
            double take = Math.min(left, mass.applyAsDouble(event));
            sum += take * loss.applyAsDouble(event);
            left -= take;
            if (left <= 1e-12) break;
        }
        if (left > 1e-9) throw new IllegalArgumentException("尾部概率缺失");
        return sum / (1 - alpha);
    }
}
