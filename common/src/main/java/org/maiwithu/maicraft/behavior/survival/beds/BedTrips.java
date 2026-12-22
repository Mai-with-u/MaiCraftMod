// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.survival.beds;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;

import net.minecraft.core.BlockPos;

import org.maiwithu.maicraft.kernel.goal.WorldPosition;

/** 从工地走到床边又回到工地的实绩。每个角色按世界单独记，换床或换站位都重新估。 */
public final class BedTrips {
    private static final double HALF_LIFE_TICKS = 24_000;
    private final Runnable changed;
    private final Deque<Trip> trips = new ArrayDeque<>();

    /** 只收已经走完的去程与回程。睡着等别人、醒后等同步都不在里面。 */
    public record Trip(WorldPosition from, int x, int y, int z, long tick, int walking) {
        boolean matches(WorldPosition site, BlockPos bed) {
            return from.equals(site) && x == bed.getX() && y == bed.getY() && z == bed.getZ();
        }
    }

    public BedTrips() {
        this(() -> {});
    }

    public BedTrips(Runnable changed) {
        this.changed = changed;
    }

    public List<Trip> snapshot() {
        return List.copyOf(trips);
    }

    /** 按实际回到工地的先后恢复，重进世界不会把一趟路又算一遍。 */
    public void restore(List<Trip> readings) {
        trips.clear();
        readings.forEach(this::remember);
    }

    private void remember(Trip trip) {
        trips.addLast(trip);
        if (trips.size() > 64) trips.removeFirst();
    }

    public void completed(WorldPosition from, BlockPos bed, long tick, int walking) {
        if (from == null || bed == null || tick < 0 || walking <= 0) return;
        // 回档后已走完的新一趟可以入账，晚于此刻的往返不再属于这条路。
        trips.removeIf(trip -> trip.tick > tick);
        remember(new Trip(from, bed.getX(), bed.getY(), bed.getZ(), tick, walking));
        changed.run();
    }

    /** 给直线估算也留一份权重。路线改过后，旧的绕路经历会逐渐淡掉。 */
    public RestCosts estimate(WorldPosition from, BedCandidate bed, long tick) {
        RestCosts direct = RestCosts.direct(bed);
        double ticks = direct.roundTripTicks();
        double weight = 1;
        for (Trip trip : trips) {
            if (!trip.matches(from, bed.cell()) || tick < trip.tick) continue;
            double share = Math.pow(.5, (tick - trip.tick) / HALF_LIFE_TICKS);
            ticks += share * trip.walking;
            weight += share;
        }
        return weight == 1 ? direct : new RestCosts(ticks / weight, true);
    }
}
