// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.travel.modes;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import net.minecraft.core.BlockPos;

import org.maiwithu.maicraft.behavior.experience.ActionAttempt;
import org.maiwithu.maicraft.behavior.experience.AttemptCollector;
import org.maiwithu.maicraft.behavior.experience.AttemptEnd;
import org.maiwithu.maicraft.behavior.experience.AttemptKey;
import org.maiwithu.maicraft.behavior.experience.AttemptRun;
import org.maiwithu.maicraft.behavior.experience.ExperienceScore;
import org.maiwithu.maicraft.behavior.navigation.TerrainPermit;
import org.maiwithu.maicraft.behavior.travel.planning.TravelPlanner;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;

/** 一次走近、穿过和离开活门的经历。只比较本轮找到的入口，不拿历史记录找门。 */
final class PortalExperience {
    private final AttemptCollector attempts;
    private final AttemptRun run;
    private final DimensionTravelTask.Journey journey;

    PortalExperience(AttemptCollector attempts, DimensionTravelTask.Journey journey) {
        this.attempts = attempts;
        this.journey = journey;
        this.run = new AttemptRun(attempts);
    }

    private AttemptKey key(String from, BlockPos cell) {
        return new AttemptKey(from, "portal/" + journey.targetDimension(), cell.toShortString(),
                TerrainPermit.of(journey.permissions()).toString(), "");
    }

    private long raw(String from, BlockPos feet, BlockPos cell) {
        // 下界门需要站在门里等，末地门碰到就过。这里只估到过门，不把目的地那一程混进实测。
        return TravelPlanner.walkTicks(feet, cell) + (DimensionRoute.NETHER.equals(from)
                || DimensionRoute.NETHER.equals(journey.targetDimension()) ? 80 : 1);
    }

    PortalFinder.Entrance choose(String from, BlockPos feet, List<PortalFinder.Entrance> candidates) {
        PortalFinder.Entrance best = candidates.getFirst();
        if (feet == null || candidates.size() == 1 || !attempts.mode().applies()) return best;
        long now = attempts.now();
        Map<AttemptKey, ActionAttempt> known = new HashMap<>();
        for (ActionAttempt row : attempts.history().snapshot()) {
            if (row.completedTick() <= now && row.attributable() && row.resolved()
                    && row.key().dimension().equals(from) && row.key().task().equals("portal/" + journey.targetDimension())) {
                known.merge(row.key(), row, (a, b) -> a.completedTick() > b.completedTick() ? a : b);
            }
        }
        if (known.isEmpty()) return best;
        double least = Double.POSITIVE_INFINITY;
        boolean matched = false;
        Set<BlockPos> seen = new HashSet<>();
        for (PortalFinder.Entrance candidate : candidates) {
            BlockPos cell = candidate.cell();
            // 同一扇门可能命中好几格，每列底部只报价一次。
            if (!seen.add(cell)) continue;
            AttemptKey key = key(from, cell);
            ActionAttempt row = known.get(key);
            long raw = raw(from, feet, cell);
            double paid = row == null ? Double.NaN : ExperienceScore.knownTimePreference(attempts, key, raw, now);
            boolean learned = Double.isFinite(paid);
            matched |= learned;
            double total = (learned ? paid : raw) + onward(from, cell, learned ? row : null);
            if (total < least) {
                best = candidate;
                least = total;
            }
        }
        return matched ? best : candidates.getFirst();
    }

    private long onward(String from, BlockPos cell, ActionAttempt last) {
        if (journey.destination() == null) return 0;
        WorldPosition target = journey.destination().position();
        WorldPosition landing = last != null && last.end() == AttemptEnd.DONE ? last.anchor() : null;
        if (landing == null) landing = DimensionScale.expectedSpot(from, cell, journey.targetDimension());
        // 没写维度的目的地沿用这次行程的目标维度。末地各入口落在同一平台，不因缺一条读数少算后程。
        if (landing == null || !journey.targetDimension().equals(landing.dimension())
                || target.dimension() != null && !target.dimension().equals(landing.dimension())
                || DimensionRoute.END.equals(journey.targetDimension())) return 0;
        // 换算只知道水平位置，未知高度不收爬升费。
        double distance = Math.hypot((double) target.x() - landing.x(), (double) target.z() - landing.z());
        return Math.round(Math.max(0, distance - journey.destination().radius()) / TravelPlanner.walkBlocks(1));
    }

    void advance(String from, BlockPos feet, BlockPos cell, long tick) {
        if (!attempts.enabled() || cell == null) return;
        if (!run.active() && feet != null && from != null) run.begin(key(from, cell), raw(from, feet, cell), tick);
        run.advance(tick);
    }

    void finish(AttemptEnd end, String why, BlockPos landing) {
        if (landing != null && end == AttemptEnd.DONE) {
            run.anchor(new WorldPosition(landing.getX(), landing.getY(), landing.getZ(), journey.targetDimension()));
        }
        run.finishNow(end, why);
    }
}
