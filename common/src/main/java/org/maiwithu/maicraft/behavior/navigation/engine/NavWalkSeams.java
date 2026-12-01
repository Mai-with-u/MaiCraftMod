// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation.engine;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.Supplier;

import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

import org.maiwithu.maicraft.behavior.interaction.Interactions;
import org.maiwithu.maicraft.behavior.inventory.ItemsToKeep;
import org.maiwithu.maicraft.behavior.inventory.hands.MovesToMainhand;
import org.maiwithu.maicraft.behavior.navigation.TerrainPermit;
import org.maiwithu.maicraft.behavior.permission.Protection;
import org.maiwithu.maicraft.game.interaction.DigToolRule;
import org.maiwithu.maicraft.game.player.FallDamage;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 纯 {@code Level} 寻路驱动内部共享的只读与步进接缝：将传感器、快照采集、单步执行、
 * 方块作业依赖与单运行排班宿主解耦，消除包内循环引用并支持离线确定性测试。
 */
final class NavWalkSeams {

    private NavWalkSeams() {}

    /** 单步动作原语的逐刻执行结论。 */
    enum StepResult {
        /** 正在正常沿本步移动。 */
        MOVING,
        /** 正在原地执行开门、挖掘、换手或垫块等合法作业，应顺延位移卡住计时。 */
        WORKING,
        /** 本步终点已到位，可切入下一步。 */
        COMPLETED,
        /** 本步遇到现场变化（门开不动、垫料用尽、保护拦截等），需重算路线。 */
        NEEDS_REPLAN,
        /** 出现无法恢复的明确失败（例如服务端硬拒绝或背包满无法换工具）。 */
        FAILED
    }

    /** 步进器与方块前置作业共用的只读与交互依赖。 */
    record StepTools(
            Interactions interactions,
            MovesToMainhand movesToMainhand,
            DigToolRule digTools,
            Supplier<Protection> protectionSupplier,
            Supplier<Set<String>> protectedLandmarks,
            Supplier<ItemsToKeep> itemsToKeep) {

        StepTools {
            Objects.requireNonNull(interactions, "interactions");
            Objects.requireNonNull(movesToMainhand, "movesToMainhand");
            Objects.requireNonNull(digTools, "digTools");
            Objects.requireNonNull(itemsToKeep, "itemsToKeep");
            protectionSupplier = protectionSupplier == null ? () -> null : protectionSupplier;
            protectedLandmarks = protectedLandmarks == null ? Set::of : protectedLandmarks;
        }

        /** 固定保护规则实例的便捷构造器，兼容纯服务端与离线测试构造方式。 */
        StepTools(Interactions interactions, MovesToMainhand movesToMainhand, DigToolRule digTools,
                  Protection protection, Supplier<Set<String>> protectedLandmarks,
                  Supplier<ItemsToKeep> itemsToKeep) {
            this(interactions, movesToMainhand, digTools, () -> protection, protectedLandmarks, itemsToKeep);
        }

        /** 读取当前生效的保护区与结构保护规则，未配置时返回 null。 */
        Protection protection() {
            return protectionSupplier.get();
        }
    }

    /** 角色即时状态传感器：生产直接读 {@code Player} 与 {@code Level}，离线测试可注入轻量替身。 */
    interface WalkPlayerSensor {
        BlockPos feet(PlayerContext context);
        Vec3 position(PlayerContext context);
        boolean onGround(PlayerContext context);
        boolean inWater(PlayerContext context);
        boolean eyeInWater(PlayerContext context);
        int airSupply(PlayerContext context);
        boolean hasScaffoldBlocks(PlayerContext context, ItemsToKeep keep);
        FallDamage fallDamage(PlayerContext context);
        float maxHealth(PlayerContext context);

        /** 探测当前穿戴的垂直飞升装备能力；默认不可用，保持既有单测替身源码兼容。 */
        default NavPlanRequest.FlyUpCapability flyUpCapability(PlayerContext context) {
            return NavPlanRequest.FlyUpCapability.NONE;
        }

        /** 探测当前可用的空中刹车与落地救援道具能力；默认不可用，保持既有单测替身源码兼容。 */
        default NavPlanRequest.LandingCapability landingCapability(PlayerContext context, boolean mayUseLandingAids) {
            return NavPlanRequest.LandingCapability.NONE;
        }
    }

    /** 快照采集口：生产委托 {@link NavSnapshotCollector#capture}，离线测试可注入固定地形快照。 */
    interface SnapshotCapturer {
        NavWorldSnapshot capture(PlayerContext context, BlockPos center, LongSet sacred, LongSet temporaryObstacles);
    }

    /** 单步原语执行口：生产使用 {@link NavMoveStepper}，离线测试可注入受控步进替身。 */
    interface MoveStepDriver {
        void beginMove(NavMove move, NavMove lookAhead, boolean isFinalStep);

        /** 带完整路点序列与下一步索引的切步重载，供平滑前瞻镜头沿路线预看。 */
        default void beginMove(NavMove move, NavMove lookAhead, boolean isFinalStep,
                               List<BlockPos> waypoints, int nextWaypointIndex) {
            beginMove(move, lookAhead, isFinalStep);
        }

        /** 挂接本趟运行的落地救援协调件与飞升装备就绪判断，供救援下落与飞升步读取实时状态。 */
        default void attachCoordinators(NavLandingCoordinator landing, Predicate<PlayerContext> flyUpReady) {}

        StepResult step(TickContext tick, TerrainPermit permit, LongSet sacred,
                        boolean sprintAllowed, boolean urgentBreathAscent,
                        List<BlockPos> placedSink, List<String> brokenSink);
        boolean isMidAirUnsafe(PlayerContext context);

        /** 当前是否正占用背包或换槽界面把垫料挪到主手，防止装备协调件误关界面。 */
        default boolean isBusyWithHandSwap() {
            return false;
        }

        /** 重置平滑前瞻镜头航向，在换路、停走或交回控制权后重新对正路线方向。 */
        default void resetCourse() {}

        BlockPos suspectedBlockedCell();
        Problem lastProblem();
        void stopSubActions();
    }

    /** 单次运行回连驱动宿主的排班与共享服务视图。 */
    interface RunHost {
        NavPlanner planner();
        NavPlanPool.PlanScheduler scheduler();
        WalkPlayerSensor sensor();
        SnapshotCapturer capturer();
        ItemsToKeep itemsToKeep();
        void drive(ServerWalkRun caller, TickContext tick);
        void requeue(ServerWalkRun run);
        void releaseOrDrop(ServerWalkRun run);
    }
}
