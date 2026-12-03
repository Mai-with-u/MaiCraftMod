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

import org.maiwithu.maicraft.behavior.inventory.ItemsToKeep;
import org.maiwithu.maicraft.behavior.landing.BoatOptions;
import org.maiwithu.maicraft.behavior.landing.LandingAid;
import org.maiwithu.maicraft.behavior.landing.LandingOptions;
import org.maiwithu.maicraft.behavior.navigation.FillerPlacement;
import org.maiwithu.maicraft.behavior.navigation.PainfulBlocks;
import org.maiwithu.maicraft.behavior.navigation.TerrainPermit;
import org.maiwithu.maicraft.behavior.navigation.WalkRun;
import org.maiwithu.maicraft.behavior.navigation.WalkTo;
import org.maiwithu.maicraft.behavior.navigation.goal.GoalCompiler;
import org.maiwithu.maicraft.behavior.navigation.util.BlockPassability;
import org.maiwithu.maicraft.behavior.travel.settle.ReadsPlacedBlocks;
import org.maiwithu.maicraft.game.player.FallDamage;
import org.maiwithu.maicraft.game.player.PlayerContext;

/**
 * 纯 {@code Level} 寻路驱动入口：实现全仓唯一的 {@link WalkTo} 与 {@link ReadsPlacedBlocks} 接缝，
 * 组合原版协调器（水桶、方块、船落地救援与动态障碍等待）与逐刻动作原语执行；
 * 运行互斥排班、实时传感器与快照采集均委托包内共用的一份实现。
 *
 * <p>本驱动完全运行在双端公共玩家行为层与游戏接口层之上，不依赖客户端类、服务端实现类或 Baritone，
 * 先供纯服务端角色首发验证，后续亦可供客户端驱动复用。
 */
public final class ServerWalkDriver implements WalkTo, ReadsPlacedBlocks, AutoCloseable {

    private final Supplier<PlayerContext> contexts;
    private final NavPlanPool.PlanScheduler scheduler;
    private final NavRunScheduler runs;
    private final Supplier<NavWalkSeams.MoveStepDriver> stepDriverFactory;
    private final Supplier<NavRunCoordinators> coordinatorsFactory;

    /** 创建标准生产用纯 {@code Level} 寻路驱动（内置独立有界守护算路池）。 */
    public ServerWalkDriver(Supplier<PlayerContext> contexts, WalkDriverDependencies dependencies) {
        this(contexts, dependencies, new NavPlanner(), new NavPlanPool().scheduler());
    }

    /** 创建可指定算路器与后台算路池的寻路驱动。 */
    public ServerWalkDriver(Supplier<PlayerContext> contexts, WalkDriverDependencies dependencies,
                            NavPlanner planner, NavPlanPool.PlanScheduler scheduler) {
        Objects.requireNonNull(dependencies, "dependencies");
        this.contexts = Objects.requireNonNull(contexts, "contexts");
        this.scheduler = Objects.requireNonNull(scheduler, "scheduler");
        NavWalkSeams.StepTools stepperTools = new NavWalkSeams.StepTools(
                dependencies.interactions(),
                dependencies.movesToMainhand(),
                dependencies.digTools(),
                dependencies.protection(),
                dependencies.protectedLandmarks(),
                dependencies.itemsToKeep());
        this.stepDriverFactory = () -> new NavMoveStepper(stepperTools);
        this.coordinatorsFactory = () -> NavRunCoordinators.vanilla(
                dependencies.protection(),
                dependencies.protectedLandmarks(),
                dependencies.obstacleSources(),
                this.contexts);
        this.runs = new NavRunScheduler(planner, scheduler, liveSensor(),
                dependencies.liveCapturer(dependencies.obstacleSources()), dependencies.itemsToKeep());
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
        this.scheduler = Objects.requireNonNull(scheduler, "scheduler");
        this.stepDriverFactory = Objects.requireNonNull(stepDriverFactory, "stepDriverFactory");
        this.coordinatorsFactory = Objects.requireNonNull(coordinatorsFactory, "coordinatorsFactory");
        this.runs = new NavRunScheduler(planner, scheduler, sensor, capturer, itemsToKeep);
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
        ServerWalkRun run = new ServerWalkRun(runs, target, permit, partialRouteLimitTicks,
                stepDriverFactory.get(), coordinatorsFactory.get());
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
            // 关闭算路池时不向上抛出检查异常。
        }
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
}
