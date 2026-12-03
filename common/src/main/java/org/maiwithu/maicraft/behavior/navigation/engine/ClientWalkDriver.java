// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation.engine;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.Block;

import org.maiwithu.maicraft.behavior.interaction.Interactions;
import org.maiwithu.maicraft.behavior.inventory.ItemsToKeep;
import org.maiwithu.maicraft.behavior.inventory.hands.MovesToMainhand;
import org.maiwithu.maicraft.behavior.landing.spi.FallBrake;
import org.maiwithu.maicraft.behavior.navigation.TerrainPermit;
import org.maiwithu.maicraft.behavior.navigation.WalkRun;
import org.maiwithu.maicraft.behavior.navigation.WalkTo;
import org.maiwithu.maicraft.behavior.navigation.debug.NavigationPathSnapshot;
import org.maiwithu.maicraft.behavior.navigation.goal.GoalCompiler;
import org.maiwithu.maicraft.behavior.navigation.spi.FlyUpGear;
import org.maiwithu.maicraft.behavior.navigation.spi.FlyUpGearSelector;
import org.maiwithu.maicraft.behavior.navigation.spi.NavSolidEntityObstacles;
import org.maiwithu.maicraft.behavior.navigation.spi.ObstacleSource;
import org.maiwithu.maicraft.behavior.navigation.spi.StowBeforeWalking;
import org.maiwithu.maicraft.behavior.permission.Protection;
import org.maiwithu.maicraft.behavior.survival.SuicideWayOut;
import org.maiwithu.maicraft.behavior.travel.settle.ReadsPlacedBlocks;
import org.maiwithu.maicraft.game.interaction.DigToolRule;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.event.TaskEventSink;

/**
 * 客户端全功能纯 {@code Level} 寻路驱动：实现 {@link WalkTo}、{@link ReadsPlacedBlocks} 与 {@link AutoCloseable}，
 * 聚合硬碰撞实体与联动移动结构避让、随身喷气背包飞升与收起、高空空中刹车与落地救援、
 * 平滑前瞻镜头、调试路径快照以及人工与自动化控制权无缝切换；运行互斥排班、
 * 实时传感器与快照采集均委托包内共用的一份实现。
 *
 * <p>本类完全构建在双端公共玩家行为层与游戏接口层之上，不导入任何客户端专有类或 Baritone 类型。
 */
public final class ClientWalkDriver implements WalkTo, ReadsPlacedBlocks, AutoCloseable {

    /** 客户端默认水平采集半径（格）。 */
    public static final int DEFAULT_HORIZONTAL_RADIUS = 32;
    /** 客户端默认向下采集高度（格），覆盖高空救援下落探测。 */
    public static final int DEFAULT_VERTICAL_DOWN = 32;
    /** 客户端默认向上采集高度（格），覆盖二十四格喷气背包飞升探测。 */
    public static final int DEFAULT_VERTICAL_UP = 24;

    private final Supplier<PlayerContext> contexts;
    private final NavPlanPool.PlanScheduler scheduler;
    private final NavRunScheduler runs;
    private final Supplier<NavWalkSeams.MoveStepDriver> stepDriverFactory;
    private final Supplier<NavRunCoordinators> coordinatorsFactory;

    private Supplier<List<StowBeforeWalking>> stows = List::of;
    private Supplier<List<FlyUpGear>> flyUps = List::of;
    private Supplier<List<FallBrake>> fallBrakes = List::of;
    private TaskEventSink events = TaskEventSink.NONE;
    private SuicideWayOut wayOut = SuicideWayOut.NONE;
    private boolean humanHolding;

    /** 创建标准客户端寻路驱动（内置独立有界守护算路池）。 */
    public ClientWalkDriver(Supplier<PlayerContext> contexts, WalkDriverDependencies dependencies) {
        this(contexts, dependencies, new NavPlanner(), new NavPlanPool().scheduler());
    }

    /** 创建可指定算路器与后台算路池的客户端寻路驱动。 */
    ClientWalkDriver(Supplier<PlayerContext> contexts, WalkDriverDependencies dependencies,
                            NavPlanner planner, NavPlanPool.PlanScheduler scheduler) {
        Objects.requireNonNull(dependencies, "dependencies");
        this.contexts = Objects.requireNonNull(contexts, "contexts");
        this.scheduler = Objects.requireNonNull(scheduler, "scheduler");
        Supplier<List<ObstacleSource>> combinedObstacles =
                () -> NavSolidEntityObstacles.prependTo(dependencies.obstacleSources().get());
        NavWalkSeams.StepTools stepperTools = new NavWalkSeams.StepTools(
                dependencies.interactions(),
                dependencies.movesToMainhand(),
                dependencies.digTools(),
                dependencies.protection(),
                dependencies.protectedLandmarks(),
                dependencies.itemsToKeep());
        this.stepDriverFactory = () -> new NavMoveStepper(stepperTools);
        this.coordinatorsFactory = () -> NavRunCoordinators.create(
                () -> stowsAwareFlyUps(),
                () -> stows.get(),
                () -> fallBrakes.get(),
                dependencies.protection(),
                dependencies.protectedLandmarks(),
                combinedObstacles,
                this.contexts,
                () -> wayOut,
                () -> events);
        this.runs = new NavRunScheduler(planner, scheduler,
                ServerWalkDriver.liveSensor(this::probeFlyUpCapability, this::hasFallBrake),
                dependencies.liveCapturer(combinedObstacles), dependencies.itemsToKeep());
    }

    /** 包级离线测试构造器：允许注入纯内存快照、角色传感器、受控步进器与自定义协调器工厂。 */
    ClientWalkDriver(Supplier<PlayerContext> contexts, NavPlanner planner, NavPlanPool.PlanScheduler scheduler,
                     Supplier<ItemsToKeep> itemsToKeep, NavWalkSeams.WalkPlayerSensor sensor,
                     NavWalkSeams.SnapshotCapturer capturer, Supplier<NavWalkSeams.MoveStepDriver> stepDriverFactory,
                     Supplier<NavRunCoordinators> coordinatorsFactory) {
        this.contexts = Objects.requireNonNull(contexts, "contexts");
        this.scheduler = Objects.requireNonNull(scheduler, "scheduler");
        this.stepDriverFactory = Objects.requireNonNull(stepDriverFactory, "stepDriverFactory");
        this.coordinatorsFactory = Objects.requireNonNull(coordinatorsFactory, "coordinatorsFactory");
        this.runs = new NavRunScheduler(planner, scheduler, sensor, capturer, itemsToKeep);
    }

    /** 接入联动登记的走路前须收起装备列表提供器。 */
    public void stowBeforeWalking(Supplier<List<StowBeforeWalking>> stows) {
        this.stows = stows == null ? List::of : stows;
    }

    /** 接入联动登记的垂直飞升装备列表提供器。 */
    public void flyUpGear(Supplier<List<FlyUpGear>> flyUps) {
        this.flyUps = flyUps == null ? List::of : flyUps;
    }

    /** 接入联动登记的高空空中刹车装备列表提供器。 */
    public void fallBrakes(Supplier<List<FallBrake>> brakes) {
        this.fallBrakes = brakes == null ? List::of : brakes;
    }

    /** 接入任务事件出口，空值回落到静默丢弃。 */
    public void reportTo(TaskEventSink events) {
        this.events = events == null ? TaskEventSink.NONE : events;
    }

    /** 接入不可达时的寻死出路建议提供器，空值回落到不提。 */
    public void offerSuicideWith(SuicideWayOut wayOut) {
        this.wayOut = wayOut == null ? SuicideWayOut.NONE : wayOut;
    }

    /** 供调试界面读取当前活动路线的路径点快照，无活动路线时返回空。 */
    public Optional<NavigationPathSnapshot> currentPath() {
        ServerWalkRun run = runs.activeRun();
        return run == null ? Optional.empty() : run.currentPathSnapshot();
    }

    /** 当前是否正在执行落地救援或空中刹车，供坠落防护互斥让行。 */
    public boolean landingInProgress() {
        ServerWalkRun run = runs.activeRun();
        return run != null && run.landingInProgress();
    }

    /** 当前是否正在执行喷气背包飞升且飞升装备已开启就绪，供坠落防护互斥让行。 */
    public boolean flyingUp() {
        ServerWalkRun run = runs.activeRun();
        return run != null && run.flyingUp(contexts.get());
    }

    /**
     * 玩家按 F8 接管角色：立即撤路线、停子动作、停装备与落地救援并释放按键，
     * 保留当前走动为挂起状态，待交回控制权后从新位置重新算路继续。
     */
    public void humanTookPlayer() {
        humanHolding = true;
        PlayerContext ctx = contexts.get();
        ServerWalkRun run = runs.activeRun();
        if (run != null) {
            run.onHumanTookPlayer(ctx);
        } else {
            releaseContextInput(ctx);
        }
    }

    /** 玩家交回角色控制权：解除挂起标记，下一刻从当前新位置重新算路接着走。 */
    public void automationTookPlayer() {
        humanHolding = false;
        ServerWalkRun run = runs.activeRun();
        if (run != null) {
            run.onAutomationTookPlayer();
        }
    }

    @Override
    public WalkRun start(GoalCompiler.Compiled target, TerrainPermit permit) {
        return start(target, permit, NavStallTracker.DEFAULT_PARTIAL_LIMIT_TICKS);
    }

    @Override
    public WalkRun start(GoalCompiler.Compiled target, TerrainPermit permit, int partialRouteLimitTicks) {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(permit, "permit");
        ServerWalkRun run = new ServerWalkRun(runs, target, permit, partialRouteLimitTicks,
                stepDriverFactory.get(), coordinatorsFactory.get());
        if (humanHolding) {
            run.onHumanTookPlayer(contexts.get());
        }
        runs.enqueueOrActivate(run);
        return run;
    }

    @Override
    public List<BlockPos> placedDuringCurrentWalk() {
        return runs.placedBlocksDuringCurrentRun();
    }

    @Override
    public List<String> landingsDuringCurrentWalk() {
        return runs.landingsDuringCurrentRun();
    }

    @Override
    public List<String> brokenDuringCurrentWalk() {
        return runs.brokenBlocksDuringCurrentRun();
    }

    @Override
    public void close() {
        runs.close(contexts.get());
        try {
            scheduler.close();
        } catch (Exception ignored) {
            // 关闭后台算路池时不向上抛出检查异常。
        }
    }

    /** 探测当前最优喷气背包飞升能力，供离线单测与实时传感器共用。 */
    NavPlanRequest.FlyUpCapability probeFlyUpCapability(PlayerContext context) {
        return FlyUpGearSelector.bestReach(flyUps.get(), context)
                .map(reach -> new NavPlanRequest.FlyUpCapability(reach.maxBlocks(), reach.ticksPerBlock()))
                .orElse(NavPlanRequest.FlyUpCapability.NONE);
    }

    /** 只读探测当前是否具备可用的高空空中刹车装备。 */
    boolean hasFallBrake(PlayerContext context) {
        if (context == null) return false;
        List<FallBrake> brakes = fallBrakes.get();
        if (brakes == null || brakes.isEmpty()) return false;
        for (FallBrake brake : brakes) {
            if (brake != null && brake.brake(context).isPresent()) {
                return true;
            }
        }
        return false;
    }

    SuicideWayOut currentSuicideWayOut() {
        return wayOut;
    }

    TaskEventSink currentEventSink() {
        return events;
    }

    private List<FlyUpGear> stowsAwareFlyUps() {
        List<FlyUpGear> gears = flyUps.get();
        return gears == null ? List.of() : gears;
    }

    private static void releaseContextInput(PlayerContext context) {
        if (context == null || context.input() == null) return;
        if (context.player() != null) {
            context.input().releaseAll(context.player());
        } else {
            context.input().releaseAll();
        }
    }
}
