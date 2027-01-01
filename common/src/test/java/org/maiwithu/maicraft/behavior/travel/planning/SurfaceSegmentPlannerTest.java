// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.travel.planning;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.navigation.calc.NavGoal;
import org.maiwithu.maicraft.behavior.travel.TravelFakes.FakeWorld;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;

/** 长途出行的地表分段：远了才截小段、落点取那一列地表、接连走不通就不再分段。 */
class SurfaceSegmentPlannerTest {

    private final FakeWorld world = new FakeWorld();

    /** 目的地摆在角色北边远处（z 越小越北），高度已核实。 */
    private TravelDestination farDestination() {
        return TravelDestination.confirmed(WorldPosition.here(0, 64, -500), 2);
    }

    @Test
    void farDestinationSplitsASegmentTowardTheDestinationColumn() {
        // 几百格外才分段：落点在朝目的地方向 48 格的那一列，地表高度取那一列读到的。
        world.surface = 65;
        WorldPosition here = WorldPosition.here(0, 64, 0);
        NavGoal segment = SurfaceSegmentPlanner.nextSegment(world, farDestination(), here, 0);

        assertTrue(segment != null, "远了要给出地表小段");
        assertEquals(0, segment.center().getX(), "落点在朝目的地的那条线上");
        assertEquals(-48, segment.center().getZ(), "每段往目的地方向走 48 格");
        assertEquals(65, segment.center().getY(), "落在那一列的地表上");
    }

    @Test
    void nearbyDestinationNeedsNoSplit() {
        // 96 格以内不分段：直接按目的地走，不给中间落点。
        world.surface = 65;
        assertNull(SurfaceSegmentPlanner.nextSegment(world, farDestination(), WorldPosition.here(0, 64, -410), 0));
    }

    @Test
    void unreadableSurfaceColumnGivesNoSegment() {
        // 那一列没加载、读不到地表：给不出小段，调用方按目的地直接走。
        assertNull(SurfaceSegmentPlanner.nextSegment(world, farDestination(), WorldPosition.here(0, 64, 0), 0));
    }

    @Test
    void legsThatKeepFailingStopSplitting() {
        // 接连走不通满上限就不再分段：读得到地表也不再给出小段。
        world.surface = 65;
        assertNull(SurfaceSegmentPlanner.nextSegment(world, farDestination(), WorldPosition.here(0, 64, 0),
                SurfaceSegmentPlanner.GIVE_UP_AFTER));
    }
}
