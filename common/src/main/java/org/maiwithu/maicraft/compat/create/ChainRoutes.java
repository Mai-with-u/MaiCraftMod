// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.create;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

/**
 * 锁链网络的贪心走法（纯函数）：每到一台只挑那头确实更接近目的地的连接，几条都更近时挑方向最贴合目的地的，
 * 走过的（这台，那条）整趟不回头；一条可挑的都没有就是尽头，这台就是这一趟的下索台。
 * 真人也不背图，绕网找路不如下来走；实机暴露贪心总死在半路的网形再收紧。
 */
final class ChainRoutes {

    /** 走法里的一步：从哪台出发、沿哪条连接（相对位）到下一台。 */
    record Hop(BlockPos from, BlockPos connection) {}

    /** 一次贪心走法：逐台的每一步与最后下索的那台传动轮。 */
    record Route(List<Hop> hops, BlockPos endpoint) {}

    private ChainRoutes() {}

    /**
     * 岔路选择：没走过的连接里，挑那头比这台更接近目的地的（每步都更近），几条都更近时挑方向最贴合目的地的，
     * 一样贴合挑那头更近的；一条都没有就是尽头，给空。
     */
    static Optional<BlockPos> nextBranch(BlockPos here, Set<BlockPos> links, BlockPos destination, Set<Hop> traversed) {
        Vec3 toward = Vec3.atCenterOf(destination).subtract(Vec3.atCenterOf(here));
        Optional<BlockPos> best = Optional.empty();
        double bestAlignment = 0.0;
        double bestDistance = Double.MAX_VALUE;
        for (BlockPos link : links) {
            if (traversed.contains(new Hop(here, link))) continue;
            // 每步都要更接近目的地：那头不比这台近的连接不挑。
            double distance = here.offset(link).distSqr(destination);
            if (distance >= here.distSqr(destination)) continue;
            double alignment = alignment(Vec3.atLowerCornerOf(link), toward);
            if (best.isEmpty() || alignment > bestAlignment + 1.0e-9
                    || (Math.abs(alignment - bestAlignment) <= 1.0e-9 && distance < bestDistance)) {
                best = Optional.of(link);
                bestAlignment = alignment;
                bestDistance = distance;
            }
        }
        return best;
    }

    /**
     * 从一台开始贪心走到尽头：每步把（这台，那条）记进走过的集合，直到没有可挑的连接；
     * 某台的连接读不到（区块没加载）按尽头收场，走到的这台就是下索台。
     */
    static Route walk(BlockPos start, Function<BlockPos, Set<BlockPos>> linksOf, BlockPos destination) {
        List<Hop> hops = new ArrayList<>();
        Set<Hop> traversed = new HashSet<>();
        BlockPos current = start.immutable();
        while (true) {
            Set<BlockPos> links = linksOf.apply(current);
            Optional<BlockPos> next = links == null || links.isEmpty()
                    ? Optional.empty() : nextBranch(current, links, destination, traversed);
            if (next.isEmpty()) return new Route(List.copyOf(hops), current);
            Hop step = new Hop(current, next.get());
            hops.add(step);
            traversed.add(step);
            current = current.offset(next.get());
        }
    }

    /**
     * 从挂上的一段连线出发：线往哪头送不由我们定（看转速方向），按离目的地更近的那头接着贪心；
     * 两头都不如挂点近时（目的地就在线的下方附近），更近的那头就是下索台。
     */
    static Route walkFromSegment(BlockPos firstEnd, BlockPos secondEnd,
            Function<BlockPos, Set<BlockPos>> linksOf, BlockPos destination) {
        BlockPos start = firstEnd.distSqr(destination) <= secondEnd.distSqr(destination) ? firstEnd : secondEnd;
        return walk(start, linksOf, destination);
    }

    // 方向贴合度：两条单位向量的点积，1 同向、0 垂直；任一条是零向量时按垂直算。
    private static double alignment(Vec3 line, Vec3 toward) {
        if (line.lengthSqr() < 1.0e-8 || toward.lengthSqr() < 1.0e-8) return 0.0;
        return line.normalize().dot(toward.normalize());
    }
}
