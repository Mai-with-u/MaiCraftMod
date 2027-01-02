// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.create;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Function;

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
 * 挂点与站位（判断）：网络里的挂点候选——传动轮周身的环或一条连线段都能挂，环看选中薄板上偏出
 * 方块柱的一点、段看连线中点——按离眼睛从近到远逐个试，第一个线下找得到站位的算挂点；站位要站在
 * 挂点的交互距离加一以内、中间没有方块挡住视线（Create 的选中就是拿视线做射线，被方块挡住就选不中）。
 */
final class ChainHangSpots {

    /** 一个挂点：挂哪台的、挂哪条连接（周身的环没有连接）、对准哪里按使用键。 */
    record HangPoint(BlockPos conveyor, BlockPos connection, Vec3 aim) {}

    /** 环上的人挂在传动轮周身，挂索后脚大概在这个高度往下两格：估算隔壁台的落差用。 */
    private static final double RIDE_FEET_BELOW_CONVEYOR = 2.0;

    /**
     * 环瞄准点从传动轮底中心朝参考方向水平偏出的距离：比方块柱的对角半径（约 0.707）远，
     * 又在 Create 选中薄板的水平半宽（1.0）之内——任何偏移方向都出得了方块柱、留在薄板上。
     */
    private static final double RING_AIM_OFFSET = 0.75;
    /** 环瞄准点在传动轮方块底面之上的高度：落在 Create 的选中薄板（方块下半，y 到 y+0.5）里。 */
    private static final double RING_AIM_HEIGHT = 0.25;
    /** 参考方向的水平分量短到这个程度就当站在传动轮正下方抬头：薄板哪边都看得见，取东偏出去。 */
    private static final double REFERENCE_DEAD_ZONE = 1.0e-4;

    private ChainHangSpots() {}

    /**
     * 环挂点的瞄准点：传动轮底中心朝参考方向水平偏出方块柱、落在 Create 选中薄板（以方块底中心为中心、
     * 水平半宽一格、方块下半的一块水平薄板）上的一点。瞄准点落进方块柱时，从站位看它的视线与传动轮
     * 方块的命中几乎共点，Create 逐刻选中要求锁链交点严格比准星命中的方块更近，永远选不中；偏到柱外，
     * 视线打在薄板伸出方块外的边上，选中成立。参考方向取从传动轮指向站位（报价时还没有站位，用角色
     * 眼睛）的水平方向，瞄准点偏向看的人这一侧，视线全程走在方块柱外。
     */
    static Vec3 ringAim(BlockPos conveyor, Vec3 reference) {
        Vec3 center = Vec3.atBottomCenterOf(conveyor);
        Vec3 horizontal = new Vec3(reference.x - center.x, 0, reference.z - center.z);
        Vec3 direction = horizontal.lengthSqr() < REFERENCE_DEAD_ZONE * REFERENCE_DEAD_ZONE
                ? new Vec3(1, 0, 0)
                : horizontal.normalize();
        return center.add(direction.scale(RING_AIM_OFFSET)).add(0, RING_AIM_HEIGHT, 0);
    }

    /**
     * 线下找得到站位的挂点候选，按离眼睛从近到远排：报价挑第一个当挂点，整份编进线索带给一段；
     * 段的走到站位被寻路判走不到时，照这份次序回退到下一个还没试过的挂点重走——站位几何合格
     * 不等于走得过去，河对岸、断崖边的站位走路层到不了，真人也是"走不过去就换下一个挂点"。
     * 最近的不一定是能挂上的——悬在河面上的连线段四周全是水，岸边次近的环却能站，
     * 挑挂点与找站位联动。同一条连线段从两头各记一个候选，瞄准点都是连线中点，
     * 认作同一段只留先出现的那个。环的瞄准点跟着选中的站位偏（站在哪边瞄哪边），段的中点不随站位变。
     */
    static List<HangPoint> standableByDistance(Vec3 eye, Map<BlockPos, Set<BlockPos>> network,
            BiFunction<BlockPos, BlockPos, Optional<CreateChainConveyors.ConnectionGeometry>> geometryOf,
            BlockGetter level, Entity viewer, double reach) {
        List<HangPoint> standable = new ArrayList<>();
        Set<String> segmentsSeen = new HashSet<>();
        for (HangPoint hang : byDistance(eye, network, geometryOf)) {
            if (hang.connection() != null && !segmentsSeen.add(segmentKey(hang))) continue;
            Optional<BlockPos> spot = standSpot(level, viewer, hang, reach);
            if (spot.isEmpty()) continue;
            standable.add(hang.connection() == null
                    ? new HangPoint(hang.conveyor(), null, ringAim(hang.conveyor(), eyeOn(spot.get())))
                    : hang);
        }
        return List.copyOf(standable);
    }

    // 同一条连线段从两头看是两个候选（这台，那条），按两台传动轮的绝对坐标定一个先后认出是同一段。
    private static String segmentKey(HangPoint hang) {
        long from = hang.conveyor().asLong();
        long to = hang.conveyor().offset(hang.connection()).asLong();
        return from < to ? from + "|" + to : to + "|" + from;
    }

    /**
     * 网络里的挂点候选按离眼睛从近到远排：每台周身的环与每条连线段都比一遍，环的瞄准点朝眼睛这一侧偏出
     * 方块柱，段的瞄准点用连线几何的中点（几何没读到的按两台传动轮的中点抬高半格近似）。
     * 排序稳定，一样近时先枚举的在前（环先于它名下的段）。
     */
    static List<HangPoint> byDistance(Vec3 eye, Map<BlockPos, Set<BlockPos>> network,
            BiFunction<BlockPos, BlockPos, Optional<CreateChainConveyors.ConnectionGeometry>> geometryOf) {
        List<HangPoint> candidates = new ArrayList<>();
        for (Map.Entry<BlockPos, Set<BlockPos>> node : network.entrySet()) {
            candidates.add(new HangPoint(node.getKey(), null, ringAim(node.getKey(), eye)));
            for (BlockPos link : node.getValue()) {
                candidates.add(new HangPoint(node.getKey(), link,
                        segmentAim(node.getKey(), node.getKey().offset(link), geometryOf)));
            }
        }
        candidates.sort(Comparator.comparingDouble(hang -> eye.distanceToSqr(hang.aim())));
        return candidates;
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
     * 走到站位阶段拿着已经定下的瞄准点找（挂上哪一点就找看得见那一点的站位），与按完键 Create
     * 逐刻选中判的是同一个点。
     */
    static Optional<BlockPos> standSpot(BlockGetter level, Entity viewer, Vec3 aim, double reach) {
        return standSpot(level, viewer, feet -> aim, aim, reach);
    }

    /**
     * 挑挂点时的站位搜索：环的瞄准点随候选站位偏（站在哪边瞄准点就偏哪边，视线全程在方块柱外），
     * 段的瞄准点固定。够得着与看得见两道检查都用那个候选站位自己的瞄准点，与选中后按使用键时
     * Create 逐刻选中看的是同一个点。
     */
    static Optional<BlockPos> standSpot(BlockGetter level, Entity viewer, HangPoint hang, double reach) {
        return standSpot(level, viewer,
                hang.connection() == null ? feet -> ringAim(hang.conveyor(), eyeOn(feet)) : feet -> hang.aim(),
                hang.connection() == null ? Vec3.atBottomCenterOf(hang.conveyor()) : hang.aim(),
                reach);
    }

    // 站位扫描的公共实现：每个候选脚位按 aimFor 算它自己的瞄准点，够得着、看得见一起判；center 定扫描中心。
    private static Optional<BlockPos> standSpot(BlockGetter level, Entity viewer,
            Function<BlockPos, Vec3> aimFor, Vec3 center, double reach) {
        return SpotScan.nearest(BlockPos.containing(center), 3, 6,
                feet -> {
                    Vec3 aim = aimFor.apply(feet);
                    return feet.getY() <= Math.floor(aim.y) + 1 && BlockPassability.isDryStandable(level, feet)
                            && withinReach(eyeOn(feet), aim, reach) && sightClear(level, viewer, eyeOn(feet), aim);
                },
                feet -> eyeOn(feet).distanceToSqr(aimFor.apply(feet)));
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
}
