// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.travel.modes;

import java.util.List;
import java.util.Set;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;

import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.travel.spi.NetherPortalSight.Opening;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 现成门的两面只算一次，去错地方的门和还在生成的门不能走。 */
class PortalCrossingTest {
    @Test
    void existingDoorIsAvailableBeforeBlockScanFinishes() {
        BlockPos bottom = new BlockPos(6, 65, 8);
        var cells = Set.of(bottom, bottom.above(), bottom.east(), bottom.east().above());
        var door = new Opening(cells, Direction.Axis.Z, DimensionRoute.NETHER);
        var back = new Opening(cells, Direction.Axis.Z, DimensionRoute.OVERWORLD);
        var loading = new Opening(cells, null, null);
        var seen = List.of(door, door, back, loading);
        var from = bottom.north();
        var usable = PortalCrossing.usable(seen, DimensionRoute.OVERWORLD);
        assertEquals(List.of(door), usable);
        assertEquals(List.of(back), PortalCrossing.usable(seen, DimensionRoute.NETHER));
        var scanning = new PortalFinder.Round(List.of(), false);
        var found = PortalCrossing.merge(scanning, usable, from, 128, Set.of());
        assertEquals(2, found.entrances().size());
        assertEquals(bottom, found.entrances().getFirst().cell());
        assertFalse(found.complete());
        assertTrue(PortalCrossing.merge(scanning, usable, from, 1, Set.of(bottom.asLong())).entrances().isEmpty());
        assertEquals(bottom.east(), PortalCrossing.merge(scanning, usable, from, 128, Set.of(bottom.asLong()))
                .entrances().getFirst().cell());
    }

    @Test
    void onlyThisFrameCanConfirmIgnition() {
        BlockPos bottom = new BlockPos(7, 65, 8);
        var frame = new NetherPortalFrame(bottom, Direction.Axis.Z, 2, 3);
        var adjacent = new NetherPortalFrame(bottom.east(), Direction.Axis.Z, 2, 3);
        var loading = new Opening(Set.of(bottom, frame.cell(1, 2)), null, null);
        assertTrue(PortalCrossing.generating(frame, List.of(loading)));
        assertFalse(PortalCrossing.generating(adjacent, List.of(loading)));
        assertFalse(PortalCrossing.generating(frame, List.of()));
        assertTrue(PortalCrossing.usable(List.of(loading), DimensionRoute.OVERWORLD).isEmpty());
    }

    @Test
    void stepThroughGoesPastThePlaneFromEitherSide() {
        BlockPos door = new BlockPos(-6, 65, -8);
        for (Direction forward : Direction.Plane.HORIZONTAL) {
            Vec3 front = Vec3.atCenterOf(door.relative(forward.getOpposite()));
            var crossing = PortalCrossing.toward(door, forward.getAxis(), front);
            assertEquals(front, crossing.front(front.y));
            assertTrue(crossing.sameSide(door.relative(forward.getOpposite())));
            assertFalse(crossing.sameSide(door.relative(forward)));
            assertFalse(crossing.sameSide(door));
            assertEquals(Vec3.atCenterOf(door.relative(forward)), crossing.beyond());
        }
    }
}
