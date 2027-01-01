// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.create;

import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiFunction;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import org.maiwithu.maicraft.behavior.navigation.util.BlockPassability;
import org.maiwithu.maicraft.behavior.navigation.util.SpotScan;

/**
 * 挂点与站位（判断）：网络里离角色最近的锁链段是挂点——传动轮周身的环或一条连线段都能挂，
 * 环看传动轮本体、段看连线中点；站位要站在挂点的交互距离加一以内、中间没有方块挡住视线
 * （Create 的选中就是拿视线做射线，被方块挡住就选不中）。
 */
final class ChainHangSpots {

    /** 一个挂点：挂哪台的、挂哪条连接（周身的环没有连接）、对准哪里按使用键。 */
    record HangPoint(BlockPos conveyor, BlockPos connection, Vec3 aim) {}

    /** 环上的人挂在传动轮周身，挂索后脚大概在这个高度往下两格：估算隔壁台的落差用。 */
    private static final double RIDE_FEET_BELOW_CONVEYOR = 2.0;

    private ChainHangSpots() {}

    /**
     * 网络里离眼睛最近的挂点：每台周身的环与每条连线段都比一遍，段的瞄准点用连线几何的中点
     * （几何没读到的按两台传动轮的中点抬高半格近似）；一样近时先扫到的算数。
     */
    static Optional<HangPoint> nearest(Vec3 eye, Map<BlockPos, Set<BlockPos>> network,
            BiFunction<BlockPos, BlockPos, Optional<CreateChainConveyors.ConnectionGeometry>> geometryOf) {
        HangPoint best = null;
        for (Map.Entry<BlockPos, Set<BlockPos>> node : network.entrySet()) {
            best = closer(eye, best, new HangPoint(node.getKey(), null,
                    Vec3.atBottomCenterOf(node.getKey()).add(0, 0.25, 0)));
            for (BlockPos link : node.getValue()) {
                best = closer(eye, best, new HangPoint(node.getKey(), link,
                        segmentAim(node.getKey(), node.getKey().offset(link), geometryOf)));
            }
        }
        return Optional.ofNullable(best);
    }

    /** 挂上环之后脚大概在哪儿：台位高度往下两格（人挂在环下沿），估算下索落差用。 */
    static double estimatedFeetY(BlockPos conveyor) {
        return conveyor.getY() - RIDE_FEET_BELOW_CONVEYOR;
    }

    /** 站位够不够得着挂点：眼睛到挂点要在交互距离加一以内（Create 自己的选中也是这么算）。 */
    static boolean withinReach(Vec3 eye, Vec3 aim, double reach) {
        return eye.distanceToSqr(aim) <= reach * reach;
    }

    /**
     * 挂点周围的站位：四周的干站位里，挑眼睛离挂点最近、够得着、视线没被方块挡住的那格；
     * 一格都没有（线下是水、墙挡着）给空。水平三格、竖直往下六格，是真人走到线下抬头挂索的活动范围。
     */
    static Optional<BlockPos> standSpot(BlockGetter level, Entity viewer, Vec3 aim, double reach) {
        return SpotScan.nearest(BlockPos.containing(aim), 3, 6,
                feet -> feet.getY() <= Math.floor(aim.y) + 1 && BlockPassability.isDryStandable(level, feet)
                        && withinReach(eyeOn(feet), aim, reach) && sightClear(level, viewer, eyeOn(feet), aim),
                feet -> eyeOn(feet).distanceToSqr(aim));
    }

    // 站在脚位上时眼睛的位置（站姿眼高约一格半）。
    private static Vec3 eyeOn(BlockPos feet) {
        return Vec3.atBottomCenterOf(feet).add(0, 1.62, 0);
    }

    // 视线没被挡：从眼睛到挂点的射线不在半路撞上方块（撞的点比挂点远不算挡）。
    private static boolean sightClear(BlockGetter level, Entity viewer, Vec3 eye, Vec3 aim) {
        BlockHitResult hit = level.clip(new ClipContext(eye, aim, ClipContext.Block.COLLIDER,
                ClipContext.Fluid.NONE, viewer));
        return hit.getType() == HitResult.Type.MISS
                || hit.getLocation().distanceToSqr(eye) >= eye.distanceToSqr(aim) - 0.01;
    }

    // 连线段的瞄准点：优先用连线几何的起止中点（锁链真实挂的位置），没读到按两台传动轮的中点抬高半格近似。
    private static Vec3 segmentAim(BlockPos from, BlockPos to,
            BiFunction<BlockPos, BlockPos, Optional<CreateChainConveyors.ConnectionGeometry>> geometryOf) {
        return geometryOf.apply(from, to)
                .map(stats -> stats.start().add(stats.end()).scale(0.5))
                .orElseGet(() -> Vec3.atBottomCenterOf(from).add(Vec3.atBottomCenterOf(to)).scale(0.5).add(0, 0.375, 0));
    }

    private static HangPoint closer(Vec3 eye, HangPoint best, HangPoint candidate) {
        if (best == null) return candidate;
        return eye.distanceToSqr(candidate.aim()) < eye.distanceToSqr(best.aim()) ? candidate : best;
    }
}
