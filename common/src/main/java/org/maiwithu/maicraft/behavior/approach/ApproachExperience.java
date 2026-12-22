// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.approach;

import java.util.List;

import org.maiwithu.maicraft.behavior.acquire.spi.AcquisitionCost;
import org.maiwithu.maicraft.behavior.experience.AttemptAtom;
import org.maiwithu.maicraft.behavior.experience.AttemptCollector;
import org.maiwithu.maicraft.behavior.experience.AttemptEnd;
import org.maiwithu.maicraft.behavior.experience.AttemptKey;
import org.maiwithu.maicraft.behavior.experience.AttemptRun;
import org.maiwithu.maicraft.behavior.experience.CostAmount;
import org.maiwithu.maicraft.behavior.experience.CostPart;
import org.maiwithu.maicraft.behavior.experience.CostView;
import org.maiwithu.maicraft.behavior.experience.ResourcePrices;
import org.maiwithu.maicraft.behavior.experience.ShadowRanking;

/**
 * 靠近站位的历史观测：每个真实尝试过的站位记一笔走到、到达核对或走不通的确认结果，
 * 排序时只在同一安全档内按预计耗时重排；没有证据或关闭学习时不改原顺序。
 */
final class ApproachExperience {
    private static final ShadowRanking.Goal GOAL =
            new ShadowRanking.Goal(ResourcePrices.timeOnly(), 0, 0, 0, 0, .9, 0);

    private final AttemptCollector attempts;
    private final AttemptRun run;

    ApproachExperience(AttemptCollector attempts) {
        this.attempts = attempts;
        this.run = new AttemptRun(attempts);
    }

    /** 同安全档内某站位的预测评分；没有证据返回 NaN，让站位排序保留原代价顺序。 */
    double preference(ApproachTarget target, StandSpot spot, String dimension, long asOf) {
        if (!attempts.mode().applies() || attempts.history().size() == 0) return Double.NaN;
        double raw = raw(spot);
        var prior = List.of(new AttemptAtom(1, CostAmount.time(raw), AttemptEnd.DONE));
        CostView view = attempts.predict(key(target, spot, dimension), raw, prior, asOf);
        return view.weight() <= 0 ? Double.NaN : ShadowRanking.scored(view, GOAL);
    }

    void begin(ApproachTarget target, StandSpot spot, String dimension, long gameTick) {
        run.begin(key(target, spot, dimension), raw(spot), gameTick);
        run.markUnobserved(CostPart.HP, CostPart.HUNGER, CostPart.WEAR, CostPart.ITEMS);
    }

    void advance(long gameTick) {
        run.advance(gameTick);
    }

    void finish(long gameTick, AttemptEnd end, String why) {
        run.finish(gameTick, end, why);
    }

    void failed(String why) {
        run.finishNow(AttemptEnd.BLOCKED, why);
    }

    void unknown(String why) {
        run.finishNow(AttemptEnd.UNKNOWN, why);
    }

    void cancelled() {
        run.finishNow(AttemptEnd.CANCELLED, "closed");
    }

    static AttemptKey key(ApproachTarget target, StandSpot spot, String dimension) {
        String method = target.kind().name() + (target.face() == null ? "" : "/" + target.face().name());
        String area = spot.feet().getX() + "/" + spot.feet().getY() + "/" + spot.feet().getZ();
        return new AttemptKey(dimension == null || dimension.isBlank() ? "unknown" : dimension,
                "approach", method, "none", area);
    }

    static double raw(StandSpot spot) {
        return Math.max(1, spot.walkCost() * AcquisitionCost.ticksPerBlock());
    }
}
