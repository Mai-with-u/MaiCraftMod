// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.sleep;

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
import org.maiwithu.maicraft.behavior.survival.beds.BedCandidate;
import net.minecraft.core.BlockPos;

/** 夜休往返经历：走向已知床、睡成并回到原位计为一次确认往返；同核对档内按预测耗时选床。 */
final class RestExperience {
    private static final ShadowRanking.Goal GOAL =
            new ShadowRanking.Goal(ResourcePrices.timeOnly(), 0, 0, 0, 0, .9, 0);

    private final AttemptCollector attempts;
    private final AttemptRun run;

    RestExperience(AttemptCollector attempts) {
        this.attempts = attempts;
        this.run = new AttemptRun(attempts);
    }

    double preference(BedCandidate bed, String dimension, long asOf) {
        if (!attempts.mode().applies() || asOf < 0 || attempts.history().size() == 0) return Double.NaN;
        double raw = raw(bed);
        var prior = List.of(new AttemptAtom(1, CostAmount.time(raw), AttemptEnd.DONE));
        CostView view = attempts.predict(key(bed, dimension), raw, prior, asOf);
        return view.weight() <= 0 ? Double.NaN : ShadowRanking.scored(view, GOAL);
    }

    void begin(BedCandidate bed, String dimension, long gameTick) {
        if (bed == null) return;
        run.begin(key(bed, dimension), raw(bed), gameTick);
        run.markUnobserved(CostPart.HP, CostPart.HUNGER, CostPart.WEAR, CostPart.ITEMS);
    }

    void begin(BlockPos cell, String dimension, long gameTick) {
        if (cell == null) return;
        run.begin(key(cell, dimension), 1, gameTick);
        run.markUnobserved(CostPart.HP, CostPart.HUNGER, CostPart.WEAR, CostPart.ITEMS);
    }

    boolean active() {
        return run.active();
    }

    void advance(long gameTick) {
        run.advance(gameTick);
    }

    void finishNow(AttemptEnd end, String why) {
        run.finishNow(end, why);
    }

    private static AttemptKey key(BedCandidate bed, String dimension) {
        return key(bed.cell(), dimension);
    }

    private static AttemptKey key(BlockPos cell, String dimension) {
        String area = cell.getX() + "/" + cell.getY() + "/" + cell.getZ();
        return new AttemptKey(dimension == null || dimension.isBlank() ? "unknown" : dimension,
                "rest", "bed", "hand", area);
    }

    private static double raw(BedCandidate bed) {
        return 1;
    }
}
