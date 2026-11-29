// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation.engine;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import net.minecraft.core.BlockPos;

/**
 * 纯快照算路结果：清楚区分完整到达、目标在快照外或受预算截断的半截可达路径、起点已在目标处、
 * 以及周围封闭或预算耗尽导致的明确不可达失败原因。
 *
 * @param status        算路完成状态
 * @param failureReason 不可达时的明确失败原因；非不可达状态为 {@link FailureReason#NONE}
 * @param start         算路起点脚位
 * @param end           路径终点脚位；无解或已在终点时等于起点
 * @param moves         按执行顺序排列的单步动作原语列表
 * @param totalCost     路径总估价代价
 * @param expandedNodes 本次搜索展开的节点总数
 * @param elapsedNanos  本次算路实际耗时（纳秒）
 * @param crossedWater  整条路线是否涉水
 */
public record NavPlan(
        Status status,
        FailureReason failureReason,
        BlockPos start,
        BlockPos end,
        List<NavMove> moves,
        double totalCost,
        int expandedNodes,
        long elapsedNanos,
        boolean crossedWater) {

    /** 算路状态。 */
    public enum Status {
        /** 已找到直达目标且满足落地或涉水到达条件的完整路径。 */
        COMPLETE,
        /** 目标超出快照半径或搜索达到上限，返回目前向目标推进最优的半截可达路径。 */
        PARTIAL,
        /** 起点本身已经满足目标到达条件，无需移动。 */
        ALREADY_AT_GOAL,
        /** 周围封闭或没有任何可推进的合法步，算路无解。 */
        UNREACHABLE
    }

    /** 不可达时的明确原因分类。 */
    public enum FailureReason {
        /** 非失败状态。 */
        NONE,
        /** 起点坐标不在快照范围内或所在区块尚未加载。 */
        START_OUT_OF_SNAPSHOT,
        /** 周围空间完全封闭且无可用脱困步，穷举连通区域后无法到达目标。 */
        ENCLOSED,
        /** 达到节点展开上限或时间预算上限，且未能找到任何有效推进步。 */
        BUDGET_EXHAUSTED
    }

    public NavPlan {
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(failureReason, "failureReason");
        Objects.requireNonNull(start, "start");
        Objects.requireNonNull(end, "end");
        start = start.immutable();
        end = end.immutable();
        moves = moves == null ? List.of() : List.copyOf(moves);
        if (status == Status.UNREACHABLE && failureReason == FailureReason.NONE) {
            throw new IllegalArgumentException("不可达结果必须给出明确失败原因");
        }
        if (status != Status.UNREACHABLE && failureReason != FailureReason.NONE) {
            throw new IllegalArgumentException("非失败结果不应携带失败原因：" + failureReason);
        }
    }

    public static NavPlan alreadyAtGoal(BlockPos start, long elapsedNanos, boolean inWater) {
        return new NavPlan(Status.ALREADY_AT_GOAL, FailureReason.NONE,
                start, start, List.of(), 0.0, 0, elapsedNanos, inWater);
    }

    public static NavPlan complete(BlockPos start, BlockPos end, List<NavMove> moves, double totalCost,
                                   int expandedNodes, long elapsedNanos, boolean crossedWater) {
        return new NavPlan(Status.COMPLETE, FailureReason.NONE,
                start, end, moves, totalCost, expandedNodes, elapsedNanos, crossedWater);
    }

    public static NavPlan partial(BlockPos start, BlockPos end, List<NavMove> moves, double totalCost,
                                  int expandedNodes, long elapsedNanos, boolean crossedWater) {
        return new NavPlan(Status.PARTIAL, FailureReason.NONE,
                start, end, moves, totalCost, expandedNodes, elapsedNanos, crossedWater);
    }

    public static NavPlan unreachable(FailureReason reason, BlockPos start,
                                      int expandedNodes, long elapsedNanos) {
        return new NavPlan(Status.UNREACHABLE, reason,
                start, start, List.of(), 0.0, expandedNodes, elapsedNanos, false);
    }

    public boolean isComplete() {
        return status == Status.COMPLETE || status == Status.ALREADY_AT_GOAL;
    }

    public boolean isPartial() {
        return status == Status.PARTIAL;
    }

    public boolean isReachable() {
        return status != Status.UNREACHABLE;
    }

    /** 返回从起点依次经过每一步终点的完整脚位坐标序列，供驱动层或调试展示使用。 */
    public List<BlockPos> waypoints() {
        List<BlockPos> points = new ArrayList<>(moves.size() + 1);
        points.add(start);
        for (NavMove move : moves) {
            points.add(move.to());
        }
        return List.copyOf(points);
    }
}
