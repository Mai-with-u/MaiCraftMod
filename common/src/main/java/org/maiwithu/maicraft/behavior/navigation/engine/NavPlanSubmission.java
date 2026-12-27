// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation.engine;

import java.util.Objects;

import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

import org.maiwithu.maicraft.behavior.navigation.WalkArrival;
import org.maiwithu.maicraft.behavior.navigation.WalkReport;
import org.maiwithu.maicraft.behavior.navigation.goal.GoalCompiler;
import org.maiwithu.maicraft.behavior.navigation.util.SwimAirBudget;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.result.Problem;

/**
 * 一次算路提交从提交到应用结果的逐刻推进：提交时采集世界快照并组装请求送进后台算路池，
 * 等待期处理悬空落地的退避重试与连续算路超时止损，结果回来后按状态应用到路线。
 * 路线、报告与收场仍归 {@link ServerWalkRun}，这里只收拢算路请求自己的状态，
 * 让主状态机保持清晰紧凑。
 */
final class NavPlanSubmission {

    /** 刚离地或刚入水时短暂无路的重算容忍次数，避免空中一瞬间误判不可达。 */
    private static final int UNSETTLED_NO_ROUTE_RETRIES = 2;
    /** 悬空无路时等待落地再重试的最长退避刻数，避免在半空连刻重复采快照。 */
    private static final long UNSETTLED_RETRY_WAIT_TICKS = 4L;
    /** 连续算路耗时超过该刻数仍无路线时止损，防止后台异常长期空转。 */
    private static final long PLANNING_TIMEOUT_TICKS = 300L;

    private final ServerWalkRun run;
    private final NavWalkApi.RunHost owner;
    private final NavStallTracker stallTracker;
    private final SwimAirBudget airBudget;

    /** 已提交、还没回来的算路请求票。 */
    private NavPlanPool.PlanTicket pendingPlan;
    private int unsettledNoRouteRetries;
    private long unsettledRetryAtTick = Long.MIN_VALUE;
    private BlockPos unsettledFeet;

    NavPlanSubmission(ServerWalkRun run, NavWalkApi.RunHost owner,
                      NavStallTracker stallTracker, SwimAirBudget airBudget) {
        this.run = Objects.requireNonNull(run, "run");
        this.owner = Objects.requireNonNull(owner, "owner");
        this.stallTracker = Objects.requireNonNull(stallTracker, "stallTracker");
        this.airBudget = Objects.requireNonNull(airBudget, "airBudget");
    }

    /** 是否有一张已提交、还没回来的算路请求票；有就不要重复提交。 */
    boolean hasPendingPlan() {
        return pendingPlan != null;
    }

    /** 算路等待期的每刻推进：悬空落地退避、提交快照请求、同步直跑当刻即收、超时止损。 */
    void drivePlanningState(PlayerContext context, BlockPos feet, boolean onGround,
                            boolean inWater, long gameTick) {
        if (pendingPlan == null) {
            if (unsettledRetryAtTick != Long.MIN_VALUE) {
                boolean settled = onGround || inWater || !feet.equals(unsettledFeet);
                if (!settled && gameTick < unsettledRetryAtTick) {
                    // 角色仍在同一悬空脚位下落中：停步等待落地或满短暂退避窗后再重采快照。
                    run.report = WalkReport.planning();
                    if (context.player() != null) {
                        context.input().halt(context.player());
                    }
                    return;
                }
                unsettledRetryAtTick = Long.MIN_VALUE;
                unsettledFeet = null;
            }
            submitPlan(context, feet, gameTick);
            // 同步直跑调度提交当刻即完成，立即消费一次免空耗一整刻。
            if (pendingPlan != null && pendingPlan.isDone()) {
                pollPendingPlan(context, feet, owner.sensor().position(context),
                        owner.sensor().onGround(context), owner.sensor().inWater(context), gameTick);
                return;
            }
        }
        if (run.planningSinceTick != Long.MIN_VALUE && gameTick - run.planningSinceTick >= PLANNING_TIMEOUT_TICKS) {
            run.settleFailedNoRoute(context, feet, Problem.of(Problem.Kind.UNREACHABLE,
                    "连续算路超过上限仍未得到可行路线", null));
            return;
        }
        run.report = WalkReport.planning();
        if (context.player() != null) {
            context.input().halt(context.player());
        }
    }

    void submitPlan(PlayerContext context, BlockPos startFeet, long gameTick) {
        cancelPendingPlan();
        NavWorldSnapshot snapshot = owner.capturer().capture(
                context, startFeet, run.target.sacred(), stallTracker.temporaryObstacles());
        NavWalkApi.WalkPlayerSensor sensor = owner.sensor();
        boolean hasScaffold = sensor.hasScaffoldBlocks(context, owner.itemsToKeep());
        NavPlanRequest request = NavPlanRequest.of(run.target, startFeet, run.permit)
                .withScaffoldBlocks(hasScaffold)
                .withFallDamage(sensor.fallDamage(context), sensor.maxHealth(context))
                .withAirBudget(sensor.airSupply(context), airBudget.airPerTick())
                .withFlyUp(sensor.flyUpCapability(context))
                .withLanding(sensor.landingCapability(context, run.permit.mayUseLandingAids()));
        run.planningSinceTick = gameTick;
        pendingPlan = owner.scheduler().submit(() -> owner.planner().plan(snapshot, request));
    }

    void pollPendingPlan(PlayerContext context, BlockPos feet, Vec3 position,
                         boolean onGround, boolean inWater, long gameTick) {
        if (pendingPlan == null || !pendingPlan.isDone()) return;
        NavPlanPool.PlanTicket finished = pendingPlan;
        pendingPlan = null;
        if (finished.isCancelled()) return;

        Throwable error = finished.pollFailure();
        if (error != null) {
            run.settleFailed(context, feet, Problem.of(Problem.Kind.INTERNAL_ERROR,
                    "寻路后台算路出错：" + error.getMessage(), null), false);
            return;
        }
        NavPlan plan = finished.pollResult();
        if (plan == null) return;
        applyCompletedPlan(context, plan, feet, position, onGround, inWater, gameTick);
    }

    private void applyCompletedPlan(PlayerContext context, NavPlan plan, BlockPos feet, Vec3 position,
                                    boolean onGround, boolean inWater, long gameTick) {
        run.planningSinceTick = Long.MIN_VALUE;
        switch (plan.status()) {
            case ALREADY_AT_GOAL -> {
                if (WalkArrival.reached(run.target.goal(), feet, onGround, inWater)) {
                    run.settleArrived(context, feet);
                } else {
                    // 脚位已在目标格但尚未落地：保持停步等身体落稳。
                    if (context.player() != null) context.input().halt(context.player());
                    run.report = WalkReport.onTheWay(feet, run.crossedWater);
                }
            }
            case COMPLETE, PARTIAL -> {
                resetUnsettledRetry();
                if (plan.isComplete()) {
                    stallTracker.resetPartialWatch();
                }
                if (plan.moves().isEmpty()) {
                    if (WalkArrival.reached(run.target.goal(), feet, onGround, inWater)) {
                        run.settleArrived(context, feet);
                    }
                    return;
                }
                run.activePlan = plan;
                run.stepIndex = 0;
                run.beginCurrentStep();
                stallTracker.confirmProgress(position, gameTick);
                run.report = WalkReport.onTheWay(feet, run.crossedWater);
            }
            case UNREACHABLE -> {
                if (!onGround && !inWater && unsettledNoRouteRetries < UNSETTLED_NO_ROUTE_RETRIES) {
                    // 刚起跳或落地瞬间无路：先等待角色落回地面、脚位变化或短暂退避后再重试，不在半空连刻白采快照。
                    unsettledNoRouteRetries++;
                    unsettledRetryAtTick = gameTick + UNSETTLED_RETRY_WAIT_TICKS;
                    unsettledFeet = feet;
                    run.report = WalkReport.planning();
                    return;
                }
                String detail = plan.failureReason() == NavPlan.FailureReason.ENCLOSED
                        ? "周围被不可通行或受保护方块封死，没有能走到目标的路线"
                        : "从当前位置算不出通往目标的可行路线";
                run.settleFailedNoRoute(context, feet, Problem.of(Problem.Kind.UNREACHABLE,
                        run.noRouteBlockedMessage(context, detail), null));
            }
        }
    }

    /** 丢掉悬空落地退避的计数与退避窗，回到可立即重试的等待状态。 */
    void resetUnsettledRetry() {
        unsettledNoRouteRetries = 0;
        unsettledRetryAtTick = Long.MIN_VALUE;
        unsettledFeet = null;
    }

    void cancelPendingPlan() {
        if (pendingPlan != null) {
            pendingPlan.cancel();
            pendingPlan = null;
        }
    }
}
