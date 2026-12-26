// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation.engine;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.Supplier;

import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

import org.maiwithu.maicraft.behavior.landing.spi.FallBrake;
import org.maiwithu.maicraft.behavior.navigation.NavigationObstacles;
import org.maiwithu.maicraft.behavior.navigation.TerrainPermit;
import org.maiwithu.maicraft.behavior.navigation.debug.NavigationPathSnapshot;
import org.maiwithu.maicraft.behavior.navigation.spi.FlyUpGear;
import org.maiwithu.maicraft.behavior.navigation.spi.StowBeforeWalking;
import org.maiwithu.maicraft.behavior.permission.Protection;
import org.maiwithu.maicraft.behavior.survival.SuicideWayOut;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.event.TaskEventSink;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.result.Problem;

/**
 * 单趟寻路运行内的协调件组合：把界面与随身装备协调、高空落地救援与空中刹车、
 * 动态障碍通行等待、寻死出路建议拼接以及路径调试快照构造收拢在一处，
 * 让 {@link ServerWalkRun} 保持主状态机清晰紧凑。
 */
final class NavRunCoordinators {

    /** 每刻在步进器推进前执行协调件后的调度决定。 */
    enum PreStepAction {
        /** 全部协调件放行，本刻照常推进步进器。 */
        PROCEED,
        /** 装备开关、落地备料收回或动态障碍正在占用控制，刷新停滞计时并暂停本刻步进。 */
        HOLD,
        /** 飞升装备开启失败、高空下落缺救援或动态障碍等待超时，立即触发重算绕行。 */
        REPLAN
    }

    /** 前置协调判断。 */
    record PreStepDecision(PreStepAction action, String reason) {
        static final PreStepDecision PROCEED = new PreStepDecision(PreStepAction.PROCEED, null);
        static final PreStepDecision HOLD = new PreStepDecision(PreStepAction.HOLD, null);

        static PreStepDecision replan(String reason) {
            return new PreStepDecision(PreStepAction.REPLAN, reason);
        }
    }

    private final NavGearCoordinator gear;
    private final NavLandingCoordinator landing;
    private final NavMovingObstacleWait movingObstacle;
    /** 可挤过的障碍（被动动物）占住路点格时的先等后顶开协调件。 */
    private final NavSqueezableObstacleWait squeezableObstacle;
    private final Supplier<NavigationObstacles> obstacles;
    private final Supplier<SuicideWayOut> suicideWayOut;
    private final Supplier<TaskEventSink> eventSink;
    private final boolean enabled;

    NavRunCoordinators(NavGearCoordinator gear,
                       NavLandingCoordinator landing,
                       NavMovingObstacleWait movingObstacle,
                       Supplier<NavigationObstacles> obstacles,
                       Supplier<SuicideWayOut> suicideWayOut,
                       Supplier<TaskEventSink> eventSink,
                       boolean enabled) {
        this.gear = Objects.requireNonNull(gear, "gear");
        this.landing = Objects.requireNonNull(landing, "landing");
        this.movingObstacle = Objects.requireNonNull(movingObstacle, "movingObstacle");
        this.squeezableObstacle = new NavSqueezableObstacleWait();
        this.obstacles = obstacles == null ? () -> new NavigationObstacles() : obstacles;
        this.suicideWayOut = suicideWayOut == null ? () -> SuicideWayOut.NONE : suicideWayOut;
        this.eventSink = eventSink == null ? () -> TaskEventSink.NONE : eventSink;
        this.enabled = enabled;
    }

    /** 构造纯离线空协调器组合：供不测试联动与实机救援的纯内存状态机测试使用。 */
    static NavRunCoordinators none() {
        return new NavRunCoordinators(
                new NavGearCoordinator(List::of, List::of),
                new NavLandingCoordinator(List::of, cell -> false),
                new NavMovingObstacleWait(),
                () -> new NavigationObstacles(),
                () -> SuicideWayOut.NONE,
                () -> TaskEventSink.NONE,
                false);
    }

    /** 构造纯服务端原版协调器组合：不含联动喷气背包，启用原版水桶/方块/船落地救援与动态障碍等待。 */
    static NavRunCoordinators vanilla(Supplier<Protection> protection,
                                      Supplier<Set<String>> protectedLandmarks,
                                      Supplier<NavigationObstacles> obstacles,
                                      Supplier<PlayerContext> contexts) {
        return create(List::of, List::of, List::of, protection, protectedLandmarks,
                obstacles, contexts, () -> SuicideWayOut.NONE, () -> TaskEventSink.NONE);
    }

    /** 构造完整协调器组合：接入全部联动装备、空中刹车、原版落地救援、动态障碍等待与寻死出路建议。 */
    static NavRunCoordinators create(Supplier<List<FlyUpGear>> flyUps,
                                     Supplier<List<StowBeforeWalking>> stows,
                                     Supplier<List<FallBrake>> brakes,
                                     Supplier<Protection> protection,
                                     Supplier<Set<String>> protectedLandmarks,
                                     Supplier<NavigationObstacles> obstacles,
                                     Supplier<PlayerContext> contexts,
                                     Supplier<SuicideWayOut> suicideWayOut,
                                     Supplier<TaskEventSink> eventSink) {
        Predicate<BlockPos> protectedCell = cell -> isCellProtected(
                contexts == null ? null : contexts.get(), protection, protectedLandmarks, cell);
        return new NavRunCoordinators(
                new NavGearCoordinator(flyUps, stows),
                new NavLandingCoordinator(brakes, protectedCell),
                new NavMovingObstacleWait(),
                obstacles,
                suicideWayOut,
                eventSink,
                true);
    }

    NavGearCoordinator gear() {
        return gear;
    }

    NavLandingCoordinator landing() {
        return landing;
    }

    NavMovingObstacleWait movingObstacle() {
        return movingObstacle;
    }

    TaskEventSink eventSink() {
        TaskEventSink sink = eventSink.get();
        return sink == null ? TaskEventSink.NONE : sink;
    }

    /**
     * 在算路阶段（尚未拿到可行路线）检查意外坠落兜底，避免角色站等算路时被推下高台无人接住。
     */
    boolean beforePlanningStep(PlayerContext context, TerrainPermit permit, LongSet sacred,
                               List<BlockPos> placedSink) {
        if (!enabled || context == null) return false;
        NavLandingCoordinator.Step step = landing.beforeStep(
                context, null, null, false, permit.mayUseLandingAids(), sacred);
        syncLandingPlacements(placedSink);
        return step == NavLandingCoordinator.Step.HOLD;
    }

    /**
     * 每刻步进器推进前按顺序协调装备界面、高空落地救援与动态障碍通行等待。
     */
    PreStepDecision beforeMoveStep(PlayerContext context, NavPlan activePlan, int stepIndex,
                                  TerrainPermit permit, LongSet sacred,
                                  boolean onGround, boolean safeToPause,
                                  boolean busyWithHandSwap, List<BlockPos> placedSink) {
        if (!enabled || context == null || activePlan == null || stepIndex >= activePlan.moves().size()) {
            return PreStepDecision.PROCEED;
        }
        NavMove current = activePlan.moves().get(stepIndex);
        NavMove next = stepIndex + 1 < activePlan.moves().size() ? activePlan.moves().get(stepIndex + 1) : null;
        boolean currentIsFlyUp = current.kind() == NavMove.Kind.FLY_UP;
        boolean nextIsFlyUp = next != null && next.kind() == NavMove.Kind.FLY_UP;
        boolean currentIsRescueFall = current.kind() == NavMove.Kind.RESCUE_FALL;

        // 落地救援或空中刹车进行中时绝不被装备收起或界面清理打断，优先保证保命动作完整收尾。
        if (!landing.inProgress()) {
            NavGearCoordinator.State gearState = gear.tick(context, currentIsFlyUp, nextIsFlyUp, busyWithHandSwap);
            if (gearState == NavGearCoordinator.State.BUSY || gearState == NavGearCoordinator.State.FINISHED) {
                return PreStepDecision.HOLD;
            }
            if (gearState == NavGearCoordinator.State.FAILED) {
                String reason = gear.problem() != null ? gear.problem().message() : "飞升装备开启失败";
                return PreStepDecision.replan(reason);
            }
        }

        NavLandingCoordinator.Step landingStep = landing.beforeStep(
                context,
                currentIsRescueFall ? current.from() : null,
                currentIsRescueFall ? current.to() : null,
                currentIsRescueFall,
                permit.mayUseLandingAids(),
                sacred);
        syncLandingPlacements(placedSink);
        if (landingStep == NavLandingCoordinator.Step.HOLD) {
            return PreStepDecision.HOLD;
        }
        if (landingStep == NavLandingCoordinator.Step.BLOCKED) {
            String reason = landing.blockedReason() != null ? landing.blockedReason() : "高空下落缺少可用救援";
            return PreStepDecision.replan(reason);
        }

        if (onGround && safeToPause && !landing.inProgress()) {
            List<BlockPos> waypoints = activePlan.waypoints();
            int startIdx = Math.clamp(stepIndex, 0, Math.max(0, waypoints.size() - 1));
            List<BlockPos> ahead = waypoints.subList(startIdx, waypoints.size());
            if (movingObstacle.holdsRoute(context, obstacles.get(), ahead)) {
                return PreStepDecision.HOLD;
            }
            if (movingObstacle.timedOutNeedReplan()) {
                movingObstacle.reset();
                return PreStepDecision.replan("前方动态障碍等待超时，改算绕行路线");
            }
            // 路点格被静止的被动动物占住：先原地等它自己走开，等满上限放行用身体顶开继续走。
            if (squeezableObstacle.holdsRoute(context, current.to())) {
                return PreStepDecision.HOLD;
            }
        }
        return PreStepDecision.PROCEED;
    }

    /** 将落地救援放下后未能收回、留在原地的方块坐标合并到本趟垫块账本（自动去重）。 */
    void syncLandingPlacements(List<BlockPos> placedSink) {
        if (placedSink == null) return;
        for (BlockPos left : landing.leftInPlace()) {
            if (!placedSink.contains(left)) {
                placedSink.add(left);
            }
        }
    }

    /** 本趟走路期间全部落地救援的中文经过记录。 */
    List<String> landings() {
        return landing.notes();
    }

    /** 当前是否正在执行落地救援或空中刹车。 */
    boolean landingInProgress() {
        return landing.inProgress();
    }

    /** 当前是否正在执行喷气背包飞升步且飞升装备已开启就绪。 */
    boolean flyingUp(NavPlan activePlan, int stepIndex, PlayerContext context) {
        if (activePlan == null || context == null || stepIndex < 0 || stepIndex >= activePlan.moves().size()) {
            return false;
        }
        return activePlan.moves().get(stepIndex).kind() == NavMove.Kind.FLY_UP && gear.flyUpReady(context);
    }

    /** 触发重算时复位动态障碍等待计时，防止沿用旧路线的等待状态。 */
    void resetForReplan() {
        movingObstacle.reset();
        squeezableObstacle.reset();
    }

    /** 运行收尾或人工接管时停止装备动作与落地救援，并同步已残留的救援方块账本。 */
    void stopAll(PlayerContext context, String reason, List<BlockPos> placedSink) {
        gear.drop();
        landing.stop(context, reason);
        movingObstacle.reset();
        squeezableObstacle.reset();
        syncLandingPlacements(placedSink);
    }

    /** 不可达失败时若宿主提供了寻死出路，将其建议拼接在失败建议末尾。 */
    Problem enrichUnreachable(Problem problem) {
        if (problem == null) return null;
        SuicideWayOut wayOut = suicideWayOut.get();
        if (wayOut == null) return problem;
        Optional<String> line = wayOut.line();
        if (line.isEmpty()) return problem;
        String appended = SuicideWayOut.appendTo(problem.suggestion(), line);
        return Problem.of(problem.kind(), problem.message(), appended);
    }

    /** 构造调试渲染使用的路径快照：从当前步起最多 {@link NavigationPathSnapshot#MAX_POINTS} 个点。 */
    static Optional<NavigationPathSnapshot> snapshotOf(NavPlan activePlan, int stepIndex) {
        if (activePlan == null || activePlan.moves().isEmpty()) {
            return Optional.empty();
        }
        List<BlockPos> waypoints = activePlan.waypoints();
        if (waypoints.isEmpty()) {
            return Optional.empty();
        }
        int cursor = Math.clamp(stepIndex, 0, waypoints.size() - 1);
        int end = Math.min(waypoints.size(), cursor + NavigationPathSnapshot.MAX_POINTS);
        List<Vec3> points = new ArrayList<>(end - cursor);
        for (int i = cursor; i < end; i++) {
            points.add(lineAnchor(waypoints.get(i)));
        }
        Vec3 destination = lineAnchor(waypoints.getLast());
        Vec3 steeringTarget = lineAnchor(waypoints.get(Math.min(cursor + 1, waypoints.size() - 1)));
        return Optional.of(new NavigationPathSnapshot(points, 0, destination, steeringTarget));
    }

    // 路径线点抬高到方块底面中心上方 0.08 格，避免贴地渲染被方块顶面遮挡。
    static Vec3 lineAnchor(BlockPos pos) {
        return Vec3.atBottomCenterOf(pos).add(0.0, 0.08, 0.0);
    }

    private static boolean isCellProtected(PlayerContext context, Supplier<Protection> protectionSupplier,
                                           Supplier<Set<String>> landmarksSupplier, BlockPos cell) {
        if (context == null || cell == null || protectionSupplier == null) return false;
        Protection protection = protectionSupplier.get();
        Level level = context.gameLevel();
        if (protection == null || level == null) return false;
        Set<String> landmarks = landmarksSupplier == null ? Set.of() : landmarksSupplier.get();
        WorldPosition wp = new WorldPosition(cell.getX(), cell.getY(), cell.getZ(),
                level.dimension().location().toString());
        return protection.blockProtected(wp, null, landmarks) || protection.structureBlockAt(wp).protects();
    }
}
