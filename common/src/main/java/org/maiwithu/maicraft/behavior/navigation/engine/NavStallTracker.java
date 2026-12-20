// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation.engine;

import java.util.ArrayList;
import java.util.List;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import it.unimi.dsi.fastutil.longs.LongSets;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

/**
 * 寻路停滞检测与临时障碍记忆：逐刻追踪角色位置位移、半截路目标靠近进度与水下换气次数；
 * 连续多刻卡在某格时先尝试局部重算，同一格再次卡住则记入临时障碍集合供下次快照绕行，
 * 障碍名额耗尽或半截路长时间不再靠近目标时如实报告无路可走。
 * 每次位移都能刷新进展刻的原地来回摆动由单步圈判据单独识别，避免摆动持续不被重算。
 */
final class NavStallTracker {

    /** 视为有真实位移进展的最小移动距离（格）。 */
    static final double PROGRESS_DISTANCE = 0.22;
    /** 单步无位移停滞触发局部重算或障碍标记的默认刻数。 */
    static final int DEFAULT_STEP_STALL_TICKS = 45;
    /** 同一格最多尝试两次：第一次重算复核，第二次加入临时障碍绕开。 */
    static final int ATTEMPTS_BEFORE_OBSTACLE = 2;
    /** 一趟寻路最多记住的临时障碍格数量上限。 */
    static final int MAX_OBSTACLES = 8;
    /** 半截路无进展默认止损刻数（约 12 秒）。 */
    static final int DEFAULT_PARTIAL_LIMIT_TICKS = 240;
    /** 半截路判断“有实质靠近”的最小启发值降幅。 */
    static final double PARTIAL_MIN_IMPROVEMENT = 1.5;
    /** 水下为换气被迫中断上浮的最大无进展次数。 */
    static final int MAX_BREATH_STOPS = 3;
    /** 识别原地摆动的单步圈半径（格）：路点间距约 1 格，圈在步长尺度，圈内久留只可能是来回摆。 */
    static final double PACING_RADIUS = 1.0;
    /** 摆动圈内的水平累计走动至少这么多格才算原地摆动，排除站着不动被碰撞箱微颤或推挤凑数。 */
    static final double PACING_MIN_TRAVEL = 1.0;
    /** 忽略单刻小于此水平距离的微抖，不把它算进摆动圈的累计走动。 */
    private static final double PACING_MIN_STEP_SQUARED = 0.05 * 0.05;

    /** 卡住后的处置建议。 */
    enum Decision {
        /** 同一格首次卡住：原样重算一次（应对门被关闭或瞬时实体挡路）。 */
        REPLAN_RETRY,
        /** 同一格反复卡住：已加入临时障碍，需重算绕行。 */
        MARKED_OBSTACLE_REPLAN,
        /** 临时障碍名额已满：这一片确实走不通，应如实失败。 */
        EXHAUSTED
    }

    /** 单条临时障碍记录（坐标与原因，供诊断和失败说明使用）。 */
    record ObstacleNote(BlockPos cell, String reason) {
        ObstacleNote {
            cell = cell.immutable();
            reason = reason == null ? "连续停滞" : reason;
        }
    }

    private final int stepStallTicks;
    private final int partialLimitTicks;
    private final Long2IntOpenHashMap stallCounts = new Long2IntOpenHashMap();
    private final LongOpenHashSet temporaryObstacles = new LongOpenHashSet();
    private final List<ObstacleNote> obstacleNotes = new ArrayList<>();

    private Vec3 progressAnchor;
    private long lastProgressTick = Long.MIN_VALUE;

    // 原地摆动识别：单步圈内滞留时刻、圈内水平累计走动与上一刻坐标。
    private double pacingAnchorX;
    private double pacingAnchorZ;
    private double lastPacingX;
    private double lastPacingZ;
    private long pacingStartTick = Long.MIN_VALUE;
    private double pacingTravel;

    private double bestPartialHeuristic = Double.POSITIVE_INFINITY;
    private long lastPartialProgressTick = Long.MIN_VALUE;

    private int breathStops;
    private double bestHeuristicBeforeBreath = Double.POSITIVE_INFINITY;

    NavStallTracker(int partialLimitTicks) {
        this(DEFAULT_STEP_STALL_TICKS, partialLimitTicks);
    }

    NavStallTracker(int stepStallTicks, int partialLimitTicks) {
        this.stepStallTicks = Math.max(10, stepStallTicks);
        this.partialLimitTicks = Math.max(20, partialLimitTicks > 0 ? partialLimitTicks : DEFAULT_PARTIAL_LIMIT_TICKS);
    }

    /** 观察本刻角色真实位置：位移超过阈值即刷新进展刻，同时喂给原地摆动识别。 */
    void observePosition(Vec3 position, long gameTick) {
        if (position == null) return;
        trackPacing(position.x, position.z, gameTick);
        if (progressAnchor == null || lastProgressTick == Long.MIN_VALUE) {
            progressAnchor = position;
            lastProgressTick = gameTick;
            return;
        }
        if (position.distanceToSqr(progressAnchor) >= PROGRESS_DISTANCE * PROGRESS_DISTANCE) {
            progressAnchor = position;
            lastProgressTick = gameTick;
        }
    }

    /** 原地合法作业（挖格、开门、换手、垫块）或重算起步时刷新进展刻，不误判卡住；摆动窗口一并重新起算。 */
    void confirmProgress(Vec3 position, long gameTick) {
        if (position != null) {
            progressAnchor = position;
            setPacingAnchor(position.x, position.z, gameTick);
        }
        lastProgressTick = gameTick;
    }

    /** 已连续停滞未移动超过多少刻。 */
    long stalledTicks(long gameTick) {
        if (lastProgressTick == Long.MIN_VALUE || gameTick < lastProgressTick) {
            return 0L;
        }
        return gameTick - lastProgressTick;
    }

    /** 是否已达到单步停滞阈值（含原地摆动），需要记录受阻并触发重算。 */
    boolean isStepStalled(long gameTick) {
        return stalledTicks(gameTick) >= stepStallTicks || isPacingStalled(gameTick);
    }

    /**
     * 是否正陷入原地摆动：每次位移都能刷新进展刻的单步来回摆，位移判据对它失效，
     * 改用"在单步圈内滞留满停滞刻数且水平累计走动足够"识别；确认进展或走出圈都会重置窗口。
     */
    boolean isPacingStalled(long gameTick) {
        return pacingStartTick != Long.MIN_VALUE && gameTick >= pacingStartTick
                && gameTick - pacingStartTick >= stepStallTicks
                && pacingTravel >= PACING_MIN_TRAVEL;
    }

    // 跟踪水平单步圈：走出圈即把锚点挪到当前位置重新起算；圈内只累计水平步长。
    private void trackPacing(double x, double z, long tick) {
        if (pacingStartTick == Long.MIN_VALUE || tick < pacingStartTick) {
            setPacingAnchor(x, z, tick);
            return;
        }
        double stepX = x - lastPacingX;
        double stepZ = z - lastPacingZ;
        double stepSq = stepX * stepX + stepZ * stepZ;
        lastPacingX = x;
        lastPacingZ = z;
        double fromAnchorX = x - pacingAnchorX;
        double fromAnchorZ = z - pacingAnchorZ;
        if (fromAnchorX * fromAnchorX + fromAnchorZ * fromAnchorZ > PACING_RADIUS * PACING_RADIUS) {
            setPacingAnchor(x, z, tick);
            return;
        }
        if (stepSq >= PACING_MIN_STEP_SQUARED) {
            pacingTravel += Math.sqrt(stepSq);
        }
    }

    private void setPacingAnchor(double x, double z, long tick) {
        pacingAnchorX = x;
        pacingAnchorZ = z;
        lastPacingX = x;
        lastPacingZ = z;
        pacingStartTick = tick;
        pacingTravel = 0.0;
    }

    /**
     * 记录一次具体受阻格与原因：首次卡住返回重试，同一格再次卡住则记为临时障碍供下次快照绕行；
     * 若本趟记忆的障碍数已满则返回耗尽。
     */
    Decision recordStall(BlockPos blockedCell, String reason, Vec3 currentPos, long gameTick) {
        confirmProgress(currentPos, gameTick);
        if (blockedCell == null) {
            return Decision.REPLAN_RETRY;
        }
        long key = blockedCell.asLong();
        if (temporaryObstacles.contains(key)) {
            return obstacleNotes.size() >= MAX_OBSTACLES ? Decision.EXHAUSTED : Decision.REPLAN_RETRY;
        }
        int attempts = stallCounts.addTo(key, 1) + 1;
        if (attempts < ATTEMPTS_BEFORE_OBSTACLE) {
            return Decision.REPLAN_RETRY;
        }
        if (obstacleNotes.size() >= MAX_OBSTACLES) {
            return Decision.EXHAUSTED;
        }
        temporaryObstacles.add(key);
        obstacleNotes.add(new ObstacleNote(blockedCell, reason));
        return Decision.MARKED_OBSTACLE_REPLAN;
    }

    /**
     * 监视半截路是否仍在拉近与目标的进度距离：到达完整路线时需调用 {@link #resetPartialWatch} 清零；
     * 持续在止损刻数内未能拉近目标时返回 true，通知驱动按无路收场。
     */
    boolean watchPartialProgress(double progressHeuristic, long gameTick) {
        if (!Double.isFinite(progressHeuristic)) {
            return false;
        }
        if (lastPartialProgressTick == Long.MIN_VALUE) {
            bestPartialHeuristic = progressHeuristic;
            lastPartialProgressTick = gameTick;
            return false;
        }
        if (progressHeuristic <= bestPartialHeuristic - PARTIAL_MIN_IMPROVEMENT) {
            bestPartialHeuristic = progressHeuristic;
            lastPartialProgressTick = gameTick;
            return false;
        }
        return gameTick - lastPartialProgressTick >= partialLimitTicks;
    }

    /** 合法等待或换目标时顺延或重置半截路监视。 */
    void resetPartialWatch() {
        bestPartialHeuristic = Double.POSITIVE_INFINITY;
        lastPartialProgressTick = Long.MIN_VALUE;
    }

    /** 记一次水下缺氧被迫上浮换气：若每次换气后离目标越来越近则清零计数，否则累满上限报无路。 */
    boolean recordBreathStop(double progressHeuristic) {
        if (Double.isFinite(progressHeuristic) && progressHeuristic <= bestHeuristicBeforeBreath - 1.0) {
            bestHeuristicBeforeBreath = progressHeuristic;
            breathStops = 1;
            return false;
        }
        if (!Double.isFinite(bestHeuristicBeforeBreath) && Double.isFinite(progressHeuristic)) {
            bestHeuristicBeforeBreath = progressHeuristic;
        }
        breathStops++;
        return breathStops >= MAX_BREATH_STOPS;
    }

    /** 换目标时清理目标相关进度锚点，但保留本趟已经确认的真实地形障碍记忆。 */
    void onRetarget() {
        resetPartialWatch();
        breathStops = 0;
        bestHeuristicBeforeBreath = Double.POSITIVE_INFINITY;
    }

    /** 恢复续走时重设位置计时，保留已经记住的临时障碍。 */
    void onResume() {
        progressAnchor = null;
        lastProgressTick = Long.MIN_VALUE;
        pacingStartTick = Long.MIN_VALUE;
        pacingTravel = 0.0;
        resetPartialWatch();
    }

    /** 返回供快照采集器使用的只读临时障碍坐标键集合。 */
    LongSet temporaryObstacles() {
        return LongSets.unmodifiable(temporaryObstacles);
    }

    /** 返回已记录的全部临时障碍坐标与原因明细。 */
    List<ObstacleNote> obstacleNotes() {
        return List.copyOf(obstacleNotes);
    }
}
