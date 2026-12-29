// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.travel.modes;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;

import org.maiwithu.maicraft.behavior.travel.spi.NetherPortalSight.Opening;

/** 沉浸式门要穿过门面。门前对正后保持进门方向，不能在门格边缘站住或掉头。 */
record PortalCrossing(BlockPos entrance, Direction forward) {
    static PortalCrossing toward(BlockPos cell, Direction.Axis normal, Vec3 from) {
        boolean positive = from.get(normal) < cell.get(normal) + 0.5;
        return new PortalCrossing(cell, Direction.fromAxisAndDirection(normal,
                positive ? Direction.AxisDirection.POSITIVE : Direction.AxisDirection.NEGATIVE));
    }

    Vec3 front(double y) {
        return Vec3.atCenterOf(entrance.relative(forward.getOpposite())).with(Direction.Axis.Y, y);
    }

    /** 从落点所在的一侧离开。两侧地面一样近时也不能穿回去。 */
    boolean sameSide(BlockPos candidate) {
        Direction.Axis axis = forward.getAxis();
        return (candidate.get(axis) - entrance.get(axis)) * forward.getAxisDirection().getStep() < 0;
    }

    Vec3 beyond() {
        return Vec3.atCenterOf(entrance.relative(forward));
    }

    /** 下界门只连主世界与下界，其他目的地和还在生成的门不能冒充。 */
    static List<Opening> usable(List<Opening> seen, String from) {
        if (!DimensionRoute.OVERWORLD.equals(from) && !DimensionRoute.NETHER.equals(from)) return List.of();
        String target = DimensionRoute.OVERWORLD.equals(from) ? DimensionRoute.NETHER : DimensionRoute.OVERWORLD;
        return seen.stream().filter(door -> target.equals(door.destination())).distinct().toList();
    }

    /** 提示框的两个对角必须恰好圈住这次点火的门洞。 */
    static boolean generating(NetherPortalFrame frame, List<Opening> seen) {
        var corners = Set.of(frame.origin(), frame.cell(frame.width() - 1, frame.height() - 1));
        return seen.stream().anyMatch(door -> door.generating() && door.cells().equals(corners));
    }

    /** 同一轮的原版门与沉浸式门一起按入口距离比较，沿用行程的实测选门。 */
    static PortalFinder.Round merge(PortalFinder.Round vanilla, List<Opening> seen, BlockPos feet,
            int distance, Set<Long> tried) {
        if (seen.isEmpty()) return vanilla;
        List<PortalFinder.Entrance> entrances = new ArrayList<>(vanilla.entrances());
        for (Opening door : seen) {
            Set<Long> cells = new HashSet<>();
            door.cells().forEach(cell -> cells.add(cell.asLong()));
            for (BlockPos bottom : PortalFinder.entranceColumns(cells, tried, feet)) {
                if (bottom.distSqr(feet) <= (double) distance * distance) {
                    entrances.add(new PortalFinder.Entrance(bottom, cells));
                }
            }
        }
        entrances.sort(Comparator.comparingDouble(e -> e.cell().distSqr(feet)));
        return new PortalFinder.Round(List.copyOf(entrances), vanilla.complete());
    }
}
