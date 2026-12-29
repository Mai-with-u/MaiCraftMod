// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.travel.modes;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;

import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.navigation.PhysicalObstacleSnapshot;
import org.maiwithu.maicraft.behavior.travel.planning.TravelPlanner;
import org.maiwithu.maicraft.behavior.travel.spi.PortalFace;

/** 走到门后与借门去远处是两趟不同的行程。 */
class PortalModeTest {
    private static final BlockPos FROM = new BlockPos(6, 64, 3);
    private static final BlockPos NEAR = new BlockPos(6, 64, 13);
    private static final BlockPos FAR = new BlockPos(54, 64, 13);

    private PortalFace door(double scale, String dimension, double x) {
        return new PortalFace(1, new AABB(4.5, 64, 7.999, 8.5, 67, 8.001),
                new Vec3(6.5, 64, 8), new Vec3(0, 0, -1), dimension, new Vec3(x, 64, 8),
                new Vec3(0, 0, 1), scale, true);
    }

    @Test void 空气里的门面挡住来回的步行但不拦旁边的路() {
        var face = door(0.5, "elsewhere", 54.5);
        var view = new PhysicalObstacleSnapshot(face.obstacles(), 0, 0, "test");
        Vec3 from = Vec3.atBottomCenterOf(FROM), to = Vec3.atBottomCenterOf(NEAR);
        assertFalse(view.clearSegment(from, to, .6, 1.8));
        assertFalse(view.clearSegment(to, from, .6, 1.8));
        assertTrue(view.clearSegment(from.add(3, 0, 0), to.add(3, 0, 0), .6, 1.8));
    }

    @Test void 出口够近才借道_只走路时仍不穿门() {
        var offer = PortalMode.offer(door(1, "here", 54.5), FROM, "here").orElseThrow();
        assertInstanceOf(TravelPlanner.Plan.Walk.class,
                TravelPlanner.choose(null, FROM, NEAR, false, false, List.of(offer), List.of(), Set.of()));
        assertInstanceOf(TravelPlanner.Plan.Ride.class,
                TravelPlanner.choose(null, FROM, FAR, false, false, List.of(offer), List.of(), Set.of()));
        assertInstanceOf(TravelPlanner.Plan.Walk.class,
                TravelPlanner.choose("walk", FROM, FAR, false, false, List.of(offer), List.of(), Set.of()));
        var near = PortalMode.offer(door(1, "here", 32.5), FROM, "here").orElseThrow();
        assertInstanceOf(TravelPlanner.Plan.Ride.class, TravelPlanner.choose(null, FROM, new BlockPos(32, 64, 10),
                false, false, List.of(near), List.of(), Set.of()));
    }

    @Test void 站到入口背后不算到达_出口要看实际方向() {
        var face = door(1, "here", 54.5);
        assertFalse(ThroughPortal.atExit(face, new Vec3(6.5, 64, 8.2)));
        assertFalse(ThroughPortal.atExit(face, new Vec3(54.5, 64, 7.5)));
        assertTrue(ThroughPortal.atExit(face, new Vec3(54.5, 64, 8.2)));
    }

    @Test void 斜门两边留有通道_不能把整个包围盒当墙() {
        var face = new PortalFace(1, new AABB(0, 64, 0, 10, 67, 10),
                new Vec3(5, 64, 5), new Vec3(1, 0, -1).normalize(), "here", new Vec3(55, 64, 5),
                new Vec3(1, 0, 0), 1, true);
        var view = new PhysicalObstacleSnapshot(face.obstacles(), 0, 0, "test");
        assertFalse(view.clearSegment(new Vec3(3, 64, 7), new Vec3(7, 64, 3), .6, 1.8));
        assertTrue(view.clearSegment(new Vec3(1, 64, 8), new Vec3(5, 64, 8), .6, 1.8));
    }

    @Test void 目的维度倍率或门面方向不对时不选() {
        for (double scale : new double[]{0.5, 1.001, 2}) {
            assertTrue(PortalMode.offer(door(scale, "here", 54.5), FROM, "here").isEmpty());
        }
        assertTrue(PortalMode.offer(door(1, "elsewhere", 54.5), FROM, "here").isEmpty());
        assertTrue(PortalMode.offer(door(1, "here", 54.5), NEAR, "here").isEmpty());
    }
}
