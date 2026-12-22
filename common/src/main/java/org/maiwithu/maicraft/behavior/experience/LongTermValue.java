// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.experience;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 跨多步和跨夜的长期价值计算：跨夜复用、有限库存的顺路收益、无人值守加工并行、
 * 竞争结局与右删失的完成概率和限制平均等待，以及资源边际补回成本。
 * 所有输入概率、价格和观察都由调用方从真实现场或明确假设提供，这里不写死游戏规则。
 */
public final class LongTermValue {

    private LongTermValue() {}

    /** 一次加工步骤的耗时拆分：投料、可独立运行的加工、真正能并行的其他活、收货。 */
    public static long production(long feed, long processing, long other, long collect) {
        if (Math.min(Math.min(feed, processing), Math.min(other, collect)) < 0) {
            throw new IllegalArgumentException("时间不能为负");
        }
        return Math.addExact(Math.addExact(feed, Math.max(processing, other)), collect);
    }

    /**
     * 到观察终点仍未结束的一趟只提供存活下界；阻塞与成功是竞争结局。
     */
    public record Observation(int duration, boolean censored, boolean success) {
        public Observation {
            if (duration < 0 || censored && success) throw new IllegalArgumentException("观察无效");
        }
    }

    /** 截至给定时限，完成、明确失败、仍在进行三种概率，以及截断期望等待时间。 */
    public record Horizon(double done, double failed, double pending, double restrictedMean) {}

    /**
     * 竞争风险估计：每个事件时刻先按风险集里的概率结算成功与失败，再移出本刻事件；
     * 限制平均等待时间是存活曲线到期限的面积。最后全部删失且仍未覆盖期限时拒绝外推。
     */
    public static Horizon competing(List<Observation> rows, int limit) {
        if (rows == null || rows.isEmpty() || limit < 0) throw new IllegalArgumentException("观察窗口无效");
        Map<Integer, int[]> counts = new TreeMap<>();
        for (Observation row : rows) {
            if (row == null) throw new IllegalArgumentException("观察不能为空");
            counts.computeIfAbsent(row.duration(), ignored -> new int[3])[
                    row.censored() ? 2 : row.success() ? 0 : 1]++;
        }
        int alive = rows.size();
        int prev = 0;
        double survival = 1;
        double done = 0;
        double failed = 0;
        double area = 0;
        for (Map.Entry<Integer, int[]> entry : counts.entrySet()) {
            int t = entry.getKey();
            if (t > limit) break;
            int[] count = entry.getValue();
            area += survival * (t - prev);
            done += survival * count[0] / alive;
            failed += survival * count[1] / alive;
            survival *= 1 - (count[0] + count[1]) / (double) alive;
            alive -= count[0] + count[1] + count[2];
            prev = t;
        }
        if (alive == 0 && prev < limit && survival > 0) {
            throw new IllegalArgumentException("观察不足以覆盖此时限");
        }
        return new Horizon(done, failed, survival, area + survival * (limit - prev));
    }

    /**
     * 跨夜复用：首次准备只付一次；后续每晚要同时满足仍在当地、床仍可回收且仍有需要。
     * 返回相对基准的净节省，正数表示比每晚另找地方更省。
     */
    public static double nights(double prepare, double roundTrip, double placeCollect,
                                double[] continueGivenPrevious, double discount) {
        if (!(discount >= 0 && discount <= 1) || continueGivenPrevious == null) {
            throw new IllegalArgumentException("折扣参数无效");
        }
        double value = -prepare;
        double reach = 1;
        value += roundTrip - placeCollect;
        for (double next : continueGivenPrevious) {
            if (!(next >= 0 && next <= 1)) throw new IllegalArgumentException("留在当地的概率无效");
            reach *= next * discount;
            value += reach * (roundTrip - placeCollect);
        }
        return value;
    }

    /** 一条互斥的未来需求轨迹：出现概率与每阶段还缺的件数。 */
    public record Demand(double probability, int[] shortage) {
        public Demand {
            shortage = shortage == null ? new int[0] : shortage.clone();
            for (int count : shortage) {
                if (count < 0) throw new IllegalArgumentException("缺口不能为负");
            }
        }

        @Override public int[] shortage() {
            return shortage.clone();
        }
    }

    /**
     * 顺路带回 yield 件能省下的未来补齐代价：同一份库存只抵扣一次缺口，
     * 整趟固定路费只在这批货把当前阶段缺口清零时才计入，多条需求轨迹互斥。
     */
    public static double detour(List<Demand> paths, int yield, double fixedTrip, double perItem,
                                double added, double carry, double discount) {
        if (paths == null || yield < 0 || !(discount >= 0 && discount <= 1)) {
            throw new IllegalArgumentException("收益参数无效");
        }
        double net = -added - carry;
        double sum = 0;
        for (Demand path : paths) {
            if (path == null || !(path.probability() > 0)) throw new IllegalArgumentException("需求权重无效");
            sum += path.probability();
            int remaining = yield;
            double factor = 1;
            for (int shortage : path.shortage()) {
                if (shortage < 0) throw new IllegalArgumentException("缺口不能为负");
                int saved = Math.min(shortage, remaining);
                net += path.probability() * factor * (perItem * saved
                        + (shortage > 0 && saved == shortage ? fixedTrip : 0));
                remaining -= saved;
                factor *= discount;
            }
        }
        if (Math.abs(sum - 1) > 1e-9) throw new IllegalArgumentException("需求概率不守恒");
        return net;
    }

    /**
     * 消耗 k 件库存的边际补回成本：手里有 N 件时完成后续需求的最低代价，减掉用掉 k 件后重新补齐的代价。
     * 只应由调用方用同一份需求算出的两个值相减，不在经验模块里猜物品价格。
     */
    public static double marginalReplenish(double costWithStock, double costAfterUsing) {
        if (!Double.isFinite(costWithStock) || !Double.isFinite(costAfterUsing)) {
            throw new IllegalArgumentException("补齐代价必须有限");
        }
        return costAfterUsing - costWithStock;
    }
}
