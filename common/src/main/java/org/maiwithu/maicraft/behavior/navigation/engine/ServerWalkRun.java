// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation.engine;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

import org.maiwithu.maicraft.behavior.navigation.StopCauseTracker;
import org.maiwithu.maicraft.behavior.navigation.TerrainPermit;
import org.maiwithu.maicraft.behavior.navigation.WalkArrival;
import org.maiwithu.maicraft.behavior.navigation.WalkReport;
import org.maiwithu.maicraft.behavior.navigation.WalkRun;
import org.maiwithu.maicraft.behavior.navigation.debug.NavigationPathSnapshot;
import org.maiwithu.maicraft.behavior.navigation.goal.GoalCompiler;
import org.maiwithu.maicraft.behavior.navigation.spi.NavSqueezableObstacles;
import org.maiwithu.maicraft.behavior.navigation.util.SwimAirBudget;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.player.PlayerInput;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.Interruptibility;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 纯 {@code Level} 寻路驱动的单次走到运行实现：
 * 在游戏主线程采集只读区块快照并交由后台算路池规划路径，逐刻按动作原语推进角色移动与交互；
 * 严格遵守空中安全停稳边界、原地续走、动态换目标延后/立即重算、长途半截路分段重算、
 * 水下氧气守卫与停滞临时障碍记忆，并将垫块与挖块明细记账回传给驱动入口。
 */
final class ServerWalkRun implements WalkRun {

    private static final Logger LOG = LoggerFactory.getLogger(ServerWalkRun.class);

    /** 半截路走到剩这么多步时提前在后台续算下一段，实现超快照半径长途无缝衔接。 */
    private static final int PARTIAL_PREFETCH_REMAINING_STEPS = 2;
    /** 刚离地或刚入水时短暂无路的重算容忍次数，避免空中一瞬间误判不可达。 */
    private static final int UNSETTLED_NO_ROUTE_RETRIES = 2;
    /** 悬空无路时等待落地再重试的最长退避刻数，避免在半空连刻重复采快照。 */
    private static final long UNSETTLED_RETRY_WAIT_TICKS = 4L;
    /** 连续算路耗时超过该刻数仍无路线时止损，防止后台异常长期空转。 */
    private static final long PLANNING_TIMEOUT_TICKS = 300L;
    /** 拥有控制权却连续多刻无人驱动时让给排队运行。 */
    private static final long IDLE_YIELD_TICKS = 2L;
    /** 动态换目标时旧目标与新目标中心距离在此以内且方向一致则延后重算。 */
    private static final double RETARGET_KEEP_DISTANCE_SQR = 6.25;
    /** 水下强制触发紧急上浮换气的最小向上估算距离（格）。 */
    private static final double EMERGENCY_BREATH_RISE_BLOCKS = 2.0;
    /** 水下持续紧急上浮仍无法露出水面的单轮超时上限（刻），防顶板阻挡时无限停滞。 */
    static final int BREATH_ASCENT_LIMIT_TICKS = 60;

    private final NavWalkApi.RunHost owner;
    private final NavWalkApi.MoveStepDriver stepDriver;
    private final NavRunCoordinators coordinators;
    private final NavStallTracker stallTracker;
    private final SwimAirBudget airBudget = new SwimAirBudget();
    private final TerrainPermit permit;

    private final List<BlockPos> placedBlocks = new ArrayList<>();
    private final List<String> brokenBlocks = new ArrayList<>();

    private GoalCompiler.Compiled target;
    private WalkReport report = WalkReport.planning();
    private boolean crossedWater;
    private boolean sprintAllowed = true;
    /** 这次停是谁要的停：请求停下时记下来路，停稳结算时报给调用方。 */
    private final StopCauseTracker stops = new StopCauseTracker();
    private boolean abandoned;
    private boolean suspendedByHuman;
    private boolean safeToPause = true;
    private boolean breathAscentActive;
    private int breathAscentTicks;

    private NavPlan activePlan;
    private int stepIndex;
    private NavPlanPool.PlanTicket pendingPlan;
    private long planningSinceTick = Long.MIN_VALUE;
    private int unsettledNoRouteRetries;
    private long unsettledRetryAtTick = Long.MIN_VALUE;
    private BlockPos unsettledFeet;
    private BlockPos lastFeet;
    private PlayerContext lastContext;
    private long lastDrivenTick = Long.MIN_VALUE;

    ServerWalkRun(NavWalkApi.RunHost owner, GoalCompiler.Compiled target, TerrainPermit permit,
                  int partialRouteLimitTicks, NavWalkApi.MoveStepDriver stepDriver) {
        this(owner, target, permit, partialRouteLimitTicks, stepDriver, NavRunCoordinators.none());
    }

    ServerWalkRun(NavWalkApi.RunHost owner, GoalCompiler.Compiled target, TerrainPermit permit,
                  int partialRouteLimitTicks, NavWalkApi.MoveStepDriver stepDriver,
                  NavRunCoordinators coordinators) {
        this.owner = Objects.requireNonNull(owner, "owner");
        this.target = Objects.requireNonNull(target, "target");
        this.permit = Objects.requireNonNull(permit, "permit");
        this.stepDriver = Objects.requireNonNull(stepDriver, "stepDriver");
        this.coordinators = Objects.requireNonNull(coordinators, "coordinators");
        this.stallTracker = new NavStallTracker(partialRouteLimitTicks);
        this.stepDriver.attachCoordinators(this.coordinators.landing(), this.coordinators.gear()::flyUpReady);
    }

    @Override
    public WalkReport report() {
        return report;
    }

    @Override
    public void allowSprint(boolean allowed) {
        this.sprintAllowed = allowed;
    }

    @Override
    public boolean stop() {
        if (isTerminal()) {
            // 已停稳的运行又被叫停：这次停的归属改记自己叫的停，调用方据此按取消结算。
            if (report.state() == WalkReport.State.STOPPED) {
                report = stops.reassign(report, WalkReport.StopCause.REQUESTED);
                return true;
            }
            return false;
        }
        stops.request(WalkReport.StopCause.REQUESTED);
        // 正在空中跨越或柱跳半空时返回 false，留待后续刻落回安全边界后再真正停稳。
        return trySettleAtSafeBoundary();
    }

    @Override
    public boolean stopSafely() {
        if (interruptibility() != Interruptibility.UNSAFE_TO_STOP) {
            return false;
        }
        stops.request(WalkReport.StopCause.REQUESTED);
        return true;
    }

    @Override
    public boolean stoppedSafely() {
        return !stops.requested() || isTerminal();
    }

    @Override
    public boolean resume() {
        // 只有已经安全停稳且未被新运行取代的趟次可以从原地接着走，保留垫块账本与障碍记忆。
        if (abandoned || report.state() != WalkReport.State.STOPPED) {
            return false;
        }
        stops.resume();
        activePlan = null;
        stepIndex = 0;
        cancelPendingPlan();
        coordinators.resetForReplan();
        stepDriver.resetCourse();
        planningSinceTick = Long.MIN_VALUE;
        resetUnsettledRetry();
        breathAscentActive = false;
        breathAscentTicks = 0;
        stallTracker.onResume();
        report = WalkReport.planning();
        owner.requeue(this);
        return true;
    }

    @Override
    public boolean retarget(GoalCompiler.Compiled next) {
        Objects.requireNonNull(next, "next");
        if (abandoned || report.state() == WalkReport.State.ARRIVED || report.state() == WalkReport.State.FAILED) {
            return false;
        }
        GoalCompiler.Compiled previous = this.target;
        this.target = next;
        stallTracker.onRetarget();
        resetUnsettledRetry();
        breathAscentTicks = 0;

        if (report.state() == WalkReport.State.STOPPED || stops.requested()) {
            cancelPendingPlan();
            coordinators.resetForReplan();
            stepDriver.resetCourse();
            activePlan = null;
            stepIndex = 0;
            return true;
        }
        // 原路线终点仍在靠近新目标时延后重算，沿着当前路线顺滑衔接；方向偏离时立即撤旧重算。
        if (activePlan != null && shouldKeepCurrentPlan(previous, next)) {
            cancelPendingPlan();
            return true;
        }
        cancelPendingPlan();
        coordinators.resetForReplan();
        stepDriver.resetCourse();
        activePlan = null;
        stepIndex = 0;
        stepDriver.stopSubActions();
        planningSinceTick = Long.MIN_VALUE;
        if (report.state() == WalkReport.State.ON_THE_WAY) {
            report = WalkReport.planning();
        }
        return true;
    }

    @Override
    public ActionStatus tick(TickContext tick) {
        owner.drive(this, tick);
        return switch (report.state()) {
            case ARRIVED, STOPPED -> ActionStatus.done();
            case FAILED -> ActionStatus.failed(report.problem());
            case PLANNING, ON_THE_WAY -> ActionStatus.running();
        };
    }

    @Override
    public void pause() {
        // 目标被暂停的停与调用方自己叫的停分开记：恢复后调用方看到被暂停的停才知道要从原地接着走。
        if (report.state() == WalkReport.State.STOPPED) {
            // 已停稳的运行又被暂停（收尾途中目标让位）：这次停改记被暂停的停，恢复后从原地接着走。
            report = stops.reassign(report, WalkReport.StopCause.PAUSED);
            return;
        }
        if (isTerminal()) {
            return;
        }
        stops.request(WalkReport.StopCause.PAUSED);
        // 与 stop() 同一套安全边界：站得稳现在就停稳，还在空中或还没算完路就交给逐刻推进落到边界再停。
        trySettleAtSafeBoundary();
    }

    /**
     * 排班请旧运行让路给新运行：不是谁对这一趟叫的停，报被让路的停，
     * 旧任务的调用方恢复推进时据此从原地接着走，不把让路当取消结算。
     */
    void stopForHandover() {
        if (isTerminal()) {
            return;
        }
        stops.request(WalkReport.StopCause.YIELDED);
        trySettleAtSafeBoundary();
    }

    /** 站得稳现在就停稳（包括还在算路、一步没迈的）；还在空中就交给逐刻推进落到边界再停，返回这刻停稳没有。 */
    private boolean trySettleAtSafeBoundary() {
        if (lastContext != null && lastContext.isCurrent() && isSafeToStop(lastContext)) {
            settleStopped(lastContext, lastFeet != null ? lastFeet : owner.sensor().feet(lastContext));
            return true;
        }
        if (activePlan == null && lastFeet != null) {
            settleStopped(lastContext, lastFeet);
            return true;
        }
        return false;
    }

    @Override
    public void close() {
        cancelPendingPlan();
        stepDriver.stopSubActions();
        stepDriver.resetCourse();
        coordinators.stopAll(lastContext, "走到被任务放弃", placedBlocks);
        if (!isTerminal()) {
            report = WalkReport.failed(Problem.of(Problem.Kind.STUCK, "走到被任务放弃", null), lastFeet, crossedWater);
        }
        releasePlayerInput(lastContext);
        owner.releaseOrDrop(this);
    }

    @Override
    public Interruptibility interruptibility() {
        if (isTerminal()) return Interruptibility.BETWEEN_ACTIONS;
        if (report.state() != WalkReport.State.ON_THE_WAY) return Interruptibility.WORKING;
        return safeToPause ? Interruptibility.WORKING : Interruptibility.UNSAFE_TO_STOP;
    }

    @Override
    public String describe() {
        return switch (report.state()) {
            case PLANNING -> "正在算路（目标 " + target.goal().center().toShortString() + "）";
            case ON_THE_WAY -> "在路上，走向 " + target.goal().center().toShortString();
            case ARRIVED -> "已到达 " + target.goal().center().toShortString();
            case STOPPED -> "已停下" + (report.feet() != null ? "于 " + report.feet().toShortString() : "");
            case FAILED -> "走不下去：" + report.problem().message();
        };
    }

    /** 供驱动器读取本趟垫下的临时方块坐标（含落地救援未能收回留在原地的方块）。 */
    List<BlockPos> placedBlocks() {
        coordinators.syncLandingPlacements(placedBlocks);
        return List.copyOf(placedBlocks);
    }

    /** 供驱动器读取本趟为开路挖掉的方块明细。 */
    List<String> brokenBlocks() {
        return List.copyOf(brokenBlocks);
    }

    /** 供驱动器读取本趟走路期间落地救援经过记录。 */
    List<String> landings() {
        return coordinators.landings();
    }

    /** 供调试面板读取当前活动路线的路径点快照，无活动路线时为空。 */
    Optional<NavigationPathSnapshot> currentPathSnapshot() {
        return NavRunCoordinators.snapshotOf(activePlan, stepIndex);
    }

    /** 当前是否正在执行高空落地救援或空中刹车。 */
    boolean landingInProgress() {
        return coordinators.landingInProgress();
    }

    /** 当前步是否为喷气背包飞升且飞升装备已开启就绪。 */
    boolean flyingUp(PlayerContext context) {
        PlayerContext effective = context != null ? context : lastContext;
        return coordinators.flyingUp(activePlan, stepIndex, effective);
    }

    /**
     * 玩家按 F8 接管角色：立刻取消规划、停掉子动作与装备/救援、清路线并释放按键，
     * 保留本趟为非终态挂起状态，等待玩家交回控制权后从新位置重新算路续走。
     */
    void onHumanTookPlayer(PlayerContext context) {
        if (isTerminal()) return;
        PlayerContext effective = context != null ? context : lastContext;
        suspendedByHuman = true;
        cancelPendingPlan();
        stepDriver.stopSubActions();
        stepDriver.resetCourse();
        coordinators.stopAll(effective, "玩家接管角色控制权", placedBlocks);
        activePlan = null;
        stepIndex = 0;
        planningSinceTick = Long.MIN_VALUE;
        breathAscentActive = false;
        breathAscentTicks = 0;
        releasePlayerInput(effective);
        report = WalkReport.planning();
    }

    /**
     * 玩家交回角色控制权：解除挂起标记并重置停滞计时与镜头航向，下一刻从当前新位置重新算路接着走。
     */
    void onAutomationTookPlayer() {
        suspendedByHuman = false;
        if (isTerminal()) return;
        stallTracker.onResume();
        stepDriver.resetCourse();
        coordinators.resetForReplan();
        planningSinceTick = Long.MIN_VALUE;
        resetUnsettledRetry();
        breathAscentActive = false;
        breathAscentTicks = 0;
        report = WalkReport.planning();
    }

    /** 供测试与诊断读取已记录的临时障碍坐标。 */
    List<NavStallTracker.ObstacleNote> recordedObstacles() {
        return stallTracker.obstacleNotes();
    }

    boolean isTerminal() {
        WalkReport.State state = report.state();
        return state == WalkReport.State.ARRIVED
                || state == WalkReport.State.STOPPED
                || state == WalkReport.State.FAILED;
    }

    void markDriven(long gameTick) {
        lastDrivenTick = gameTick;
    }

    boolean isIdleAt(long gameTick) {
        return lastDrivenTick != Long.MIN_VALUE && gameTick - lastDrivenTick >= IDLE_YIELD_TICKS;
    }

    void abandonQueued() {
        abandoned = true;
        cancelPendingPlan();
        if (!isTerminal()) {
            report = WalkReport.failed(Problem.of(Problem.Kind.STUCK, "排队等待上路时被更新的走到请求取代", null),
                    lastFeet, crossedWater);
        }
    }

    /** 旧运行被新运行抢占或长时间无人推进时，原地结算为已停下并交出控制权。 */
    void yieldControl(PlayerContext now) {
        PlayerContext effective = now != null ? now : lastContext;
        // 排班收场直接结算：有脚位就按已停下收场，停下原因用收场默认的自己叫的停，
        // 与排班让路 stopForHandover 报的被让路的停不同路——调用方会把这次停按取消结算。
        cancelPendingPlan();
        stepDriver.stopSubActions();
        stepDriver.resetCourse();
        coordinators.stopAll(effective, "走到让出控制权", placedBlocks);
        releasePlayerInput(effective);
        if (!isTerminal()) {
            BlockPos feet = lastFeet != null ? lastFeet : (now != null ? owner.sensor().feet(now) : null);
            if (feet != null) {
                report = WalkReport.stopped(feet, crossedWater);
            } else {
                report = WalkReport.failed(Problem.of(Problem.Kind.STUCK, "还在算路就让出了控制权", null),
                        null, crossedWater);
            }
        }
        owner.releaseOrDrop(this);
    }

    /** 拿到角色控制权后的每刻主循环。 */
    void driveActive(TickContext tick) {
        if (isTerminal() || suspendedByHuman) return;
        PlayerContext context = tick.player();
        if (context == null || !context.isCurrent()) return;
        lastContext = context;
        long gameTick = tick.gameTick();

        NavWalkApi.WalkPlayerSensor sensor = owner.sensor();
        BlockPos feet = sensor.feet(context);
        if (feet == null) return;
        lastFeet = feet;
        Vec3 position = sensor.position(context);
        boolean onGround = sensor.onGround(context);
        boolean inWater = sensor.inWater(context);
        boolean eyeInWater = sensor.eyeInWater(context);
        int airSupply = sensor.airSupply(context);

        airBudget.observe(gameTick, airSupply, eyeInWater);
        crossedWater |= inWater && activePlan != null;
        safeToPause = isSafeToStop(context);

        // 先按全仓唯一口径检查是否已经到达目标；已到立即刹车收场。
        if (!stops.requested() && !coordinators.landingInProgress()
                && WalkArrival.reached(target.goal(), feet, onGround, inWater)) {
            settleArrived(context, feet);
            return;
        }
        // 中途请求停下：落到安全边界立即刹车停稳，仍在空中时继续由步进器把角色带回支撑。
        if (stops.requested() && safeToPause) {
            settleStopped(context, feet);
            return;
        }

        pollPendingPlan(context, feet, position, onGround, inWater, gameTick);
        if (isTerminal()) return;

        if (activePlan == null) {
            if (coordinators.beforePlanningStep(context, permit, target.sacred(), placedBlocks)) {
                stallTracker.confirmProgress(position, gameTick);
                return;
            }
            drivePlanningState(context, feet, onGround, inWater, gameTick);
            return;
        }

        driveOnTheWay(tick, context, feet, position, onGround, inWater, eyeInWater, airSupply, gameTick);
    }

    private void drivePlanningState(PlayerContext context, BlockPos feet, boolean onGround,
                                    boolean inWater, long gameTick) {
        if (pendingPlan == null) {
            if (unsettledRetryAtTick != Long.MIN_VALUE) {
                boolean settled = onGround || inWater || !feet.equals(unsettledFeet);
                if (!settled && gameTick < unsettledRetryAtTick) {
                    // 角色仍在同一悬空脚位下落中：停步等待落地或满短暂退避窗后再重采快照。
                    report = WalkReport.planning();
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
        if (planningSinceTick != Long.MIN_VALUE && gameTick - planningSinceTick >= PLANNING_TIMEOUT_TICKS) {
            settleFailedNoRoute(context, feet, Problem.of(Problem.Kind.UNREACHABLE,
                    "连续算路超过上限仍未得到可行路线", null));
            return;
        }
        report = WalkReport.planning();
        if (context.player() != null) {
            context.input().halt(context.player());
        }
    }

    private void driveOnTheWay(TickContext tick, PlayerContext context, BlockPos feet, Vec3 position,
                               boolean onGround, boolean inWater, boolean eyeInWater, int airSupply, long gameTick) {
        report = WalkReport.onTheWay(feet, crossedWater);
        stallTracker.observePosition(position, gameTick);

        if (activePlan.isPartial()) {
            if (stallTracker.watchPartialProgress(target.goal().progressHeuristic(feet), gameTick)) {
                settleFailedNoRoute(context, feet, Problem.of(Problem.Kind.UNREACHABLE,
                        "只能走出半截路且持续未能离目标更近，从这里走不到目标", null));
                return;
            }
            int remaining = activePlan.moves().size() - stepIndex;
            if (!stops.requested() && remaining <= PARTIAL_PREFETCH_REMAINING_STEPS
                    && pendingPlan == null && (onGround || inWater)) {
                submitPlan(context, feet, gameTick);
            }
        }

        boolean urgentBreath = evaluateBreathUrgency(context, eyeInWater, airSupply, feet, position, gameTick);
        if (isTerminal() || activePlan == null) return;

        // 步进器推进前先过界面与装备协调、高空落地救援及动态障碍通行等待三道关。
        NavRunCoordinators.PreStepDecision pre = coordinators.beforeMoveStep(
                context, activePlan, stepIndex, permit, target.sacred(),
                onGround, safeToPause, stepDriver.isBusyWithHandSwap(), placedBlocks);
        if (pre.action() == NavRunCoordinators.PreStepAction.HOLD) {
            stallTracker.confirmProgress(position, gameTick);
            return;
        }
        if (pre.action() == NavRunCoordinators.PreStepAction.REPLAN) {
            recoverFromStall(context, feet, position, gameTick, pre.reason());
            return;
        }

        NavWalkApi.StepResult stepResult = stepDriver.step(
                tick, permit, target.sacred(), sprintAllowed, urgentBreath, placedBlocks, brokenBlocks);
        switch (stepResult) {
            case WORKING -> stallTracker.confirmProgress(position, gameTick);
            case MOVING -> {
                if (stallTracker.isStepStalled(gameTick)) {
                    // 摆动与原地不动分开说：摆动每次位移都刷新进展刻，靠圈判据识别。
                    recoverFromStall(context, feet, position, gameTick,
                            stallTracker.isPacingStalled(gameTick) ? "在原地来回摆动未接近路点" : "多刻原地停滞未前进");
                }
            }
            case COMPLETED -> advanceToNextMove(context, feet, position, onGround, inWater, gameTick);
            case NEEDS_REPLAN -> recoverFromStall(context, feet, position, gameTick, "当前步现场变化无法继续");
            case FAILED -> {
                Problem problem = stepDriver.lastProblem() != null
                        ? stepDriver.lastProblem()
                        : Problem.of(Problem.Kind.STUCK, "执行移动步时被游戏拒绝", null);
                settleFailed(context, feet, problem, false);
            }
        }
    }

    // 持续监控水下氧气：首次缺氧记一次换气停滞，若被顶板挡住超过单轮上限仍未露出水面，
    // 清零计时并推进换气停滞计数——未满上限时局部重算寻换气口，累满上限后按无路收场避免憋死死循环。
    private boolean evaluateBreathUrgency(PlayerContext context, boolean eyeInWater, int airSupply,
                                          BlockPos feet, Vec3 position, long gameTick) {
        if (!eyeInWater) {
            breathAscentActive = false;
            breathAscentTicks = 0;
            return false;
        }
        int required = SwimAirBudget.requiredAirForAscent(EMERGENCY_BREATH_RISE_BLOCKS, airBudget.airPerTick());
        if (airSupply <= required) {
            if (!breathAscentActive) {
                breathAscentActive = true;
                breathAscentTicks = 0;
                if (stallTracker.recordBreathStop(target.goal().progressHeuristic(feet))) {
                    settleFailedNoRoute(context, feet, Problem.of(Problem.Kind.UNREACHABLE,
                            "水下连续多次被迫上浮换气仍未能靠近目标，从这里走不过去", null));
                }
            } else if (++breathAscentTicks >= BREATH_ASCENT_LIMIT_TICKS) {
                breathAscentTicks = 0;
                if (stallTracker.recordBreathStop(target.goal().progressHeuristic(feet))) {
                    settleFailedNoRoute(context, feet, Problem.of(Problem.Kind.UNREACHABLE,
                            "水下持续缺氧且无法浮出水面换气，从这里走不过去", null));
                } else {
                    recoverFromStall(context, feet, position, gameTick, "水下缺氧持续上浮受阻");
                }
            }
            return true;
        }
        breathAscentActive = false;
        breathAscentTicks = 0;
        return false;
    }

    private void advanceToNextMove(PlayerContext context, BlockPos feet, Vec3 position,
                                   boolean onGround, boolean inWater, long gameTick) {
        stallTracker.confirmProgress(position, gameTick);
        stepIndex++;
        if (stepIndex < activePlan.moves().size()) {
            beginCurrentStep();
            return;
        }
        // 本段全部步骤走完：若真实身体已满足目标规则当刻收官，否则清路线立即重算衔接。
        activePlan = null;
        stepIndex = 0;
        stepDriver.stopSubActions();
        if (!stops.requested() && WalkArrival.reached(target.goal(), feet, onGround, inWater)) {
            settleArrived(context, feet);
            return;
        }
        if (stops.requested() && isSafeToStop(context)) {
            settleStopped(context, feet);
            return;
        }
        if (pendingPlan == null) {
            submitPlan(context, feet, gameTick);
        }
        report = WalkReport.planning();
    }

    private void recoverFromStall(PlayerContext context, BlockPos feet, Vec3 position,
                                  long gameTick, String reason) {
        BlockPos blocked = stepDriver.suspectedBlockedCell();
        NavStallTracker.Decision decision = stallTracker.recordStall(blocked, reason, position, gameTick);
        if (decision == NavStallTracker.Decision.EXHAUSTED) {
            settleFailedNoRoute(context, feet, Problem.of(Problem.Kind.UNREACHABLE,
                    noRouteBlockedMessage(context, "多处通道反复受阻且临时障碍上限已满，从这里绕不开"), null));
            return;
        }
        LOG.debug("[maicraft-nav] 步进受阻（{}，处置={}），准备重算", reason, decision);
        cancelPendingPlan();
        stepDriver.stopSubActions();
        stepDriver.resetCourse();
        coordinators.resetForReplan();
        activePlan = null;
        stepIndex = 0;
        submitPlan(context, feet, gameTick);
        report = WalkReport.planning();
    }

    // 走不通的收场说明：停滞链记下的挡路格上站着被动动物时改口"被动物挡住"，其余维持原文。
    private String noRouteBlockedMessage(PlayerContext context, String fallback) {
        List<BlockPos> cells = stallTracker.obstacleNotes().stream().map(NavStallTracker.ObstacleNote::cell).toList();
        return NavSqueezableObstacles.blockedMessage(cells, context.player(), context.gameLevel(), fallback);
    }

    private void submitPlan(PlayerContext context, BlockPos startFeet, long gameTick) {
        cancelPendingPlan();
        NavWorldSnapshot snapshot = owner.capturer().capture(
                context, startFeet, target.sacred(), stallTracker.temporaryObstacles());
        NavWalkApi.WalkPlayerSensor sensor = owner.sensor();
        boolean hasScaffold = sensor.hasScaffoldBlocks(context, owner.itemsToKeep());
        NavPlanRequest request = NavPlanRequest.of(target, startFeet, permit)
                .withScaffoldBlocks(hasScaffold)
                .withFallDamage(sensor.fallDamage(context), sensor.maxHealth(context))
                .withAirBudget(sensor.airSupply(context), airBudget.airPerTick())
                .withFlyUp(sensor.flyUpCapability(context))
                .withLanding(sensor.landingCapability(context, permit.mayUseLandingAids()));
        planningSinceTick = gameTick;
        pendingPlan = owner.scheduler().submit(() -> owner.planner().plan(snapshot, request));
    }

    private void pollPendingPlan(PlayerContext context, BlockPos feet, Vec3 position,
                                 boolean onGround, boolean inWater, long gameTick) {
        if (pendingPlan == null || !pendingPlan.isDone()) return;
        NavPlanPool.PlanTicket finished = pendingPlan;
        pendingPlan = null;
        if (finished.isCancelled()) return;

        Throwable error = finished.pollFailure();
        if (error != null) {
            settleFailed(context, feet, Problem.of(Problem.Kind.INTERNAL_ERROR,
                    "寻路后台算路出错：" + error.getMessage(), null), false);
            return;
        }
        NavPlan plan = finished.pollResult();
        if (plan == null) return;
        applyCompletedPlan(context, plan, feet, position, onGround, inWater, gameTick);
    }

    private void applyCompletedPlan(PlayerContext context, NavPlan plan, BlockPos feet, Vec3 position,
                                    boolean onGround, boolean inWater, long gameTick) {
        planningSinceTick = Long.MIN_VALUE;
        switch (plan.status()) {
            case ALREADY_AT_GOAL -> {
                if (WalkArrival.reached(target.goal(), feet, onGround, inWater)) {
                    settleArrived(context, feet);
                } else {
                    // 脚位已在目标格但尚未落地：保持停步等身体落稳。
                    if (context.player() != null) context.input().halt(context.player());
                    report = WalkReport.onTheWay(feet, crossedWater);
                }
            }
            case COMPLETE, PARTIAL -> {
                resetUnsettledRetry();
                if (plan.isComplete()) {
                    stallTracker.resetPartialWatch();
                }
                if (plan.moves().isEmpty()) {
                    if (WalkArrival.reached(target.goal(), feet, onGround, inWater)) {
                        settleArrived(context, feet);
                    }
                    return;
                }
                activePlan = plan;
                stepIndex = 0;
                beginCurrentStep();
                stallTracker.confirmProgress(position, gameTick);
                report = WalkReport.onTheWay(feet, crossedWater);
            }
            case UNREACHABLE -> {
                if (!onGround && !inWater && unsettledNoRouteRetries < UNSETTLED_NO_ROUTE_RETRIES) {
                    // 刚起跳或落地瞬间无路：先等待角色落回地面、脚位变化或短暂退避后再重试，不在半空连刻白采快照。
                    unsettledNoRouteRetries++;
                    unsettledRetryAtTick = gameTick + UNSETTLED_RETRY_WAIT_TICKS;
                    unsettledFeet = feet;
                    report = WalkReport.planning();
                    return;
                }
                String detail = plan.failureReason() == NavPlan.FailureReason.ENCLOSED
                        ? "周围被不可通行或受保护方块封死，没有能走到目标的路线"
                        : "从当前位置算不出通往目标的可行路线";
                settleFailedNoRoute(context, feet, Problem.of(Problem.Kind.UNREACHABLE,
                        noRouteBlockedMessage(context, detail), null));
            }
        }
    }

    private void resetUnsettledRetry() {
        unsettledNoRouteRetries = 0;
        unsettledRetryAtTick = Long.MIN_VALUE;
        unsettledFeet = null;
    }

    private void beginCurrentStep() {
        NavMove current = activePlan.moves().get(stepIndex);
        NavMove next = stepIndex + 1 < activePlan.moves().size() ? activePlan.moves().get(stepIndex + 1) : null;
        boolean lastOfComplete = activePlan.isComplete() && stepIndex == activePlan.moves().size() - 1;
        stepDriver.beginMove(current, next, lastOfComplete, activePlan.waypoints(), stepIndex + 1);
    }

    private boolean shouldKeepCurrentPlan(GoalCompiler.Compiled previous, GoalCompiler.Compiled next) {
        if (activePlan == null || activePlan.moves().isEmpty() || lastFeet == null) return false;
        BlockPos end = activePlan.end();
        if (next.goal().isAt(end)) return true;
        double oldH = next.goal().progressHeuristic(lastFeet);
        double endH = next.goal().progressHeuristic(end);
        boolean closerAtEnd = endH < oldH - 0.5;
        boolean targetNearOld = previous.goal().center().distSqr(next.goal().center()) <= RETARGET_KEEP_DISTANCE_SQR;
        return closerAtEnd && targetNearOld;
    }

    private boolean isSafeToStop(PlayerContext context) {
        if (context == null) return true;
        if (coordinators.landingInProgress()) return false;
        if (stepDriver.isMidAirUnsafe(context)) return false;
        return owner.sensor().onGround(context) || owner.sensor().inWater(context);
    }

    private void settleArrived(PlayerContext context, BlockPos feet) {
        finishRunResources(context, "已到达目标");
        report = WalkReport.arrived(feet, crossedWater);
        owner.releaseOrDrop(this);
    }

    private void settleStopped(PlayerContext context, BlockPos feet) {
        finishRunResources(context, "走到安全停下");
        report = stops.stoppedReport(feet, crossedWater);
        owner.releaseOrDrop(this);
    }

    private void settleFailedNoRoute(PlayerContext context, BlockPos feet, Problem problem) {
        settleFailed(context, feet, coordinators.enrichUnreachable(problem), true);
    }

    private void settleFailed(PlayerContext context, BlockPos feet, Problem problem, boolean noRoute) {
        finishRunResources(context, "走到失败收场");
        report = noRoute
                ? WalkReport.failedNoRoute(problem, feet, crossedWater)
                : WalkReport.failed(problem, feet, crossedWater);
        owner.releaseOrDrop(this);
    }

    private void finishRunResources(PlayerContext context, String reason) {
        cancelPendingPlan();
        stepDriver.stopSubActions();
        stepDriver.resetCourse();
        coordinators.stopAll(context, reason, placedBlocks);
        activePlan = null;
        stepIndex = 0;
        breathAscentActive = false;
        breathAscentTicks = 0;
        releasePlayerInput(context);
    }

    private void cancelPendingPlan() {
        if (pendingPlan != null) {
            pendingPlan.cancel();
            pendingPlan = null;
        }
    }

    private static void releasePlayerInput(PlayerContext context) {
        if (context == null || context.input() == null) return;
        if (context.player() != null) {
            context.input().releaseAll(context.player());
        } else {
            context.input().releaseAll();
        }
    }
}
