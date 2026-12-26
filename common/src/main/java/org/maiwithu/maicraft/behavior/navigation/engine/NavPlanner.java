// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation.engine;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

import it.unimi.dsi.fastutil.longs.Long2DoubleOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;
import org.maiwithu.maicraft.behavior.navigation.WalkArrival;
import org.maiwithu.maicraft.behavior.navigation.calc.NavGoal;

/**
 * 纯快照加权 A* 算路器：在只读 {@link NavWorldSnapshot} 上规划满足任意 {@link NavGoal} 目标家族的可行路径。
 *
 * <p>算路全程无状态、可多线程安全复用；到达判断与全仓 {@link WalkArrival#reached} 保持完全一致；
 * 目标超出快照范围或受限于预算时返回推进最优的半截可达路径，周围完全封闭无可推进步时明确报告不可达原因。
 */
final class NavPlanner {

    /** 半截路径评分里对已走路程代价的轻微惩罚系数，避免同等启发值下无谓绕远。 */
    private static final double PARTIAL_G_TIE_BREAKER = 0.05;
    /** 每展开这么多节点检查一次纳秒时钟，避免每次循环高频系统调用。 */
    private static final int CLOCK_CHECK_STRIDE = 64;

    public NavPlanner() {}

    /** 在指定只读快照上执行一次加权 A* 寻路算路。 */
    public NavPlan plan(NavWorldSnapshot snapshot, NavPlanRequest request) {
        Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(request, "request");
        long startedNanos = System.nanoTime();
        BlockPos start = request.start();
        if (!snapshot.isLoaded(start.getX(), start.getY(), start.getZ())) {
            return NavPlan.unreachable(NavPlan.FailureReason.START_OUT_OF_SNAPSHOT, start, 0,
                    System.nanoTime() - startedNanos);
        }

        NavGoal goal = request.target().goal();
        if (reachedAt(snapshot, goal, start, false)) {
            boolean inWater = NavTerrainRules.isInWater(snapshot, start.getX(), start.getY(), start.getZ());
            return NavPlan.alreadyAtGoal(start, System.nanoTime() - startedNanos, inWater);
        }

        SearchState state = new SearchState(snapshot, request, startedNanos);
        return state.run();
    }

    // 与全仓 WalkArrival.reached 保持完全一致的到达口径：根据落脚是否站实与是否涉水统一判断。
    private static boolean reachedAt(NavWorldSnapshot snapshot, NavGoal goal, BlockPos feet, boolean virtualSupport) {
        boolean onGround = NavTerrainRules.isStandingOnGround(snapshot, feet.getX(), feet.getY(), feet.getZ(),
                virtualSupport);
        boolean inWater = NavTerrainRules.isInWater(snapshot, feet.getX(), feet.getY(), feet.getZ());
        return WalkArrival.reached(goal, feet, onGround, inWater);
    }

    /** 单次算路内部运行状态（每次调用独立创建，保证 NavPlanner 线程安全无共享可变字段）。 */
    private static final class SearchState {
        private final NavWorldSnapshot snapshot;
        private final NavPlanRequest request;
        private final NavGoal goal;
        private final BlockPos protectedFloor;
        private final long startedNanos;
        private final long deadlineNanos;
        private final double startH;

        private final OpenHeap open = new OpenHeap();
        private final Long2DoubleOpenHashMap bestG = new Long2DoubleOpenHashMap();
        private final Long2ObjectOpenHashMap<NavMove> incoming = new Long2ObjectOpenHashMap<>();
        private final LongOpenHashSet closed = new LongOpenHashSet();

        private int expandedNodes;
        private boolean touchedUnloadedBoundary;
        private boolean budgetExhausted;
        private long bestPartialKey;
        private double bestPartialScore;

        SearchState(NavWorldSnapshot snapshot, NavPlanRequest request, long startedNanos) {
            this.snapshot = snapshot;
            this.request = request;
            this.goal = request.target().goal();
            this.protectedFloor = goal.standingCell().map(BlockPos::below).orElse(null);
            this.startedNanos = startedNanos;
            this.deadlineNanos = startedNanos + request.timeBudgetMillis() * 1_000_000L;
            this.startH = goal.heuristic(request.start());
            this.bestG.defaultReturnValue(Double.POSITIVE_INFINITY);
            this.bestPartialKey = Long.MIN_VALUE;
            this.bestPartialScore = Double.POSITIVE_INFINITY;
        }

        NavPlan run() {
            BlockPos start = request.start();
            long startKey = start.asLong();
            bestG.put(startKey, 0.0);
            open.push(startKey, request.heuristicWeight() * startH);

            NavMoveGenerator.ExpansionSink sink = new NavMoveGenerator.ExpansionSink() {
                @Override public void accept(NavMove move) {
                    relaxEdge(move);
                }

                @Override public void markUnloadedBoundary() {
                    touchedUnloadedBoundary = true;
                }
            };

            while (!open.isEmpty()) {
                if (expandedNodes >= request.maxExpandedNodes()
                        || (expandedNodes > 0 && (expandedNodes & (CLOCK_CHECK_STRIDE - 1)) == 0
                        && (System.nanoTime() >= deadlineNanos || Thread.currentThread().isInterrupted()))) {
                    budgetExhausted = true;
                    break;
                }
                long currentKey = open.pop();
                if (!closed.add(currentKey)) continue;

                BlockPos currentPos = BlockPos.of(currentKey);
                NavMoveGenerator.ArrivalChanges arrival = arrivalChangesAt(currentKey, currentPos);
                if (currentKey != startKey && reachedAt(snapshot, goal, currentPos, arrival.virtualSupport())) {
                    return buildPlan(NavPlan.Status.COMPLETE, currentKey);
                }
                if (currentKey != startKey) {
                    considerPartialCandidate(currentKey, currentPos, bestG.get(currentKey), arrival.virtualSupport());
                }
                expandedNodes++;
                NavMoveGenerator.expand(snapshot, currentPos, request, protectedFloor, arrival, sink);
            }

            return finishWithoutComplete();
        }

        // 回溯最近两步入边，识别脚下刚垫的临时支撑以及刚被挖空的脚格/头格（支持连续多层挖顶垫高与挖入转垫高）。
        private NavMoveGenerator.ArrivalChanges arrivalChangesAt(long currentKey, BlockPos currentPos) {
            NavMove step1 = incoming.get(currentKey);
            if (step1 == null) return NavMoveGenerator.ArrivalChanges.NONE;
            boolean virtualSupport = step1.placedSupportUnderDestination();
            BlockPos headPos = currentPos.above();
            boolean feetCleared = step1.brokeCell(currentPos);
            boolean headCleared = step1.brokeCell(headPos);
            NavMove step2 = incoming.get(step1.from().asLong());
            if (step2 != null) {
                feetCleared = feetCleared || step2.brokeCell(currentPos);
                headCleared = headCleared || step2.brokeCell(headPos);
            }
            return new NavMoveGenerator.ArrivalChanges(virtualSupport, feetCleared, headCleared);
        }

        private void relaxEdge(NavMove move) {
            long fromKey = move.from().asLong();
            long toKey = move.to().asLong();
            if (closed.contains(toKey)) return;
            // 动物占据的格照常可走，只加挤过动物群的额外代价：绕开一小段就值得绕，绕不开照样穿过。
            double tentativeG = bestG.get(fromKey) + move.cost() + snapshot.squeezablePenalty(move.to());
            if (tentativeG >= bestG.get(toKey)) return;
            bestG.put(toKey, tentativeG);
            incoming.put(toKey, move);
            double h = goal.heuristic(move.to());
            open.push(toKey, tentativeG + request.heuristicWeight() * h);
        }

        // 记录比起点有实质进展的最优中途落脚点，用于目标超出快照半径或持续远离目标时返回半截路。
        private void considerPartialCandidate(long key, BlockPos pos, double g, boolean virtualSupport) {
            boolean onGround = NavTerrainRules.isStandingOnGround(snapshot, pos.getX(), pos.getY(), pos.getZ(),
                    virtualSupport);
            boolean inWater = NavTerrainRules.isInWater(snapshot, pos.getX(), pos.getY(), pos.getZ());
            if (!onGround && !inWater) return;
            double h = goal.heuristic(pos);
            if (!(h < startH - 1.0e-4)) return;
            double score = h + PARTIAL_G_TIE_BREAKER * g;
            if (score < bestPartialScore) {
                bestPartialScore = score;
                bestPartialKey = key;
            }
        }

        private NavPlan finishWithoutComplete() {
            boolean mayReturnPartial = touchedUnloadedBoundary || budgetExhausted || goal instanceof NavGoal.RunAway;
            if (bestPartialKey != Long.MIN_VALUE && mayReturnPartial) {
                return buildPlan(NavPlan.Status.PARTIAL, bestPartialKey);
            }
            NavPlan.FailureReason reason = budgetExhausted
                    ? NavPlan.FailureReason.BUDGET_EXHAUSTED
                    : NavPlan.FailureReason.ENCLOSED;
            return NavPlan.unreachable(reason, request.start(), expandedNodes, System.nanoTime() - startedNanos);
        }

        private NavPlan buildPlan(NavPlan.Status status, long endKey) {
            long startKey = request.start().asLong();
            List<NavMove> moves = new ArrayList<>();
            boolean crossedWater = NavTerrainRules.isInWater(snapshot,
                    request.start().getX(), request.start().getY(), request.start().getZ());
            long cursor = endKey;
            while (cursor != startKey) {
                NavMove move = incoming.get(cursor);
                if (move == null) break;
                moves.add(move);
                if (move.inWater()) crossedWater = true;
                cursor = move.from().asLong();
            }
            Collections.reverse(moves);
            double totalCost = bestG.get(endKey);
            long elapsed = System.nanoTime() - startedNanos;
            BlockPos endPos = BlockPos.of(endKey);
            return status == NavPlan.Status.COMPLETE
                    ? NavPlan.complete(request.start(), endPos, moves, totalCost, expandedNodes, elapsed, crossedWater)
                    : NavPlan.partial(request.start(), endPos, moves, totalCost, expandedNodes, elapsed, crossedWater);
        }
    }

    /** 紧凑原语最小二叉堆：避免为开放表每个候选节点分配包装对象。 */
    private static final class OpenHeap {
        private long[] keys = new long[256];
        private double[] scores = new double[256];
        private int size;

        boolean isEmpty() {
            return size == 0;
        }

        void push(long key, double score) {
            if (size == keys.length) {
                int nextCap = keys.length << 1;
                keys = Arrays.copyOf(keys, nextCap);
                scores = Arrays.copyOf(scores, nextCap);
            }
            int i = size++;
            while (i > 0) {
                int parent = (i - 1) >>> 1;
                if (scores[parent] <= score) break;
                keys[i] = keys[parent];
                scores[i] = scores[parent];
                i = parent;
            }
            keys[i] = key;
            scores[i] = score;
        }

        long pop() {
            long top = keys[0];
            int last = --size;
            if (last > 0) {
                long movedKey = keys[last];
                double movedScore = scores[last];
                siftDown(movedKey, movedScore);
            }
            return top;
        }

        private void siftDown(long movedKey, double movedScore) {
            int i = 0;
            int half = size >>> 1;
            while (i < half) {
                int child = (i << 1) + 1;
                int right = child + 1;
                if (right < size && scores[right] < scores[child]) {
                    child = right;
                }
                if (movedScore <= scores[child]) break;
                keys[i] = keys[child];
                scores[i] = scores[child];
                i = child;
            }
            keys[i] = movedKey;
            scores[i] = movedScore;
        }
    }
}
