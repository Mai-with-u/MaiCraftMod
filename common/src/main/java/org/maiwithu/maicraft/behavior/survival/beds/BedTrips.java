// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.survival.beds;

import java.util.ArrayDeque;
import java.util.Deque;

import net.minecraft.core.BlockPos;

import org.maiwithu.maicraft.kernel.goal.WorldPosition;

/** 从工地走到床边又回到工地的实绩。每个角色在本次进世界后单独记，换床或换站位都重新估。 */
public final class BedTrips {
    private static final double HALF_LIFE_TICKS = 24_000;
    private final Deque<Trip> trips = new ArrayDeque<>();

    /** 只收已经走完的去程与回程。睡着等别人、醒后等同步都不在里面。 */
    private record Trip(WorldPosition from, BlockPos bed, long tick, int walking) {}

    public void completed(WorldPosition from, BlockPos bed, long tick, int walking) {
        if (from == null || bed == null || walking <= 0) return;
        trips.addLast(new Trip(from, bed.immutable(), tick, walking));
        if (trips.size() > 64) trips.removeFirst();
    }

    /** 给直线估算也留一份权重。路线改过后，旧的绕路经历会逐渐淡掉。 */
    public RestCosts estimate(WorldPosition from, BedCandidate bed, long tick) {
        RestCosts direct = RestCosts.direct(bed);
        double ticks = direct.roundTripTicks();
        double weight = 1;
        for (Trip trip : trips) {
            if (!trip.from.equals(from) || !trip.bed.equals(bed.cell()) || tick < trip.tick) continue;
            double share = Math.pow(.5, (tick - trip.tick) / HALF_LIFE_TICKS);
            ticks += share * trip.walking;
            weight += share;
        }
        return weight == 1 ? direct : new RestCosts(ticks / weight, true);
    }
}
