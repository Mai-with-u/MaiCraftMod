// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation.baritone;
import org.maiwithu.maicraft.behavior.navigation.NavigationObstacles;

import baritone.Baritone;
import baritone.api.IBaritone;
import baritone.api.pathing.calc.IPath;
import baritone.api.pathing.goals.Goal;
import baritone.api.pathing.movement.IMovement;
import baritone.api.utils.BetterBlockPos;
import baritone.pathing.movement.movements.MovementDiagonal;
import baritone.pathing.movement.movements.MovementTraverse;
import baritone.utils.pathing.PathBase;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

/**
 * 把地面路径中可直接走过的一串小步合成直线，减少每过一格就重新转向。只处理同高度的普通直走和斜走。
 * 跳跃、台阶等特殊动作保留原安排；直线必须重新检查身体碰撞、地面连续性和保护范围。
 */
public final class GroundPathSmoothing extends PathBase {
    private final IPath source;
    private final List<IMovement> movements;
    private final List<BetterBlockPos> positions;

    private GroundPathSmoothing(IPath source, List<IMovement> movements) {
        this.source = source; this.movements = List.copyOf(movements);
        var positions = new ArrayList<BetterBlockPos>(); positions.add(source.getSrc());
        movements.forEach(m -> positions.add(m.getDest())); this.positions = List.copyOf(positions);
        sanityCheck();
    }

    public static IPath apply(IBaritone baritone, IPath path) {
        var ctx = baritone.getPlayerContext(); var player = ctx.player();
        if (player == null || !player.onGround() || player.isInWater() || player.isPassenger()) return path;
        // 拉直地面折线前必须一并核对当刻硬碰撞实体与移动结构障碍快照，避免把绕开船或装置的路径重新拉穿障碍。
        var corridor = new GroundCorridor(ctx.world(), pos -> ctx.world().isLoaded(pos)
                && ctx.world().getWorldBorder().isWithinBounds(pos), player.getBbWidth(), player.getBbHeight(),
                NavigationProtection.snapshot().noEntryCells(),
                Baritone.obstaclesOf(baritone).capture(ctx.world(), player).all());
        return smooth(baritone, path, corridor, ctx.playerFeet(), player.position());
    }

    static IPath smooth(IBaritone baritone, IPath path, GroundCorridor corridor, BlockPos anchor) {
        return smooth(baritone, path, corridor, anchor, null);
    }

    static IPath smooth(IBaritone baritone, IPath path, GroundCorridor corridor, BlockPos anchor, Vec3 actualStart) {
        var result = new ArrayList<IMovement>(); var original = path.movements();
        int preserveThrough = path.positions().indexOf(anchor);
        // 台阶或跳跃前的最后接近动作保留，避免合并直线后改变起跳位置与操作时机。
        for (int start = 0; start < original.size();) {
            // 观察预算用完就把后面的原路径保留下来，不要求整条路径都能拉直。
            if (corridor.exhausted()) { result.addAll(original.subList(start, original.size())); break; }
            IMovement first = original.get(start); int limit = start;
            while (limit < original.size() && flat(original.get(limit))
                    && first.getSrc().distSqr(original.get(limit).getDest()) <= GroundCorridor.MAX_LENGTH * GroundCorridor.MAX_LENGTH) limit++;
            if (limit < original.size() && !flat(original.get(limit))) limit--;
            int end = start;
            Vec3 a = null, b = null;
            // 踩在坑边格沿时路线起点可能落在邻格支撑上而脚位还在坑口上方：此时第 0 步禁止合并直线，
            // 保留原生第一步先把角色带离坑边；否则合并出的直线段会在同刻按真实脚底坐标复核走廊失败而立刻自毁重算。
            boolean startOffsetFromAnchor = start == 0 && anchor != null && !first.getSrc().equals(anchor);
            if (!startOffsetFromAnchor && start >= preserveThrough && limit > start + 1) {
                a = start == 0 && actualStart != null ? actualStart : corridor.stance(first.getSrc());
                // 先试这段里最远的位置；不通就把尝试距离折半，控制这次检查的次数。
                for (int candidate = limit - 1; candidate > start; candidate = start + (candidate - start) / 2) {
                    b = corridor.stance(original.get(candidate).getDest());
                    if (corridor.clear(a, b)) { end = candidate; break; }
                }
            }
            if (end > start) {
                double cost = 0;
                for (int i = start; i <= end; i++) cost += original.get(i).getCost();
                result.add(new MovementGroundStraight(baritone, first.getSrc(), original.get(end).getDest(), a, b, cost));
            } else result.add(first);
            start = end + 1;
        }
        return result.size() == original.size() ? path : new GroundPathSmoothing(path, result);
    }

    private static boolean flat(IMovement movement) {
        return (movement instanceof MovementTraverse || movement instanceof MovementDiagonal)
                && movement.getSrc().getY() == movement.getDest().getY();
    }

    @Override public List<IMovement> movements() { return movements; }
    @Override public List<BetterBlockPos> positions() { return positions; }
    @Override public Goal getGoal() { return source.getGoal(); }
    @Override public int getNumNodesConsidered() { return source.getNumNodesConsidered(); }
}
