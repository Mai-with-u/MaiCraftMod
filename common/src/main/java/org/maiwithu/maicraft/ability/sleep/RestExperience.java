// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.sleep;

import org.maiwithu.maicraft.behavior.experience.AttemptCollector;
import org.maiwithu.maicraft.behavior.experience.AttemptEnd;
import org.maiwithu.maicraft.behavior.experience.AttemptKey;
import org.maiwithu.maicraft.behavior.experience.AttemptRun;
import org.maiwithu.maicraft.behavior.experience.CostPart;
import org.maiwithu.maicraft.behavior.experience.ExperienceScore;
import org.maiwithu.maicraft.behavior.survival.beds.BedCandidate;
import org.maiwithu.maicraft.behavior.survival.beds.RestCosts;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import net.minecraft.core.BlockPos;

/** 夜休往返经历：走向已知床、睡成并回到原位计为一次确认往返；同核对档内按预测耗时选床。 */
final class RestExperience {
    private final AttemptCollector attempts;
    private final AttemptRun run;
    private boolean carried;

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

    /** 放床与收床用睡前工地匹配，不把走向世界里现成的床的经历借给它。 */
    void beginCarried(WorldPosition site, long tick) {
        if (site == null) return;
        run.begin(carriedKey(site), RestCosts.CARRIED_TICKS, tick);
        carried = true;
        run.markUnobserved(CostPart.HP, CostPart.HUNGER, CostPart.WEAR, CostPart.ITEMS);
    }

    boolean carried() {
        return carried && active();
    }

    static RestCosts compare(AttemptCollector attempts, WorldPosition site, long tick, RestCosts trip) {
        if (site == null || tick < 0) return trip;
        double measured = ExperienceScore.knownTimePreference(attempts, carriedKey(site),
                RestCosts.CARRIED_TICKS, tick);
        return Double.isFinite(measured) ? new RestCosts(trip.roundTripTicks(), trip.observed(), measured) : trip;
    }

    RestCosts compare(WorldPosition site, RestCosts trip) {
        return compare(attempts, site, now(), trip);
    }

    private static AttemptKey carriedKey(WorldPosition site) {
        String dimension = site.dimension();
        String method = "carried/" + site.x() + "/" + site.y() + "/" + site.z();
        return new AttemptKey(dimension == null || dimension.isBlank() ? "unknown" : dimension,
                "rest", method, "hand", "");
    }

    boolean active() {
        return run.active();
    }

    void advance(long gameTick) {
        run.advance(gameTick);
    }

    void finishNow(AttemptEnd end, String why) {
        run.finishNow(end, why);
        carried = false;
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
