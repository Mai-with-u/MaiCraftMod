// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.survival.fall;

import net.minecraft.world.level.Level;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;

import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 贴边处境的生产读取：脚下的方块四周哪一边是深落差、身体离边沿多近、动量指没指着它。
 *
 * <p>只读不写：逐个看水平四邻，邻格脚下悬空就算一边崖；边沿距离按身体到那一面的横向距离算。
 * 退回的落点先试背对崖边两格、一格，再试另外两侧；落点要脚下踩得住、不是另一道深落差、
 * 身体放得进去，一个都没有就给 null（四面都是崖的独柱上不退）。
 */
public final class LiveEdgeView implements EdgeProximityNeed.ReadsEdge {

    /** 多深算深落差的判断与需求共用同一常量。 */
    private static final int DROP_SCAN = 6;

    @Override
    public EdgeProximityNeed.Facts read(TickContext context) {
        var player = context.player();
        // 经双端通用世界入口读取，保证纯服务端模式悬崖边沿退避正常检测落差。
        Level level = player == null ? null : player.gameLevel();
        var self = player == null ? null : player.player();
        if (level == null || self == null) {
            return null;
        }
        Vec3 center = self.position();
        BlockPos foot = self.blockPosition();
        double nearestEdge = Double.MAX_VALUE;
        double deepestDrop = 0;
        Vec3 nearestEdgeCenter = null;
        for (Direction direction : new Direction[] {Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST}) {
            BlockPos neighbour = foot.relative(direction);
            int drop = dropBelow(level, neighbour);
            if (drop >= (int) EdgeProximityNeed.DEEP_DROP) {
                Vec3 faceCenter = Vec3.atCenterOf(neighbour)
                        .subtract(new Vec3(direction.getStepX(), 0, direction.getStepZ()).scale(0.5));
                double toEdge = Math.abs(
                        (center.x - faceCenter.x) * direction.getStepX()
                                + (center.z - faceCenter.z) * direction.getStepZ());
                if (toEdge < nearestEdge) {
                    nearestEdge = toEdge;
                    deepestDrop = drop;
                    nearestEdgeCenter = faceCenter;
                }
            }
        }
        if (nearestEdgeCenter == null) {
            return null;
        }
        // 朝边沿的方向只看水平：边沿面中心比脚高半格，带上高度后"往后退两格"只退出一格，落点紧挨着脚下这格。
        Vec3 toward = new Vec3(nearestEdgeCenter.x - center.x, 0, nearestEdgeCenter.z - center.z).normalize();
        return new EdgeProximityNeed.Facts(nearestEdge, deepestDrop, safeSpot(level, foot, toward));
    }

    // 找退回的落点：背对崖边两格、一格，再试左右两侧；脚下踩得住、不是另一道深落差、身体放得进去才算。
    // 就是脚下这一格、或旁边也是深落差的不算：站在一格宽的窄台上没有更稳的地方可退，就不退，
    // 不然每隔几秒插进来"退一步"、退完还贴着边，一直报退不回安全处。
    private static double[] safeSpot(Level level, BlockPos foot, Vec3 toward) {
        Vec3 away = toward.scale(-1.0);
        Vec3 side = new Vec3(-away.z, 0, away.x);
        Vec3[] tries = {away.scale(2.0), away, side, side.scale(-1.0)};
        for (Vec3 offset : tries) {
            BlockPos cell = BlockPos.containing(foot.getX() + 0.5 + offset.x, foot.getY(), foot.getZ() + 0.5 + offset.z);
            if (!cell.equals(foot) && standable(level, cell) && !besideDeepDrop(level, cell)) {
                return new double[] {cell.getX() + 0.5, cell.getY(), cell.getZ() + 0.5};
            }
        }
        return null;
    }

    // 这一格四面里有没有一面是深落差的边外。
    private static boolean besideDeepDrop(Level level, BlockPos cell) {
        for (Direction direction : new Direction[] {Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST}) {
            if (dropBelow(level, cell.relative(direction)) >= (int) EdgeProximityNeed.DEEP_DROP) return true;
        }
        return false;
    }

    // 站得住：脚下那格有碰撞、脚和头两格空着、而且不是深落差的边外。
    // 不转调寻路共用的干地判断：这里要求身体碰撞盒当场放得进去（门、地毯也放不进），且脚下必须一格格碰得着——
    // 半砖、箱子这类能"站"的支撑面按碰撞盒扫不出来；退一步的落点本来就是踩着实体地面挪一格，这是崖边处境自己的事实。
    private static boolean standable(Level level, BlockPos cell) {
        if (!level.getBlockState(cell).getCollisionShape(level, cell).isEmpty()) return false;
        if (!level.getBlockState(cell.above()).getCollisionShape(level, cell.above()).isEmpty()) return false;
        return dropBelow(level, cell) == 1;
    }

    /** 从一格往下数多少格是空的；碰到能站的方块就停。 */
    private static int dropBelow(Level level, BlockPos cell) {
        int depth = 0;
        BlockPos cursor = cell;
        while (depth < DROP_SCAN) {
            cursor = cursor.below();
            depth++;
            if (!level.getBlockState(cursor).getCollisionShape(level, cursor).isEmpty()) {
                return depth;
            }
        }
        return DROP_SCAN;
    }
}
