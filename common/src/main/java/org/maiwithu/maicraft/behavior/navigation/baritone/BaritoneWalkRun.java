// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation.baritone;

import baritone.api.IBaritone;
import baritone.api.event.events.PathEvent;
import baritone.api.event.events.TickEvent;
import baritone.api.event.events.type.EventState;
import baritone.api.utils.IInputOverrideHandler;
import it.unimi.dsi.fastutil.longs.LongSet;
import baritone.api.utils.input.Input;
import baritone.behavior.PathingBehavior;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.maiwithu.maicraft.behavior.inventory.hands.ClientMovesToMainhand;
import org.maiwithu.maicraft.behavior.navigation.TerrainPermit;
import org.maiwithu.maicraft.behavior.survival.SurvivalSituation;
import org.maiwithu.maicraft.behavior.survival.breath.UnderwaterWalkBudget;
import org.maiwithu.maicraft.behavior.navigation.WalkReport;
import org.maiwithu.maicraft.behavior.navigation.WalkRun;
import org.maiwithu.maicraft.behavior.navigation.util.BlockPassability;
import org.maiwithu.maicraft.behavior.navigation.calc.NavGoal;
import org.maiwithu.maicraft.behavior.navigation.goal.GoalCompiler;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.game.player.PlayerInput;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.Interruptibility;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.kernel.result.Problem;

/**
 * 一次走到目标在内嵌 Baritone 上的运行：每刻推进引擎的计算、读回路线与进度，
 * 把引擎请求的按键合成角色的移动与跳跃输入，并按身体的真实状态判断到达、
 * 泅渡与停稳。停下分两步——先记下请求，身体落回地面才取消路线并交出身体；
 * 路线走不过去或长时间没有真实进展时如实失败，不冒充到达。
 */
final class BaritoneWalkRun implements WalkRun {

    private static final Logger LOG = LoggerFactory.getLogger(BaritoneWalkRun.class);

    /**
     * 在路上连续这么多个游戏刻没有四分之一格的位移，就承认走不下去。比执行段单步超时（预计耗时再加 100 刻）长：
     * 先让执行段放弃这一步、由卡住记忆切门或绕开，再轮到这里判走不通。
     */
    private static final int STALL_LIMIT_TICKS = 200;

    private final BaritoneInternals owner;
    // 目标、引擎目标与只读复算跟着"走着换目标点"一起换：跟人走时人在动，到没到要按他此刻的位置判。
    private GoalCompiler.Compiled target;
    private final TerrainPermit permit;
    private NavGoal goal;
    private MaiCraftGoalAdapter engineGoal;
    // 逐刻判断必须拿到真实目标才能建：字段初始化会抢在构造赋值之前跑，拿到空目标，
    // 所以上路运行挪进构造函数、在目标赋值之后再建。
    private final WalkRunProgress progress;
    private final NavigationProgress displacement = new NavigationProgress();
    private final NavigationDispatchWatchdog dispatch = new NavigationDispatchWatchdog();
    /** 这段路垫上的临时方块；逐格进结算结果，不自动收回。 */
    private final List<BlockPos> placements = new ArrayList<>();
    /** 引擎在路上按下的左右键：挖开挡路的、垫方块、开门，都经它交给原生交互并等确认。 */
    private final EngineClicks clicks;
    /** 走路镜头的航向：偏差大才转、小修正不动、每刻最多转几度，不逐格点头。 */
    private final NavigationCameraCourse course = new NavigationCameraCourse();
    /** 共用的换手：垫料只在主背包时经背包界面挪到快捷栏，引擎才垫得上。 */
    private final ClientMovesToMainhand hands = new ClientMovesToMainhand(() -> this.lastContext);
    /** 走路途中往快捷栏挪垫料、挪挖路的工具。 */
    private final HotbarStaging staging;
    /** 走路途中收拾随身装备：飞上去前开喷气背包、平常关误开的。 */
    private final WalkGear gear;
    /** 会摔伤的一跳靠什么接住：出发点备料、空中放下、落地收回；意外掉下去就地接手。 */
    private final WalkLanding landing = new WalkLanding();
    /** 不许挖时走不通的只读复算："假如允许挖垫有没有路、要动哪些格"，只进说明不执行。 */
    private TerrainProbe probe;
    private boolean sprintAllowed = true; // 这一趟能不能疾跑：跟人快追上时关掉，免得冲过头撞上去
    private final SprintBreaks sprintBreaks = new SprintBreaks(); // 疾跑断开的诊断：视野一缩一放时分清是谁断的
    /** 卡坑自动脱困：没路又困在坑里时按"搭 → 挖"临时升许可，出坑降回。 */
    private final TrapEscape escape;
    /** 被困在自己家里时的出路：只水平拆开一两格墙出去，出来补回。 */
    private final HomeWayOut homeWayOut = new HomeWayOut();
    /** 人按 F8 收回角色时路线被撤了：交回后第一刻重新算路、进展计时重新起算。 */
    private boolean routeDropped;
    /** 最近一刻的角色上下文；暂停、放弃时用它停挖、交还没等到确认的右键。 */
    private PlayerContext lastContext;
    /** 最近一刻身体停得下来没有：站在地上或水里、引擎这一步能停（不在跳、不在搭桥柱跳的半截）。 */
    private boolean safeToPause;
    /** 这一趟在哪些面前格反复卡住：第一次先切途经的门，第二次列为障碍绕开，障碍用完才如实走不通。 */
    private final NavigationStallMemory stalls = new NavigationStallMemory();
    /** 路线前方被正在动的东西挡着时原地等它过去。 */
    private final MovingObstacleWait obstacleWait = new MovingObstacleWait();
    /** 刚从停稳里续走：下一刻驱动时进展计时重新起算、按原目标重新算路。 */
    private boolean resumed;
    /** 只有半截路时看人有没有离目标更近：持续没更近就交还上层收场或换个去处（上限随长途/局部靠近场景定）。 */
    private final PartialRouteWatch partialRoute;
    /** 水下呼吸预算是在数还是让开：情形变了记一行调试日志。 */
    private final UnderwaterBudgetNotes underwaterNotes = new UnderwaterBudgetNotes();
    /** 刚列了新障碍、还没能安全撤路线：落地站稳后重算一次绕行。 */
    private boolean replanWhenSafe;
    /** 算路时长上限：连续算路太久仍没有可走的路线就如实收场，不让调用方把死掉的算路当成还在算。 */
    private final PlanningCeiling planningCeiling = new PlanningCeiling();
    /** 引擎本刻请求的按键是否读出来过；用于区分排队与真正在走。 */
    private boolean engineFailedPath;
    private boolean activated;
    private boolean abandoned;
    /** 最近一次被推进的客户端刻：拥有身体却连续几刻没人推进，说明它的任务被暂停或已丢下它。 */
    private long lastDrivenTick = Long.MIN_VALUE;

    /** 连续这么多刻没人推进，就把身体让给排队的运行。 */
    private static final long IDLE_BEFORE_YIELD_TICKS = 2;

    BaritoneWalkRun(BaritoneInternals owner, GoalCompiler.Compiled target, TerrainPermit permit) {
        this(owner, target, permit, PartialRouteWatch.LIMIT_TICKS);
    }

    BaritoneWalkRun(BaritoneInternals owner, GoalCompiler.Compiled target, TerrainPermit permit, int partialRouteLimitTicks) {
        this.owner = owner;
        this.clicks = new EngineClicks(owner.digTools());
        this.target = target;
        this.permit = permit;
        this.goal = target.goal();
        this.partialRoute = new PartialRouteWatch(partialRouteLimitTicks);
        // 引擎目标带着现场读格：要求站实的目标搜索时就要干地终点，引擎别在水面上收线。
        this.engineGoal = new MaiCraftGoalAdapter(goal, () -> lastContext == null ? null : lastContext.level());
        this.progress = new WalkRunProgress(goal, owner.suicideWayOut());
        this.probe = new TerrainProbe(engineGoal, permit);
        this.escape = new TrapEscape(permit, owner.events(), owner.suicideWayOut());
        this.gear = new WalkGear(owner);
        this.staging = new HotbarStaging(owner, hands, new HotbarStaging.Run() {
            @Override public boolean done() { return progress.done(); }
            @Override public void fail(Problem problem, BlockPos feet) { progress.fail(problem, feet); }
            @Override public void standingStill(long clientTick) { holdProgress(clientTick); }
        });
    }

    NavGoal goal() { return goal; }
    /** 此刻生效的地形许可：卡坑脱困中是临时升过的那一档。 */
    TerrainPermit permit() { return escape.effective(); }
    /** 这段路的卡坑脱困：每次的经过、挖开的别人的方块、此刻放没放开别人的普通方块。 */
    TrapEscape escape() { return escape; }
    // 被困在家里正拆墙出去时，家里四周的外壳也算这一趟的保护格：只许挖选中的那一两格。
    LongSet sacredCells() { return homeWayOut.withShell(target.sacred()); }
    /** 被困在家里选中要拆的那一两格墙；没在拆为空。 */
    LongSet breakableCells() { return homeWayOut.breakable(); }
    /** 身体不许进的格子：这一趟卡住两次被列为障碍的面前格。 */
    LongSet noEntryCells() { return stalls.obstacles(); }
    /** 卡住后为这扇门（下半格）登记的目标开关状态；没有登记为 null，按门板朝向判断。 */
    Boolean passageOpen(BlockPos passage) { return stalls.wantOpen(passage); }

    /**
     * 记下这段路上自己垫的一格：只有右键得到游戏确认、那一格确实长出了方块才记。
     * 垫了什么如实进结算结果，收不收回由 LLM 决定。
     */
    private void recordPlaced(BlockPos position) {
        if (escape.effective().changes() == Permissions.BlockChanges.NONE) return;
        // 从家里拆墙出来后补回去的那几格是墙，不算垫路：补墙的确认晚到时会落到这里。
        if (homeWayOut.refilledWall(position)) return;
        escape.notePlaced();
        if (!placements.contains(position)) {
            placements.add(position.immutable());
        }
    }

    /** 这段路为开路挖掉的方块："x, y, z 的 方块ID"。 */
    List<String> broken() { return clicks.brokenSoFar(); }

    /** 这段路垫上的方块格子。 */
    List<BlockPos> placements() {
        // 落地救援放下后没收回、留在原地的也算这段路改过的格子。
        List<BlockPos> all = new ArrayList<>(placements);
        all.addAll(landing.leftInPlace());
        return all;
    }

    /** 这段路上每次落地救援的经过：放了什么、收没收回、掉没掉血。 */
    List<String> landings() { return landing.notes(); }
    /** 落地救援正在进行：寻路引擎的通用超时不能把它丢下。 */
    boolean landingInProgress() { return landing.inProgress(); }

    /** 上路：把目标交给引擎并让它开始第一次算路。 */
    void activate(PlayerContext context) {
        activated = true;
        owner.pathing().forceCancel();
        owner.engine().getCustomGoalProcess().setGoalAndPath(engineGoal);
    }

    /** 仍在排队：还没有身体，如实报告正在算路。 */
    void observeQueued() {
        if (abandoned && !progress.done()) {
            progress.fail(Problem.of(Problem.Kind.STUCK, "排队等待上路时被更新的走到请求取代", null), null);
        }
    }

    /** 这一刻有人推进它。 */
    void markDriven(long clientTick) { lastDrivenTick = clientTick; }
    /** 拥有身体却已经连续几刻没人推进：任务被生存需求暂停，或调用方没收尾就丢下了它。 */
    boolean idleAt(long clientTick) { return clientTick - lastDrivenTick >= IDLE_BEFORE_YIELD_TICKS; }

    /**
     * 把身体让给排队的运行：按"已停下"结算，松开引擎。被暂停的任务恢复后让运行从原地接着走；
     * 没人再管的运行就此结束，不再挡住后面所有的走到。
     * 交出身体放在 finally 里：结算出了岔子也必须交出去，否则这个运行永远占着身体，
     * 之后每一次走到都会撞上同一个岔子、全部走不了，只能重启游戏。
     *
     * @param now 接手的那个运行这一刻的角色上下文：还没迈步的运行用它读交出时脚下的格子
     */
    void yieldPlayer(PlayerContext now) {
        try {
            clicks.stop(lastContext != null ? lastContext : now);
            progress.stopWhereLastSeen(feetOf(now));
        } finally {
            owner.release(this);
            finishEngine(owner.engine(), owner.pathing());
        }
    }

    // 角色此刻的脚位，和寻路引擎同一个口径：站在床、下半台阶、灵魂沙上算上面那一格，到没到、停在哪都按它；不在世界里为 null。
    private static BlockPos feetOf(PlayerContext context) {
        LocalPlayer player = context == null ? null : context.localPlayer();
        return player == null ? null : BlockPassability.playerFeet(player.level(), player.getX(), player.getY(), player.getZ());
    }

    /** 排队期间被更新的请求顶掉：结算自己，不再占队位。 */
    void abandon() {
        abandoned = true;
        owner.dropQueued(this);
        observeQueued();
    }

    private void onEnginePathEvent(PathEvent event) {
        if (event == PathEvent.CALC_FAILED || event == PathEvent.NEXT_CALC_FAILED) {
            engineFailedPath = true;
        }
    }

    void onPathEvent(PathEvent event) {
        onEnginePathEvent(event);
    }

    @Override
    public WalkReport report() {
        return progress.report();
    }

    // 走着换目标点：结算了、被顶掉的不换；排队的与停稳的都只换目标（停稳的续走时按新目标上路）；
    // 正在走的交给引擎的追踪入口，旧路线还在往新目标靠近就接着走。
    // 人按 F8 收回、正在停下时不碰引擎，交回后重新算路或停稳结算都用新目标。
    @Override
    public boolean retarget(GoalCompiler.Compiled next) {
        if (abandoned) return false;
        var state = progress.report().state();
        if (state == WalkReport.State.ARRIVED || state == WalkReport.State.FAILED) return false;
        target = next;
        goal = next.goal();
        engineGoal = new MaiCraftGoalAdapter(goal, () -> lastContext == null ? null : lastContext.level());
        partialRoute.reset();
        displacement.resetPacing(); // 换目标后从新目标重算折返圈，免得跟人绕圈被误判折返
        planningCeiling.restart();
        progress.retarget(goal);
        probe.cancel();
        probe = new TerrainProbe(engineGoal, permit);
        if (activated && owner.owns(this) && !routeDropped && !progress.stopRequested()) {
            NavigationProtection.install(sacredCells(), noEntryCells(), Integer.MIN_VALUE, escape.throughOthers(),
                    breakableCells());
            owner.engine().getCustomGoalProcess().updateGoalAndPath(engineGoal);
        }
        return true;
    }

    @Override public void allowSprint(boolean allowed) { sprintAllowed = allowed; }

    // 已停稳的运行从原地接着走：收回停下请求、重新排队等身体，等到了从身体此刻站的地方按原目标重新算路。
    // 停下的路上垫过的方块与卡住记忆都留着：垫块清单要连成完整一段行程，列过的障碍照样绕开。
    @Override
    public boolean resume() {
        // 只有停稳的运行续得上：到达与走不通是结论，还在走的运行不用续，被顶掉的运行已经交了队位。
        if (abandoned || progress.report().state() != WalkReport.State.STOPPED) return false;
        resumed = true;
        progress.resume();
        owner.resume(this);
        return true;
    }

    @Override
    public boolean stop() {
        progress.requestStop();
        // 只有身体落地站稳后才算停住；此刻是否停稳看最近的走到情况。
        return progress.done() && progress.report().state() == WalkReport.State.STOPPED;
    }

    // 被叫先到安全处再停（暂停、取消目标，不急的需求一直等不到空当）：身体在空中、正在跳、正踩在搭桥柱跳的半截，
    // 就请求停下但不松手，调用方照常推进，沿路线走到落地站稳再撤路线、按"已停下"结算；站在地上或水里现在就能停。
    @Override public boolean stopSafely() {
        if (interruptibility() != Interruptibility.UNSAFE_TO_STOP) return false;
        progress.requestStop();
        return true;
    }

    // 停稳了没有：没请求过停下，或者请求过、已经落地按"已停下"结算（或这一趟已经走到、走不通）。
    @Override public boolean stoppedSafely() { return !progress.stopRequested() || progress.done(); }

    @Override
    public ActionStatus tick(TickContext tick) {
        // 排队、上路与身体驱动都由实现方统一裁决；这里只根据最近一刻的情况回答动作状态。
        owner.drive(this, tick.player());
        var report = progress.report();
        return switch (report.state()) {
            case ARRIVED, STOPPED -> ActionStatus.done();
            case FAILED -> ActionStatus.failed(report.problem());
            default -> ActionStatus.running();
        };
    }

    void drivePlayer(PlayerContext context) {
        lastContext = context;
        LocalPlayer player = context.localPlayer();
        // 每刻先读回上一刻的按键原版结算成什么样：我们按着疾跑、原版却停了，记下是撞墙、饿了还是别的。
        sprintBreaks.read(new SprintBreaks.Reading(player.isSprinting(), player.horizontalCollision, player.minorHorizontalCollision,
                player.getFoodData().getFoodLevel(), player.isUsingItem(), player.isInWater()), context.clientTick())
                .ifPresent(line -> LOG.debug("[maicraft-path] {}，在 {}", line, player.blockPosition().toShortString()));
        if (resumed) {
            // 刚从停稳里续走：这一刻按原目标重新上路，进展计时重新起算，停半路的旧路线与等待作废。
            resumed = false;
            replannedFrom(context.clientTick());
            partialRoute.reset("续走", context.clientTick(), player.blockPosition());
            transientRetries = 0;
            replanWhenSafe = false;
        }
        var pathing = owner.pathing();
        IBaritone engine = owner.engine();
        resumeAfterHuman(engine, context);
        if (tendingGear(context, player, pathing, engine)) return; // 喷气背包：飞上去前开好、平常误开的关上
        if (staging.scaffold(context, player, pathing, engine)) return; // 垫料只在主背包：先挪到快捷栏再走
        if (staging.tool(context, player, pathing, engine)) return; // 挖路的镐只在主背包：先挪到快捷栏再挖
        if (landingHolds(context, player, pathing, engine)) return; // 落地救援占着身体：出发前备料、落地后收回
        if (waitsForMovingObstacle(context, player, pathing, engine)) return; // 前方有正在动的东西：原地等它过去
        // 从家里拆墙出来了：停下把墙补回去，补完按原目标接着走；被叫停就不再补，照常按停下收场。
        if (homeWayOut.holdsPlayer(context, player, clicks, hands, owner, displacement, progress.stopRequested(),
                () -> resumeAfterRefill(engine, context))) {
            partialRoute.hold(context.clientTick());
            return;
        }
        boolean routePresent = pathing.getCurrent() != null;
        boolean calculating = pathing.getInProgress().isPresent();

        // 引擎的搜索与路线核对在后台线程之外还依赖本刻的事件推进；先推进再读回。
        var events = TickEvent.createNextProvider();
        engine.getGameEventHandler().onTick(events.apply(EventState.PRE, TickEvent.Type.IN));
        engine.getGameEventHandler().onPostTick(events.apply(EventState.POST, TickEvent.Type.IN));

        routePresent = pathing.getCurrent() != null;
        calculating = pathing.getInProgress().isPresent();
        BlockPos feet = feetOf(context);
        handleStall(pathing, engine, context.level(), feet);
        restoreAfterEscape(context, player, feet);
        boolean onGround = player.onGround();
        boolean inWater = player.isInWater();

        // 引擎这次没算出路线时先看是不是程序出错：程序出错不做只读复算、不升级脱困，直接按程序出错收场。
        String calcError = engineFailedPath && !routePresent ? pathing.calculationFailure() : null;
        boolean noPath = calcError != null || concludeNoPath(engine, routePresent, feet, context.clientTick());
        // 引擎定案"没有路"这一刻记一行诊断（目标格、起点、定案前现场重算几次、许可档=搜索含不含挖垫、脱困是否升到头；只许挖垫时复算的挖垫明细走问题说明）：实机砌筑对高处站位大量判"没有路"而事件里查不到缘由，对着这行查搜索当时的处境。
        if (noPath && calcError == null) LOG.debug("[maicraft-path] 定案没有能走到目标的路线：目标 {}，起点 {}，现场重算 {} 次，许可 {}，脱困{}",
                goal.center().toShortString(), feet.toShortString(), transientRetries, permit.changes(), escape.active() ? "已升到头仍没有路" : "未升格");
        watchProgress(context, player, engine, routePresent, calculating || probe.waiting(), feet);
        progress.observe(new WalkRunProgress.Observation(
                feet, onGround, inWater, routePresent, calculating, noPath, calcError));
        // 行走段的自我保护闸：算路超上限如实收场、水下按呼吸预算放弃上浮（见 WalkSurvivalGuards）。
        WalkSurvivalGuards.guard(progress, planningCeiling, underwaterNotes, context, player, pathing, feet,
                onGround, inWater, calculating);
        safeToPause = (onGround || inWater) && pathing.isSafeToCancel();

        // 走不通：把起点几格、垫料、许可与附近岩浆补进问题，LLM 据此调整；程序出错不补现场，免得把程序问题说成地形问题。
        // 脱困没出去的再补一句身边坑壁是什么、为什么没挖开、还剩哪条出路。
        var spare = owner.spareScaffold(player);
        progress.explainFailure(problem -> problem.kind() == Problem.Kind.INTERNAL_ERROR ? problem
                : WalkFailureFacts.enrich(homeWayOut.explain(escape.explain(probe.explain(problem, !spare.isEmpty(),
                        owner -> TrapEscape.nameOf(owner, context)), () -> TrapWalls.around(context, feet),
                        () -> trappedHere(feet), !spare.isEmpty()), TrapWalls.around(context, feet)
                        .describe(permit.changes(), !spare.isEmpty())), context.level(), player, permit, spare));
        if (progress.done()) {
            finishRun(context, player, engine, pathing);
            return;
        }
        steer(context, player, engine, pathing, routePresent, calculating);
        engineFailedPath = false;
    }

    // 取走执行段这一刻记下的卡住位置交给卡住记忆；刚列了新障碍的，落地站稳后撤掉旧路线按新的禁入格重算绕行。
    private void handleStall(PathingBehavior pathing, IBaritone engine, ClientLevel level, BlockPos feet) {
        MovementStall stall = pathing.consumeStall();
        if (stall != null) {
            onMovementStalled(stall, level, feet, engine.getPlayerContext().player());
        }
        if (replanWhenSafe && pathing.isSafeToCancel()) {
            replanWhenSafe = false;
            displacement.resetPacing();
            partialRoute.reset();
            pathing.forceCancel();
            engine.getCustomGoalProcess().setGoalAndPath(engineGoal);
        }
    }

    // 执行段放弃了一步：同一面前格第一次卡住，先切换这一步途经的门（没有门就原样重试）；
    // 第二次仍卡住就把面前格及挡路实体足迹列为障碍、重算绕行；障碍用完就如实走不通。整个过程不额外挖也不额外放。
    private void onMovementStalled(MovementStall stall, ClientLevel level, BlockPos feet, LocalPlayer player) {
        if (stall.front() == null || progress.done() || level == null) return;
        NavigationStallMemory.Stalled seen = NavigationStallMemory.read(stall, level, feet, player, stalls::wantOpen);
        BlockPos front = stall.front();
        BlockPos passage = seen.passage();
        boolean open = seen.open();
        Map<String, Object> facts = seen.facts();
        // 这一格这次卡住会被算数（不是已经列了障碍、正等重算的那格）：换个办法重来，算一次真实进展。
        boolean counted = !stalls.obstacles().contains(front.asLong());
        NavigationStallMemory.Decision decision = stalls.observe(front, seen.footprint(), passage, open, facts);
        if (counted && decision != NavigationStallMemory.Decision.EXHAUSTED) {
            displacement.confirm(lastDrivenTick);
        }
        switch (decision) {
            case RETRY -> LOG.info("[maicraft-path] 在 {} 前卡住了一次，原样再试；{}", front.toShortString(), facts);
            case TOGGLE_PASSAGE -> LOG.info("[maicraft-path] 在 {} 前卡住了，先把门 {} 切到 open={} 再试",
                    front.toShortString(), passage.toShortString(), open);
            case OBSTACLE -> {
                LOG.warn("[maicraft-path] 在 {} 前卡住了 {} 次，列为障碍重算绕行；{}",
                        front.toShortString(), NavigationStallMemory.ATTEMPTS, facts);
                NavigationProtection.install(sacredCells(), noEntryCells(), Integer.MIN_VALUE, escape.throughOthers(),
                        breakableCells());
                replanWhenSafe = true;
            }
            case EXHAUSTED -> progress.fail(Problem.of(Problem.Kind.STUCK,
                    "在 " + front.toShortString() + " 前又卡住了，已经绕开了 " + NavigationStallMemory.MAX_OBSTACLES
                            + " 个卡住的格子 " + stalls.obstacleCells() + "，路上没挖也没垫",
                    "看看那几格挡着什么，或者把 change_blocks 放开再走"), feet);
        }
    }

    // 引擎按着左右键时真的去挖、去点：挖开一格、垫上一块都算真实进展，挖掘推进中也不算原地卡住，
    // 免得挖一块硬石头的工夫就被"长时间没有位移"判成走不下去。
    private void workBlocks(PlayerContext context, IInputOverrideHandler input) {
        boolean left = input.isInputForcedDown(Input.CLICK_LEFT);
        boolean right = input.isInputForcedDown(Input.CLICK_RIGHT);
        // 镜头还没转到引擎要的瞄点就不下手：准星路过的别的格不能挖、不能点。
        boolean aimed = owner.precisionAimSettled(context.localPlayer(), context.clientTick());
        // 被困挖别人的方块：挖之前趁方块还在问好是谁放的；挖开一格记进脱困的账，挖到一趟的上限就收回放开、重新算路。
        BlockPos digging = context.level() == null ? null : clicks.digging();
        escape.watchDigging(digging, digging == null ? null : context.level().getBlockState(digging), context);
        EngineClicks.Doing doing = clicks.tick(context, left, right, aimed);
        clicks.takePlaced().ifPresent(this::recordPlaced);
        // 家里拆墙：真挖开了选中的那一格才记成拆了它（经过、补墙、拆了谁的都只算挖开的）。
        BlockPos broken = clicks.takeBroken().orElse(null);
        if (broken != null) homeWayOut.noteDug(broken);
        if (broken != null && escape.noteBroken(broken)) {
            owner.applyTerrain(this);
            replanWhenSafe = true;
        }
        if (doing != EngineClicks.Doing.NOTHING) {
            displacement.confirm(context.clientTick());
            partialRoute.hold(context.clientTick());
        }
    }

    // 合法停等（备料换手、落地救援、等移动障碍、收拾装备）：位移重算且顺延半截路起算刻，不扣走路耐心。
    private void holdProgress(long tick) {
        displacement.restart(tick);
        partialRoute.hold(tick);
    }

    // 一次自我修正的重新算路：位移、折返锚点、半截路与算路上限全部重新记账。
    private void replannedFrom(long tick) {
        displacement.restart(tick);
        planningCeiling.restart();
        partialRoute.reset();
    }

    // 人交回了角色：从当时的位置重新算路；人操作的那段不算"长时间没进展"。
    private void resumeAfterHuman(IBaritone engine, PlayerContext context) {
        if (!routeDropped) return;
        routeDropped = false;
        replannedFrom(context.clientTick());
        engine.getCustomGoalProcess().setGoalAndPath(engineGoal);
    }

    // 运行结束：停挖、交还没等到确认的右键，松开全部按键，把身体交回给下一个动作或玩家。
    private void finishRun(PlayerContext context, LocalPlayer player, IBaritone engine, PathingBehavior pathing) {
        clicks.stop(context);
        context.input().releaseAll(player);
        // 收场时还在脱困（挖出坑就走到了、没来得及看一眼）：把这次脱困的经过与挖了谁的方块结掉再交账。
        // 从家里拆墙出来还没补完就收场的，拆了哪格、补到哪一步照实记下。
        escape.finish(progress.report().state() == WalkReport.State.ARRIVED);
        escape.noteHome(homeWayOut.unfinishedStory(), homeWayOut.brokeOthers());
        sprintBreaks.summary().ifPresent(line -> LOG.info("[maicraft-path] {}", line)); // 这一趟疾跑断了几次、各为什么
        owner.release(this);
        finishEngine(engine, pathing);
    }

    // 按键合成：读引擎按下的方向、跳跃与潜行，交给角色输入入口；每刻续发，缺刻自动松键。
    // 空中落地救援在管这一掉时，按键与镜头归救援：往落点推、按它的意思潜行，镜头它自己转。
    private void steer(PlayerContext context, LocalPlayer player, IBaritone engine, PathingBehavior pathing,
                       boolean routePresent, boolean calculating) {
        IInputOverrideHandler input = engine.getInputOverrideHandler();
        PlayerInput playerInput = context.input();
        if (landing.steersAirborne()) {
            playerInput.applySteering(yaw -> landing.airborneMovement(context, yaw), player.getYRot(),
                    context.clientTick());
            workBlocks(context, input);
            return;
        }
        applyEngineInput(context, player, playerInput, input, pathing, routePresent, calculating);
        boolean sprint = WalkSprint.sprint(input, pathing, sprintAllowed);
        course.alongRoute(pathing, playerInput, context, player, routePresent, sprint);
        workBlocks(context, input);
    }

    // 引擎按下的方向、跳跃与潜行合成给输入入口；路线在手而引擎本刻没按键时保持站立、按住路线朝向。
    private void applyEngineInput(PlayerContext context, LocalPlayer player, PlayerInput playerInput,
                                  IInputOverrideHandler input, PathingBehavior pathing,
                                  boolean routePresent, boolean calculating) {
        PlayerInput.Movement movement = EngineKeys.movement(input, pathing, sprintAllowed, routePresent, calculating,
                player != null && player.isPassenger());
        if (movement == null) return;
        playerInput.applyNavigationMovement(movement, context.clientTick());
        // 上一刻按着疾跑、这一刻不按了：记下是没按前进、引擎这一步不要跑，还是调用方不让跑。
        sprintBreaks.commanded(new SprintBreaks.Command(movement.forward(), movement.sprinting(),
                WalkSprint.engineWants(input, pathing), WalkSprint.step(pathing)), context.clientTick())
                .ifPresent(line -> LOG.debug("[maicraft-path] {}", line));
    }

    // 落地救援这一刻占不占身体：出发前备料、落地后收回时站定，引擎不推进（这几刻站着不算没进展）；
    // 出发前备不成就不往下跳，按危险如实结束这一趟。
    private boolean landingHolds(PlayerContext context, LocalPlayer player, PathingBehavior pathing,
                                 IBaritone engine) {
        return switch (landing.beforeEngine(context, player, pathing)) {
            case ENGINE -> false;
            case HOLD -> {
                holdProgress(context.clientTick());
                lastLandingHoldTick = context.clientTick();
                yield true;
            }
            case BLOCKED -> {
                progress.fail(Problem.of(Problem.Kind.DANGER, landing.blockedReason(),
                        "把落地要用的东西放进背包或快捷栏再走，或换一个不用往下跳的目标"), player.blockPosition());
                finishRun(context, player, engine, pathing);
                yield true;
            }
        };
    }

    // 路线前方 16 格被正在动的东西（转着的风车、开过来的火车）挡着：站稳、能停时原地等它过去，最多 5 秒，
    // 等的这几刻不算没有进展；等满了还挡着就交回引擎，引擎按碰撞里的障碍自己绕。
    private boolean waitsForMovingObstacle(PlayerContext context, LocalPlayer player, PathingBehavior pathing,
                                           IBaritone engine) {
        if (progress.stopRequested() || !obstacleWait.holdsRoute(context, owner.obstacles(), player, pathing, engine)) return false;
        holdProgress(context.clientTick());
        return true;
    }

    // 位移与派发观察用于卡住判断：位置累计变化算真实进展，原地踏步不算；搜索或复算在算时不算派发落空。
    private void watchProgress(PlayerContext context, LocalPlayer player, IBaritone engine, boolean routePresent,
                               boolean working, BlockPos feet) {
        Vec3 position = player.position();
        displacement.observe(position.x, position.y, position.z, context.clientTick(), routePresent);
        boolean progressed = displacement.recent(context.clientTick(), 1);
        var dispatchAction = dispatch.observe(context.clientTick(), true, routePresent || working, progressed);
        if (dispatchAction == NavigationDispatchWatchdog.Action.RESTART && !routePresent) {
            displacement.resetPacing();
            partialRoute.reset();
            engine.getCustomGoalProcess().setGoalAndPath(engineGoal);
        } else if (dispatchAction == NavigationDispatchWatchdog.Action.FAIL) {
            progress.fail(Problem.of(Problem.Kind.INTERNAL_ERROR, "寻路引擎长时间没有给出路线", null), feet);
        }
        if (progress.stopRequested() && displacement.stalledTicks(context.clientTick()) > STALL_LIMIT_TICKS
                && progress.report().state() == WalkReport.State.ON_THE_WAY) {
            progress.fail(Problem.of(Problem.Kind.STUCK, "停下的路上长时间没有进展", null), feet);
        } else if (!progress.stopRequested() && routePresent
                && displacement.stalledTicks(context.clientTick()) > STALL_LIMIT_TICKS) {
            progress.fail(Problem.of(Problem.Kind.STUCK, "沿路线行走时长时间没有进展", null), feet);
        } else if (!progress.stopRequested() && routePresent && displacement.pacing(context.clientTick())) {
            // 持路行走期间在原地两格小圈里水平往返折返超 8 秒：标成从这里到不了，交给靠近批删高处或合并余位。
            progress.failNoRoute(Problem.of(Problem.Kind.UNREACHABLE, "在原地小范围内反复往返折返，无法继续靠近目标", null), feet);
        } else if (!progress.stopRequested() && partialRouteStalled(engine, feet, context.clientTick())) {
            // 只有半截路且在当前场景上限内没离目标更近两格：标成从这里到不了，交还上层收场或换路。
            progress.failNoRoute(Problem.of(Problem.Kind.UNREACHABLE, "路线到不了目标，只能往那边走半截，持续没能离目标更近", null), feet);
        }
    }

    // 引擎手上这条路的终点不在目标里（半截路）：看离目标的估价有没有变小；整路到得了就从头算。
    private boolean partialRouteStalled(IBaritone engine, BlockPos feet, long tick) {
        var route = engine.getPathingBehavior().getCurrent();
        if (route == null) return false;
        if (route.getPath().getGoal().isInGoal(route.getPath().getDest())) {
            partialRoute.reset("有了到得了目标的整路", tick, feet);
            return false;
        }
        return partialRoute.watch(engineGoal.heuristic(feet.getX(), feet.getY(), feet.getZ()), tick, feet);
    }

    // 引擎说没有路：不许挖的先别认输，做一次"假如允许挖垫"的只读复算，等它回来再定——
    // 复算出不用改地形也有路就在原任务里重新算路，否则按走不通收场、把要动哪些格写进说明。
    // 复算期间引擎又给出了路线（看守重启了搜索），复算作废，照常走。
    /** 落地救援刚交还身体后这么久（刻）内算路失败，按一时现场重算。 */
    private static final long TRANSIENT_WINDOW_TICKS = 40;
    /** 一时现场最多重算几次。 */
    private static final int TRANSIENT_RETRIES = 3;
    private long lastLandingHoldTick = Long.MIN_VALUE / 2;
    private int transientRetries;

    private boolean concludeNoPath(IBaritone engine, boolean routePresent, BlockPos feet, long tick) {
        if (routePresent) {
            probe.cancel();
            return false;
        }
        if (!engineFailedPath && !probe.waiting()) return false;
        // 刚落地收完水、人还泡在自己放的水里那一两刻算的路常常失败（起点在水里、水正被舀走）：
        // 这是一时的现场，从站稳处重新算几次，不把整趟出行判成没有路（实机柱子上放水接住自己后，travel 当场失败）。
        LocalPlayer body = lastContext == null ? null : lastContext.localPlayer();
        boolean unsettled = tick - lastLandingHoldTick <= TRANSIENT_WINDOW_TICKS
                || body != null && (body.isInWater() || !body.onGround());
        if (engineFailedPath && unsettled && transientRetries < TRANSIENT_RETRIES) {
            transientRetries++;
            engineFailedPath = false;
            engine.getCustomGoalProcess().setGoalAndPath(engineGoal);
            replannedFrom(tick);
            return false;
        }
        // 卡在坑里：不等复算也不等 LLM 放宽许可，按"搭 → 挖"升一级重新算路；已经升到头还是没路就按走不通收场。
        if (!probe.waiting() && raiseToEscape(engine, feet, tick)) return false;
        if (escape.active()) return true;
        return switch (probe.step(engine, feet, tick, () -> trappedHere(feet))) {
            case NOT_NEEDED, CONCLUDED -> true;
            case WAITING -> false;
            case RESTART -> {
                engine.getCustomGoalProcess().setGoalAndPath(engineGoal);
                replannedFrom(tick);
                yield false;
            }
        };
    }

    // 升一级脱困：人困在封死的坑里时，只垫升到挖天然方块，能挖还出不去就放开别人放的普通方块；
    // 新开关与保护要求写进引擎、从原地重新算路。
    private boolean raiseToEscape(IBaritone engine, BlockPos feet, long tick) {
        // 被困在自己家里：不按坑里那样乱挖，只水平拆开选好的一两格墙出去（寻路不肯挖就换一面），拆不了就如实停下。
        if (homeWayOut.started() || NavigationProtection.atOwnHome(feet)) {
            if (permit.changes() == Permissions.BlockChanges.NONE || !trappedHere(feet)
                    || !homeWayOut.tryStart(lastContext, engine, feet, target.sacred())) return false;
            escape.raiseAtHome(feet, tick);
            LOG.info("在自己家里被围住（{}），水平拆开 {} 出去", feet.toShortString(), homeWayOut.breakable());
        } else if (!escape.raise(feet, () -> trappedHere(feet), tick)) {
            return false;
        }
        LOG.info("卡在坑里（{}），地形许可临时升到 {}{} 脱困", feet.toShortString(), escape.effective().changes(),
                escape.throughOthers() ? "，放开别人放的普通方块" : "");
        owner.applyTerrain(this);
        engineFailedPath = false;
        engine.getCustomGoalProcess().setGoalAndPath(engineGoal);
        replannedFrom(tick);
        return true;
    }

    // 家里拆开的墙补完了：记下经过，按原目标从这里重新上路。
    private void resumeAfterRefill(IBaritone engine, PlayerContext context) {
        escape.noteHome(homeWayOut.story(), homeWayOut.brokeOthers());
        engine.getCustomGoalProcess().setGoalAndPath(engineGoal);
        replannedFrom(context.clientTick());
    }

    // 此刻脚下这一格是不是困在封死的坑里；读不到现场按没困住算。
    private boolean trappedHere(BlockPos feet) {
        ClientLevel level = lastContext == null ? null : lastContext.level();
        LocalPlayer self = lastContext == null ? null : lastContext.localPlayer();
        return level != null && self != null && TrapCheck.trapped(new LiveTrapCells(level), feet, WalkDropPolicy.maxDrop(self));
    }

    // 脱困中隔几刻看一眼：站在地上、从这里只走已经出得去了，就降回任务原来的许可，站稳后按原许可重新算路。
    private void restoreAfterEscape(PlayerContext context, LocalPlayer player, BlockPos feet) {
        if (!escape.dueCheck(context.clientTick()) || !player.onGround() || context.level() == null) return;
        if (TrapCheck.trapped(new LiveTrapCells(context.level()), feet, WalkDropPolicy.maxDrop(player))) return;
        homeWayOut.exited(); // 从家里拆墙出来了：等人离开拆开的格子就停下补墙
        escape.restore();
        owner.applyTerrain(this);
        replanWhenSafe = true;
    }

    // 收拾随身装备（飞上去前开喷气背包、平常关误开的）：收拾的这几刻站定、引擎不推进，站着不算没进展；
    // 要飞上去却开不起来就按走不通收场，下一次算路换垫方块或绕路。
    private boolean tendingGear(PlayerContext context, LocalPlayer player, PathingBehavior pathing, IBaritone engine) {
        if (progress.done()) return false;
        switch (gear.tick(context, player, pathing, engine, staging.busy())) {
            case BUSY -> { holdProgress(context.clientTick()); return true; }
            case FINISHED -> holdProgress(context.clientTick());
            case FAILED -> {
                holdProgress(context.clientTick());
                progress.fail(gear.problem(), player.blockPosition());
            }
            case FREE -> { }
        }
        return false;
    }

    /**
     * 人按 F8 收回了角色：立刻撤掉路线、松开引擎按键、停挖，不让引擎自己的刻接着执行；
     * 这一趟不结算，人交回后从当时的位置重新算路接着走。
     */
    void dropRoute() {
        var pathing = owner.pathing();
        if (pathing != null) pathing.forceCancel();
        owner.engine().getInputOverrideHandler().clearAllKeys();
        clicks.stop(null);
        course.reset();
        // 挪垫料、挪工具挪到一半也放下：背包界面要是还开着，人自己关；交回后要用时重新看一遍再挪。
        staging.drop();
        gear.drop();
        probe.cancel();
        landing.stop(lastContext, "人接回了角色");
        routeDropped = true;
    }

    // 收掉引擎：叫停复算与落地救援，撤路线、松按键；路走完了（或这一趟被收掉），引擎留着的朝向也收掉，
    // 不收的话下一个动作按前进键会被拧回这趟路的方向。引擎还没起来时只叫停复算与落地救援。
    private void finishEngine(IBaritone engine, PathingBehavior pathing) {
        probe.cancel();
        landing.stop(lastContext, "这一趟走路结束了");
        if (pathing == null) return;
        pathing.forceCancel();
        engine.getInputOverrideHandler().clearAllKeys();
        owner.dropLookTarget();
        NavigationProtection.clear();
    }

    @Override
    public void pause() {
        // 生存需求打断：请求停下，安全时立刻撤路线、松开按键；停稳后这一趟按"已停下"结算，
        // 不会自己续上——调用方恢复时让运行从原地接着走（resume）。停下时人在水下快没气了，记一次为换气停下。
        progress.pause(WalkSurvivalGuards.outOfBreath(lastContext));
        clicks.stop(lastContext);
        var pathing = owner.pathing();
        if (activated && pathing != null && pathing.isSafeToCancel()) {
            pathing.forceCancel();
            owner.engine().getInputOverrideHandler().clearAllKeys();
            // 插进来的事（自卫挪步、换气上浮）按自己的朝向走：引擎留着的路线朝向一并收掉。
            owner.dropLookTarget();
        }
    }

    @Override
    public void close() {
        if (!progress.done()) {
            progress.fail(Problem.of(Problem.Kind.STUCK, "走到被任务放弃", null), null);
        }
        clicks.stop(lastContext);
        // 只收拾自己占着的引擎：已经交出身体、或还在排队的运行不能去撤别人正在走的路线。
        if (owner.owns(this)) {
            owner.release(this);
            finishEngine(owner.engine(), owner.pathing());
        } else {
            owner.dropQueued(this);
        }
    }

    @Override
    public Interruptibility interruptibility() {
        // 身体在空中、正在跳、正踩在搭桥柱跳的半截时停下不安全；落地站稳（或在水里）、引擎说这一步能停，
        // 就是正常干活：饿了、有怪靠近这类"尽快"的事能插进来，处理完接着走。原先只要路线还在就一律报不安全，
        // 整趟出行里只有"必须立刻"的事插得进来。
        var report = progress.report();
        if (progress.done()) return Interruptibility.BETWEEN_ACTIONS;
        if (report.state() != WalkReport.State.ON_THE_WAY) return Interruptibility.WORKING;
        return safeToPause ? Interruptibility.WORKING : Interruptibility.UNSAFE_TO_STOP;
    }

    @Override
    public String describe() {
        var report = progress.report();
        return switch (report.state()) {
            case PLANNING -> "正在算路（目标 " + goal.center().toShortString() + "）";
            case ON_THE_WAY -> "在路上，走向 " + goal.center().toShortString();
            case ARRIVED -> "已到达 " + goal.center().toShortString();
            case STOPPED -> "已停下" + (report.feet() != null ? "于 " + report.feet().toShortString() : "");
            case FAILED -> "走不下去：" + report.problem().message();
        };
    }
}
