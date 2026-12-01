// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation.engine;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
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
import org.maiwithu.maicraft.behavior.navigation.spi.ObstacleSource;
import org.maiwithu.maicraft.behavior.navigation.spi.StowBeforeWalking;
import org.maiwithu.maicraft.behavior.permission.Protection;
import org.maiwithu.maicraft.behavior.survival.SuicideWayOut;
import org.maiwithu.maicraft.behavior.travel.settle.ReadsPlacedBlocks;
import org.maiwithu.maicraft.game.interaction.DigToolRule;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.event.TaskEventSink;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 客户端全功能纯 {@code Level} 寻路驱动：实现 {@link WalkTo}、{@link ReadsPlacedBlocks} 与 {@link AutoCloseable}，
 * 聚合单角色互斥排班、硬碰撞实体与联动移动结构避让、随身喷气背包飞升与收起、高空空中刹车与落地救援、
 * 平滑前瞻镜头、调试路径快照以及人工与自动化控制权无缝切换。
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

    /**
     * 客户端寻路驱动所需的全部外部依赖，全部通过构造函数显式注入，支持随世界加载动态读取最新状态。
     *
     * @param interactions             右键交互动作入口
     * @param movesToMainhand          物品换到主手入口
     * @param digTools                 挖掘挡路格的工具挑选规则
     * @param protection               保护区与结构保护提供器（可为 null）
     * @param protectedLandmarks       当前任务额外保护地标名集合提供器（可为 null）
     * @param itemsToKeep              身上须保留不得拿去垫脚的物品规则提供器
     * @param obstacleSources          外部障碍来源提供器（内部会自动前置原版硬碰撞实体障碍源）
     * @param painfulBlocks            吃过亏须绕开的方块集合提供器（可为 null）
     * @param snapshotHorizontalRadius 快照水平采集半径（格）
     * @param snapshotVerticalDown     快照向下采集高度（格）
     * @param snapshotVerticalUp       快照向上采集高度（格）
     */
    public record Dependencies(
            Interactions interactions,
            MovesToMainhand movesToMainhand,
            DigToolRule digTools,
            Supplier<Protection> protection,
            Supplier<Set<String>> protectedLandmarks,
            Supplier<ItemsToKeep> itemsToKeep,
            Supplier<List<ObstacleSource>> obstacleSources,
            Supplier<Set<Block>> painfulBlocks,
            int snapshotHorizontalRadius,
            int snapshotVerticalDown,
            int snapshotVerticalUp) {

        public Dependencies {
            Objects.requireNonNull(interactions, "interactions");
            Objects.requireNonNull(movesToMainhand, "movesToMainhand");
            Objects.requireNonNull(digTools, "digTools");
            Objects.requireNonNull(itemsToKeep, "itemsToKeep");
            protection = protection == null ? () -> null : protection;
            protectedLandmarks = protectedLandmarks == null ? Set::of : protectedLandmarks;
            obstacleSources = obstacleSources == null ? List::of : obstacleSources;
            painfulBlocks = painfulBlocks == null ? Set::of : painfulBlocks;
            snapshotHorizontalRadius = Math.max(4, Math.min(64, snapshotHorizontalRadius));
            snapshotVerticalDown = Math.max(4, Math.min(48, snapshotVerticalDown));
            snapshotVerticalUp = Math.max(4, Math.min(48, snapshotVerticalUp));
        }

        /** 使用客户端默认快照半径（水平 32、向下 32、向上 24）创建依赖打包。 */
        public static Dependencies of(
                Interactions interactions,
                MovesToMainhand movesToMainhand,
                DigToolRule digTools,
                Supplier<Protection> protection,
                Supplier<Set<String>> protectedLandmarks,
                Supplier<ItemsToKeep> itemsToKeep,
                Supplier<List<ObstacleSource>> obstacleSources,
                Supplier<Set<Block>> painfulBlocks) {
            return new Dependencies(interactions, movesToMainhand, digTools, protection,
                    protectedLandmarks, itemsToKeep, obstacleSources, painfulBlocks,
                    DEFAULT_HORIZONTAL_RADIUS, DEFAULT_VERTICAL_DOWN, DEFAULT_VERTICAL_UP);
        }
    }

    private final Supplier<PlayerContext> contexts;
    private final NavPlanner planner;
    private final NavPlanPool.PlanScheduler scheduler;
    private final Supplier<ItemsToKeep> itemsToKeepSupplier;
    private final NavWalkSeams.WalkPlayerSensor sensor;
    private final NavWalkSeams.SnapshotCapturer capturer;
    private final Supplier<NavWalkSeams.MoveStepDriver> stepDriverFactory;
    private final Supplier<NavRunCoordinators> coordinatorsFactory;
    private final Host host = new Host();

    private Supplier<List<StowBeforeWalking>> stows = List::of;
    private Supplier<List<FlyUpGear>> flyUps = List::of;
    private Supplier<List<FallBrake>> fallBrakes = List::of;
    private TaskEventSink events = TaskEventSink.NONE;
    private SuicideWayOut wayOut = SuicideWayOut.NONE;

    private ServerWalkRun activeRun;
    private ServerWalkRun queuedRun;
    private List<BlockPos> lastPlacements = List.of();
    private List<String> lastLandings = List.of();
    private List<String> lastBroken = List.of();
    private boolean humanHolding;

    /** 创建标准客户端寻路驱动（内置独立有界守护算路池）。 */
    public ClientWalkDriver(Supplier<PlayerContext> contexts, Dependencies dependencies) {
        this(contexts, dependencies, new NavPlanner(), new NavPlanPool().scheduler());
    }

    /** 创建可指定算路器与后台算路池的客户端寻路驱动。 */
    public ClientWalkDriver(Supplier<PlayerContext> contexts, Dependencies dependencies,
                            NavPlanner planner, NavPlanPool.PlanScheduler scheduler) {
        Objects.requireNonNull(dependencies, "dependencies");
        this.contexts = Objects.requireNonNull(contexts, "contexts");
        this.planner = Objects.requireNonNull(planner, "planner");
        this.scheduler = Objects.requireNonNull(scheduler, "scheduler");
        this.itemsToKeepSupplier = dependencies.itemsToKeep();
        Supplier<List<ObstacleSource>> combinedObstacles =
                () -> NavSolidEntityObstacles.prependTo(dependencies.obstacleSources().get());
        this.sensor = ServerWalkDriver.liveSensor(this::probeFlyUpCapability, this::hasFallBrake);
        this.capturer = liveCapturer(dependencies, combinedObstacles);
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
    }

    /** 包级离线测试构造器：允许注入纯内存快照、角色传感器、受控步进器与自定义协调器工厂。 */
    ClientWalkDriver(Supplier<PlayerContext> contexts, NavPlanner planner, NavPlanPool.PlanScheduler scheduler,
                     Supplier<ItemsToKeep> itemsToKeep, NavWalkSeams.WalkPlayerSensor sensor,
                     NavWalkSeams.SnapshotCapturer capturer, Supplier<NavWalkSeams.MoveStepDriver> stepDriverFactory,
                     Supplier<NavRunCoordinators> coordinatorsFactory) {
        this.contexts = Objects.requireNonNull(contexts, "contexts");
        this.planner = Objects.requireNonNull(planner, "planner");
        this.scheduler = Objects.requireNonNull(scheduler, "scheduler");
        this.itemsToKeepSupplier = Objects.requireNonNull(itemsToKeep, "itemsToKeep");
        this.sensor = Objects.requireNonNull(sensor, "sensor");
        this.capturer = Objects.requireNonNull(capturer, "capturer");
        this.stepDriverFactory = Objects.requireNonNull(stepDriverFactory, "stepDriverFactory");
        this.coordinatorsFactory = Objects.requireNonNull(coordinatorsFactory, "coordinatorsFactory");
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
        return activeRun == null ? Optional.empty() : activeRun.currentPathSnapshot();
    }

    /** 当前是否正在执行落地救援或空中刹车，供坠落防护互斥让行。 */
    public boolean landingInProgress() {
        return activeRun != null && activeRun.landingInProgress();
    }

    /** 当前是否正在执行喷气背包飞升且飞升装备已开启就绪，供坠落防护互斥让行。 */
    public boolean flyingUp() {
        return activeRun != null && activeRun.flyingUp(contexts.get());
    }

    /**
     * 玩家按 F8 接管角色：立即撤路线、停子动作、停装备与落地救援并释放按键，
     * 保留当前走动为挂起状态，待交回控制权后从新位置重新算路继续。
     */
    public void humanTookPlayer() {
        humanHolding = true;
        PlayerContext ctx = contexts.get();
        if (activeRun != null) {
            activeRun.onHumanTookPlayer(ctx);
        } else {
            releaseContextInput(ctx);
        }
    }

    /** 玩家交回角色控制权：解除挂起标记，下一刻从当前新位置重新算路接着走。 */
    public void automationTookPlayer() {
        humanHolding = false;
        if (activeRun != null) {
            activeRun.onAutomationTookPlayer();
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
        ServerWalkRun run = new ServerWalkRun(host, target, permit, partialRouteLimitTicks,
                stepDriverFactory.get(), coordinatorsFactory.get());
        if (humanHolding) {
            run.onHumanTookPlayer(contexts.get());
        }
        enqueueOrActivate(run);
        return run;
    }

    @Override
    public List<BlockPos> placedDuringCurrentWalk() {
        return activeRun != null ? activeRun.placedBlocks() : lastPlacements;
    }

    @Override
    public List<String> landingsDuringCurrentWalk() {
        return activeRun != null ? activeRun.landings() : lastLandings;
    }

    @Override
    public List<String> brokenDuringCurrentWalk() {
        return activeRun != null ? activeRun.brokenBlocks() : lastBroken;
    }

    @Override
    public void close() {
        if (queuedRun != null) {
            queuedRun.abandonQueued();
            queuedRun = null;
        }
        if (activeRun != null) {
            ServerWalkRun current = activeRun;
            current.yieldControl(contexts.get());
            snapshotRunLedger(current);
            activeRun = null;
        }
        try {
            scheduler.close();
        } catch (Exception ignored) {
            // 关闭后台算路池时不向上抛出检查异常。
        }
    }

    /** 探测当前最优喷气背包飞升能力，供离线单测与实时传感器共用。 */
    NavPlanRequest.FlyUpCapability probeFlyUpCapability(PlayerContext context) {
        if (context == null) return NavPlanRequest.FlyUpCapability.NONE;
        List<FlyUpGear> gears = flyUps.get();
        if (gears == null || gears.isEmpty()) return NavPlanRequest.FlyUpCapability.NONE;
        FlyUpGear.Reach best = null;
        for (FlyUpGear gear : gears) {
            if (gear == null) continue;
            Optional<FlyUpGear.Reach> reach = gear.reach(context);
            if (reach.isPresent() && (best == null || reach.get().maxBlocks() > best.maxBlocks())) {
                best = reach.get();
            }
        }
        return best == null
                ? NavPlanRequest.FlyUpCapability.NONE
                : new NavPlanRequest.FlyUpCapability(best.maxBlocks(), best.ticksPerBlock());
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

    private void enqueueOrActivate(ServerWalkRun run) {
        if (activeRun == null || activeRun.isTerminal()) {
            activeRun = run;
            return;
        }
        if (activeRun == run) return;
        if (queuedRun != null && queuedRun != run) {
            queuedRun.abandonQueued();
        }
        queuedRun = run;
        // 请求旧运行在安全边界停下；若已停稳会经 releaseOrDrop 自动激活排队的新运行。
        activeRun.stop();
    }

    private void snapshotRunLedger(ServerWalkRun run) {
        lastPlacements = run.placedBlocks();
        lastLandings = run.landings();
        lastBroken = run.brokenBlocks();
    }

    private static void releaseContextInput(PlayerContext context) {
        if (context == null || context.input() == null) return;
        if (context.player() != null) {
            context.input().releaseAll(context.player());
        } else {
            context.input().releaseAll();
        }
    }

    private static NavWalkSeams.SnapshotCapturer liveCapturer(Dependencies deps,
                                                              Supplier<List<ObstacleSource>> combinedObstacles) {
        return (context, center, sacred, temporaryObstacles) -> {
            Player player = context.player();
            Level level = context.gameLevel();
            NavSnapshotCollector.CaptureRequest request = new NavSnapshotCollector.CaptureRequest(
                    level,
                    center,
                    deps.snapshotHorizontalRadius(),
                    deps.snapshotVerticalDown(),
                    deps.snapshotVerticalUp(),
                    sacred,
                    deps.protection().get(),
                    deps.protectedLandmarks().get(),
                    temporaryObstacles,
                    combinedObstacles.get(),
                    player,
                    player == null ? null : player.getInventory(),
                    deps.painfulBlocks().get(),
                    null);
            return NavSnapshotCollector.capture(request);
        };
    }

    /** 内部排班与共享服务宿主视图，避免在公开类型上暴露引擎内部回调。 */
    private final class Host implements NavWalkSeams.RunHost {
        @Override public NavPlanner planner() { return planner; }
        @Override public NavPlanPool.PlanScheduler scheduler() { return scheduler; }
        @Override public NavWalkSeams.WalkPlayerSensor sensor() { return sensor; }
        @Override public NavWalkSeams.SnapshotCapturer capturer() { return capturer; }
        @Override public ItemsToKeep itemsToKeep() { return itemsToKeepSupplier.get(); }

        @Override public void requeue(ServerWalkRun run) {
            enqueueOrActivate(run);
        }

        @Override public void releaseOrDrop(ServerWalkRun run) {
            if (queuedRun == run) {
                queuedRun = null;
            }
            if (activeRun == run) {
                snapshotRunLedger(run);
                activeRun = null;
                if (queuedRun != null && !queuedRun.isTerminal()) {
                    activeRun = queuedRun;
                    queuedRun = null;
                }
            }
        }

        @Override public void drive(ServerWalkRun caller, TickContext tick) {
            if (caller.isTerminal()) return;
            long gameTick = tick.gameTick();
            if (caller == activeRun) {
                caller.markDriven(gameTick);
                caller.driveActive(tick);
                return;
            }
            if (caller == queuedRun) {
                if (activeRun == null || activeRun.isTerminal()) {
                    activeRun = caller;
                    queuedRun = null;
                    caller.markDriven(gameTick);
                    caller.driveActive(tick);
                    return;
                }
                if (activeRun.isIdleAt(gameTick)) {
                    activeRun.yieldControl(tick.player());
                    if (activeRun == caller) {
                        caller.markDriven(gameTick);
                        caller.driveActive(tick);
                    }
                }
            }
        }
    }
}
