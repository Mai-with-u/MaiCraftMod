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
import org.maiwithu.maicraft.behavior.experience.ExperienceScore;
import org.maiwithu.maicraft.behavior.experience.ResourcePrices;
import org.maiwithu.maicraft.behavior.experience.ShadowRanking;
import org.maiwithu.maicraft.behavior.survival.beds.BedCandidate;
import org.maiwithu.maicraft.behavior.survival.beds.RestCosts;
import net.minecraft.core.BlockPos;

/** 夜休往返经历：走向已知床、睡成并回到原位计为一次确认往返；同核对档内按预测耗时选床。 */
final class RestExperience {
    private final AttemptCollector attempts;
    private final AttemptRun run;

    RestExperience(AttemptCollector attempts) {
        this.attempts = attempts;
        this.run = new AttemptRun(attempts);
    }

    double preference(BedCandidate bed, String dimension, long asOf) {
        return preference(bed, dimension, asOf, RestCosts.direct(bed));
    }

    /** 同一张床按当前出发点与路况的完整往返价做先验，起点或绕路经历变了，原价跟着变。 */
    double preference(BedCandidate bed, String dimension, long asOf, RestCosts trip) {
        return ExperienceScore.timePreference(attempts, key(bed, dimension), raw(trip), asOf);
    }

    /** 当前世界运行刻；夜休选床按这个时刻看经历年龄，不拿任务调度刻当存档时间。 */
    long now() {
        return attempts.now();
    }

    void begin(BedCandidate bed, String dimension, long gameTick) {
        if (bed == null) return;
        begin(bed, dimension, gameTick, RestCosts.direct(bed));
    }

    /** 开一次整趟尝试，先验取当前出发点到这张床的完整往返价。 */
    void begin(BedCandidate bed, String dimension, long gameTick, RestCosts trip) {
        if (bed == null) return;
        run.begin(key(bed, dimension), raw(trip), gameTick);
        run.markUnobserved(CostPart.HP, CostPart.HUNGER, CostPart.WEAR, CostPart.ITEMS);
    }

    void begin(BlockPos cell, String dimension, long gameTick) {
        begin(cell, dimension, gameTick, new RestCosts(RestCosts.CARRIED_TICKS, false));
    }

    /** 按床头格开一次整趟尝试；原价由任务按这趟是走到已知床还是就地放床给出。 */
    void begin(BlockPos cell, String dimension, long gameTick, RestCosts trip) {
        if (cell == null) return;
        run.begin(key(cell, dimension), raw(trip), gameTick);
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

    private static double raw(RestCosts trip) {
        return Math.max(1, trip.roundTripTicks());
    }
}
