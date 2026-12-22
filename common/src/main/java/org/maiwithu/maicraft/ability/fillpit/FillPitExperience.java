// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.fillpit;

import java.util.Comparator;
import java.util.List;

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
import org.maiwithu.maicraft.behavior.perception.CampPits;

/** 填坑经历：只计真正往坑里放方块的推进刻，按坑位规模与预计耗时在同批坑之间排序。 */
final class FillPitExperience {
    private static final ShadowRanking.Goal GOAL =
            new ShadowRanking.Goal(ResourcePrices.timeOnly(), 0, 0, 0, 0, .9, 0);

    private final AttemptCollector attempts;
    private final AttemptRun run;

    FillPitExperience(AttemptCollector attempts) {
        this.attempts = attempts;
        this.run = new AttemptRun(attempts);
    }

    boolean active() {
        return run.active();
    }

    long now() {
        return attempts.history().now();
    }

    List<CampPits.Pit> order(List<CampPits.Pit> pits, String dimension, long asOf) {
        if (!attempts.mode().applies() || asOf < 0 || attempts.history().size() == 0 || pits.size() < 2) {
            return pits;
        }
        Comparator<CampPits.Pit> byScore = Comparator.comparingDouble(pit -> score(pit, dimension, asOf));
        if (pits.stream().anyMatch(pit -> Double.isNaN(score(pit, dimension, asOf)))) return pits;
        return pits.stream().sorted(byScore).toList();
    }

    void begin(CampPits.Pit pit, String dimension, long gameTick) {
        if (pit == null) return;
        run.begin(key(pit, dimension), raw(pit), gameTick);
        run.markUnobserved(CostPart.HP, CostPart.HUNGER, CostPart.WEAR, CostPart.ITEMS);
    }

    void advance(long gameTick) {
        run.advance(gameTick);
    }

    void finish(AttemptEnd end, String why) {
        run.finishNow(end, why);
    }

    private double score(CampPits.Pit pit, String dimension, long asOf) {
        double raw = raw(pit);
        var prior = List.of(new AttemptAtom(1, CostAmount.time(raw), AttemptEnd.DONE));
        CostView view = attempts.predict(key(pit, dimension), raw, prior, asOf);
        return ShadowRanking.scored(view, GOAL);
    }

    private static AttemptKey key(CampPits.Pit pit, String dimension) {
        String area = pit.center().getX() + "/" + pit.center().getY() + "/" + pit.center().getZ();
        return new AttemptKey(dimension == null || dimension.isBlank() ? "unknown" : dimension,
                "fillpit", "fill", "hand", area);
    }

    private static double raw(CampPits.Pit pit) {
        return Math.max(1, pit.fillCells().size());
    }
}
