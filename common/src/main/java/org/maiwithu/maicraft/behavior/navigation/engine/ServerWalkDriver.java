// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation.engine;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.Vec3;

import org.maiwithu.maicraft.behavior.interaction.Interactions;
import org.maiwithu.maicraft.behavior.inventory.ItemsToKeep;
import org.maiwithu.maicraft.behavior.inventory.hands.MovesToMainhand;
import org.maiwithu.maicraft.behavior.landing.BoatOptions;
import org.maiwithu.maicraft.behavior.landing.LandingAid;
import org.maiwithu.maicraft.behavior.landing.LandingOptions;
import org.maiwithu.maicraft.behavior.navigation.FillerPlacement;
import org.maiwithu.maicraft.behavior.navigation.PainfulBlocks;
import org.maiwithu.maicraft.behavior.navigation.TerrainPermit;
import org.maiwithu.maicraft.behavior.navigation.WalkRun;
import org.maiwithu.maicraft.behavior.navigation.WalkTo;
import org.maiwithu.maicraft.behavior.navigation.goal.GoalCompiler;
import org.maiwithu.maicraft.behavior.navigation.spi.ObstacleSource;
import org.maiwithu.maicraft.behavior.navigation.util.BlockPassability;
import org.maiwithu.maicraft.behavior.permission.Protection;
import org.maiwithu.maicraft.behavior.travel.settle.ReadsPlacedBlocks;
import org.maiwithu.maicraft.game.interaction.DigToolRule;
import org.maiwithu.maicraft.game.player.FallDamage;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 纯 {@code Level} 寻路驱动入口：实现全仓唯一的 {@link WalkTo} 与 {@link ReadsPlacedBlocks} 接缝，
 * 协调单角色互斥排班、游戏主线程轻量快照采集、后台有界线程池加权 A* 算路与逐刻动作原语执行。
 *
 * <p>本驱动完全运行在双端公共玩家行为层与游戏接口层之上，不依赖客户端类、服务端实现类或 Baritone，
 * 先供纯服务端角色首发验证，后续亦可供客户端驱动复用。
 */
public final class ServerWalkDriver implements WalkTo, ReadsPlacedBlocks, AutoCloseable, NavWalkSeams.RunHost {

    /**
     * 寻路驱动所需的全部外部玩家行为与游戏接口依赖，全部由构造函数显式注入，零全局静态依赖。
     *
     * @param interactions            右键交互动作入口（开门、向前垫块）
     * @param movesToMainhand         物品换到主手入口（准备垫料）
     * @param digTools                挖掘挡路格的工具挑选规则
     * @param protection              保护区与结构保护查询（可为 null）
     * @param protectedLandmarks      当前任务额外保护地标名集合提供器（可为 null，默认空集）
     * @param itemsToKeep             身上须保留不得拿去垫脚的物品规则提供器
     * @param obstacleSources         动态移动物理结构障碍来源（可为 null，默认空列表）
     * @param painfulBlocks           吃过亏须绕开的方块集合提供器（可为 null，默认空集）
     * @param snapshotHorizontalRadius 快照水平采集半径（格）
     * @param snapshotVerticalDown    快照向下采集高度（格）
     * @param snapshotVerticalUp      快照向上采集高度（格）
     */
    public record Dependencies(
            Interactions interactions,
            MovesToMainhand movesToMainhand,
            DigToolRule digTools,
            Protection protection,
            Supplier<Set<String>> protectedLandmarks,
            Supplier<ItemsToKeep> itemsToKeep,
            List<ObstacleSource> obstacleSources,
            Supplier<Set<Block>> painfulBlocks,
            int snapshotHorizontalRadius,
            int snapshotVerticalDown,
            int snapshotVerticalUp) {

        public Dependencies {
            Objects.requireNonNull(interactions, "interactions");
            Objects.requireNonNull(movesToMainhand, "movesToMainhand");
            Objects.requireNonNull(digTools, "digTools");
            Objects.requireNonNull(itemsToKeep, "itemsToKeep");
            protectedLandmarks = protectedLandmarks == null ? Set::of : protectedLandmarks;
            obstacleSources = obstacleSources == null ? List.of() : List.copyOf(obstacleSources);
            painfulBlocks = painfulBlocks == null ? Set::of : painfulBlocks;
            snapshotHorizontalRadius = Math.max(4, Math.min(64, snapshotHorizontalRadius));
            snapshotVerticalDown = Math.max(4, Math.min(48, snapshotVerticalDown));
            snapshotVerticalUp = Math.max(4, Math.min(48, snapshotVerticalUp));
        }

        /** 使用默认快照采集半径创建依赖打包。 */
        public static Dependencies of(Interactions interactions, MovesToMainhand movesToMainhand,
                                      DigToolRule digTools, Protection protection,
                                      Supplier<Set<String>> protectedLandmarks,
                                      Supplier<ItemsToKeep> itemsToKeep,
                                      List<ObstacleSource> obstacleSources,
                                      Supplier<Set<Block>> painfulBlocks) {
            return new Dependencies(interactions, movesToMainhand, digTools, protection,
                    protectedLandmarks, itemsToKeep, obstacleSources, painfulBlocks,
                    NavSnapshotCollector.DEFAULT_HORIZONTAL_RADIUS,
                    NavSnapshotCollector.DEFAULT_VERTICAL_DOWN,
                    NavSnapshotCollector.DEFAULT_VERTICAL_UP);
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

    private ServerWalkRun activeRun;
    private ServerWalkRun queuedRun;
    private ServerWalkRun lastObservedRun;

    /** 创建标准生产用纯 {@code Level} 寻路驱动（内置独立有界守护算路池）。 */
    public ServerWalkDriver(Supplier<PlayerContext> contexts, Dependencies dependencies) {
        this(contexts, dependencies, new NavPlanner(), new NavPlanPool().scheduler());
    }

    /** 创建可指定算路器与后台算路池的寻路驱动。 */
    public ServerWalkDriver(Supplier<PlayerContext> contexts, Dependencies dependencies,
                            NavPlanner planner, NavPlanPool.PlanScheduler scheduler) {
        Objects.requireNonNull(dependencies, "dependencies");
        this.contexts = Objects.requireNonNull(contexts, "contexts");
        this.planner = Objects.requireNonNull(planner, "planner");
        this.scheduler = Objects.requireNonNull(scheduler, "scheduler");
        this.itemsToKeepSupplier = dependencies.itemsToKeep();
        this.sensor = liveSensor();
        this.capturer = liveCapturer(dependencies);
        NavWalkSeams.StepTools stepperTools = new NavWalkSeams.StepTools(
                dependencies.interactions(),
                dependencies.movesToMainhand(),
                dependencies.digTools(),
                dependencies.protection(),
                dependencies.protectedLandmarks(),
                dependencies.itemsToKeep());
        this.stepDriverFactory = () -> new NavMoveStepper(stepperTools);
        this.coordinatorsFactory = () -> NavRunCoordinators.vanilla(
                dependencies::protection,
                dependencies.protectedLandmarks(),
                dependencies::obstacleSources,
                this.contexts);
    }

    /** 包级离线测试构造器：允许注入纯内存快照、角色传感器与受控步进器。 */
    ServerWalkDriver(Supplier<PlayerContext> contexts, NavPlanner planner, NavPlanPool.PlanScheduler scheduler,
                     Supplier<ItemsToKeep> itemsToKeep, NavWalkSeams.WalkPlayerSensor sensor,
                     NavWalkSeams.SnapshotCapturer capturer, Supplier<NavWalkSeams.MoveStepDriver> stepDriverFactory) {
        this(contexts, planner, scheduler, itemsToKeep, sensor, capturer, stepDriverFactory, NavRunCoordinators::none);
    }

    /** 包级离线测试构造器（含自定义协调器工厂）。 */
    ServerWalkDriver(Supplier<PlayerContext> contexts, NavPlanner planner, NavPlanPool.PlanScheduler scheduler,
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

    /** 将 {@link PainfulBlocks} 记下的吃过亏方块 ID 解析为实时注册表方块集合。 */
    public static Set<Block> resolvePainfulBlocks(PainfulBlocks painfulBlocks) {
        if (painfulBlocks == null) return Set.of();
        Set<Block> resolved = new LinkedHashSet<>();
        for (String id : painfulBlocks.blocks()) {
            ResourceLocation location = ResourceLocation.tryParse(id);
            if (location != null && BuiltInRegistries.BLOCK.containsKey(location)) {
                resolved.add(BuiltInRegistries.BLOCK.get(location));
            }
        }
        return Set.copyOf(resolved);
    }

    @Override
    public WalkRun start(GoalCompiler.Compiled target, TerrainPermit permit) {
        return start(target, permit, NavStallTracker.DEFAULT_PARTIAL_LIMIT_TICKS);
    }

    @Override
    public WalkRun start(GoalCompiler.Compiled target, TerrainPermit permit, int partialRouteLimitTicks) {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(permit, "permit");
        ServerWalkRun run = new ServerWalkRun(this, target, permit, partialRouteLimitTicks,
                stepDriverFactory.get(), coordinatorsFactory.get());
        enqueueOrActivate(run);
        return run;
    }

    @Override
    public List<BlockPos> placedDuringCurrentWalk() {
        ServerWalkRun ref = activeRun != null ? activeRun : lastObservedRun;
        return ref == null ? List.of() : ref.placedBlocks();
    }

    @Override
    public List<String> landingsDuringCurrentWalk() {
        ServerWalkRun ref = activeRun != null ? activeRun : lastObservedRun;
        return ref == null ? List.of() : ref.landings();
    }

    @Override
    public List<String> brokenDuringCurrentWalk() {
        ServerWalkRun ref = activeRun != null ? activeRun : lastObservedRun;
        return ref == null ? List.of() : ref.brokenBlocks();
    }

    @Override
    public void close() {
        if (queuedRun != null) {
            queuedRun.abandonQueued();
            queuedRun = null;
        }
        if (activeRun != null) {
            activeRun.yieldControl(contexts.get());
            activeRun = null;
        }
        try {
            scheduler.close();
        } catch (Exception ignored) {
            // 关闭算路池时不向上抛出检查异常。
        }
    }

    @Override public NavPlanner planner() { return planner; }
    @Override public NavPlanPool.PlanScheduler scheduler() { return scheduler; }
    @Override public NavWalkSeams.WalkPlayerSensor sensor() { return sensor; }
    @Override public NavWalkSeams.SnapshotCapturer capturer() { return capturer; }
    @Override public ItemsToKeep itemsToKeep() { return itemsToKeepSupplier.get(); }

    @Override
    public void requeue(ServerWalkRun run) {
        enqueueOrActivate(run);
    }

    @Override
    public void releaseOrDrop(ServerWalkRun run) {
        if (queuedRun == run) {
            queuedRun = null;
        }
        if (activeRun == run) {
            lastObservedRun = run;
            activeRun = null;
            if (queuedRun != null && !queuedRun.isTerminal()) {
                activeRun = queuedRun;
                queuedRun = null;
                lastObservedRun = activeRun;
            }
        }
    }

    // 同一时刻只允许一个运行控制角色：旧运行尚未安全停稳时，新运行排队保持 PLANNING 等待交出。
    @Override
    public void drive(ServerWalkRun caller, TickContext tick) {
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
                lastObservedRun = caller;
                caller.markDriven(gameTick);
                caller.driveActive(tick);
                return;
            }
            // 旧运行连续无人推进（上层任务已被暂停或抛弃）时主动收回控制权让新运行上路。
            if (activeRun.isIdleAt(gameTick)) {
                activeRun.yieldControl(tick.player());
                if (activeRun == caller) {
                    caller.markDriven(gameTick);
                    caller.driveActive(tick);
                }
            }
        }
    }

    private void enqueueOrActivate(ServerWalkRun run) {
        if (activeRun == null || activeRun.isTerminal()) {
            activeRun = run;
            lastObservedRun = run;
            return;
        }
        if (activeRun == run) return;
        if (queuedRun != null && queuedRun != run) {
            queuedRun.abandonQueued();
        }
        queuedRun = run;
        // 请求旧运行在安全边界停下；若已停稳会立刻经 releaseOrDrop 自动激活排队的新运行。
        activeRun.stop();
    }

    private static NavWalkSeams.WalkPlayerSensor liveSensor() {
        return liveSensor(ctx -> NavPlanRequest.FlyUpCapability.NONE, ctx -> false);
    }

    /** 构造基于双端公共 {@code Player} 与 {@code Level} 的实时传感器，供纯服务端与客户端驱动共享复用。 */
    static NavWalkSeams.WalkPlayerSensor liveSensor(
            Function<PlayerContext, NavPlanRequest.FlyUpCapability> flyUpProbe,
            Predicate<PlayerContext> fallBrakeProbe) {
        return new NavWalkSeams.WalkPlayerSensor() {
            @Override public BlockPos feet(PlayerContext context) {
                Player player = context.player();
                Level level = context.gameLevel();
                if (player == null || level == null) return null;
                return BlockPassability.playerFeet(level, player.getX(), player.getY(), player.getZ());
            }

            @Override public Vec3 position(PlayerContext context) {
                Player player = context.player();
                return player == null ? Vec3.ZERO : player.position();
            }

            @Override public boolean onGround(PlayerContext context) {
                Player player = context.player();
                return player != null && player.onGround();
            }

            @Override public boolean inWater(PlayerContext context) {
                Player player = context.player();
                return player != null && player.isInWater();
            }

            @Override public boolean eyeInWater(PlayerContext context) {
                Player player = context.player();
                return player != null && player.isEyeInFluid(FluidTags.WATER);
            }

            @Override public int airSupply(PlayerContext context) {
                Player player = context.player();
                return player == null ? NavPlanRequest.DEFAULT_FULL_AIR : player.getAirSupply();
            }

            @Override public boolean hasScaffoldBlocks(PlayerContext context, ItemsToKeep keep) {
                Player player = context.player();
                return player != null && !FillerPlacement.carriedFillers(player, keep).isEmpty();
            }

            @Override public FallDamage fallDamage(PlayerContext context) {
                Player player = context.player();
                return player == null ? NavPlanRequest.DEFAULT_FALL_DAMAGE : FallDamage.capture(player);
            }

            @Override public float maxHealth(PlayerContext context) {
                Player player = context.player();
                return player == null ? NavPlanRequest.DEFAULT_MAX_HEALTH : Math.max(1.0f, player.getMaxHealth());
            }

            @Override public NavPlanRequest.FlyUpCapability flyUpCapability(PlayerContext context) {
                NavPlanRequest.FlyUpCapability cap = flyUpProbe == null ? null : flyUpProbe.apply(context);
                return cap == null ? NavPlanRequest.FlyUpCapability.NONE : cap;
            }

            @Override public NavPlanRequest.LandingCapability landingCapability(PlayerContext context,
                                                                                boolean mayUseLandingAids) {
                boolean hasBrake = fallBrakeProbe != null && fallBrakeProbe.test(context);
                return captureLandingCapability(context, mayUseLandingAids, hasBrake);
            }
        };
    }

    /**
     * 采集角色当前高空落地能力快照：复用原版落地物品与船检测，同时叠加外部传入的空中刹车能力。
     */
    static NavPlanRequest.LandingCapability captureLandingCapability(PlayerContext context,
                                                                     boolean mayUseLandingAids,
                                                                     boolean hasFallBrake) {
        Player player = context == null ? null : context.player();
        if (player == null) {
            return hasFallBrake
                    ? new NavPlanRequest.LandingCapability(true, false, false, false, false)
                    : NavPlanRequest.LandingCapability.NONE;
        }
        LandingOptions options = LandingOptions.capture(player, mayUseLandingAids);
        boolean hasWater = options.carried().contains(LandingAid.WATER);
        boolean hasBlock = false;
        for (LandingAid aid : options.carried()) {
            if (aid != LandingAid.WATER) {
                hasBlock = true;
                break;
            }
        }
        boolean hasBoat = BoatOptions.carried(player) != null;
        return new NavPlanRequest.LandingCapability(
                hasFallBrake, hasWater, hasBlock, hasBoat, options.waterEvaporates());
    }

    private static NavWalkSeams.SnapshotCapturer liveCapturer(Dependencies deps) {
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
                    deps.protection(),
                    deps.protectedLandmarks().get(),
                    temporaryObstacles,
                    deps.obstacleSources(),
                    player,
                    player == null ? null : player.getInventory(),
                    deps.painfulBlocks().get(),
                    null);
            return NavSnapshotCollector.capture(request);
        };
    }
}
