// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.experience;

import java.util.List;

/**
 * 领域候选按时间代价比较的统一入口：只用调用方给出的当前原价作先验，
 * 冷启动、观察档、关闭档与无效时刻返回 NaN 让调用方保留原顺序。
 */
public final class ExperienceScore {
    /** 最差一成按尾部风险加权：撞上慢路或失手的代价不能只靠均值摊平。 */
    private static final double TAIL_ALPHA = .9;
    private static final double TAIL_RISK = .3;

    private ExperienceScore() {}

    public static double timePreference(AttemptCollector attempts, AttemptKey key, double rawTicks, long asOf) {
        return preference(attempts, key, rawTicks, asOf, false);
    }

    /**
     * 同档候选里只有确实有这类读数时才给评分；没有任何匹配读数时返回 NaN，
     * 让调用方保留原顺序，不让旧粗粒度读数或原价先验冒充这类候选的经历。
     */
    public static double knownTimePreference(AttemptCollector attempts, AttemptKey key, double rawTicks, long asOf) {
        return preference(attempts, key, rawTicks, asOf, true);
    }

    private static double preference(AttemptCollector attempts, AttemptKey key, double rawTicks, long asOf,
                                     boolean requireMatch) {
        if (!attempts.mode().applies() || asOf < 0 || attempts.history().size() == 0) return Double.NaN;
        double raw = Math.max(1, rawTicks);
        var prior = List.of(new AttemptAtom(1, CostAmount.time(raw), AttemptEnd.DONE));
        CostView view = attempts.predict(key, raw, prior, asOf);
        if (requireMatch && view.matched() == 0) return Double.NaN;
        // 失手后同一目标还得再做一次：残余代价按这份候选自己的完整原价计，死亡按两次重来的代价计；
        // 不写死一个全局失败罚分，否则快而不可靠的候选会只因花得少占便宜。
        var goal = new ShadowRanking.Goal(ResourcePrices.timeOnly(), raw, raw * 2, 0, 0,
                TAIL_ALPHA, TAIL_RISK);
        return ShadowRanking.scored(view, goal);
    }
}
