// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap;

import org.maiwithu.maicraft.behavior.navigation.NavigationObstacles;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Block;
import org.maiwithu.maicraft.behavior.interaction.Interactions;
import org.maiwithu.maicraft.behavior.inventory.ItemsToKeep;
import org.maiwithu.maicraft.behavior.inventory.hands.MovesToMainhand;
import org.maiwithu.maicraft.behavior.landing.spi.FallBrake;
import org.maiwithu.maicraft.behavior.navigation.OthersBlockBroken;
import org.maiwithu.maicraft.behavior.navigation.TerrainPermit;
import org.maiwithu.maicraft.behavior.navigation.WalkRun;
import org.maiwithu.maicraft.behavior.navigation.WalkTo;
import org.maiwithu.maicraft.behavior.navigation.baritone.BaritoneInternals;
import org.maiwithu.maicraft.behavior.navigation.debug.NavigationPathSnapshot;
import org.maiwithu.maicraft.behavior.navigation.engine.ClientWalkDriver;
import org.maiwithu.maicraft.behavior.navigation.engine.WalkDriverDependencies;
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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 客户端寻路二选一适配器：按启动开关在 {@link BaritoneInternals} 与 {@link ClientWalkDriver} 之间统一转发
 * 寻路入口、垫块与挖路账本、联动装备接口、调试路线快照、人工接管切换以及坠落防护互斥判断。
 */
final class ClientWalkChoice implements WalkTo, ReadsPlacedBlocks, AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(ClientWalkChoice.class);

    private final ClientNavigationMode mode;
    private final BaritoneInternals baritone;
    private final ClientWalkDriver nativeDriver;

    private ClientWalkChoice(ClientNavigationMode mode, BaritoneInternals baritone, ClientWalkDriver nativeDriver) {
        this.mode = Objects.requireNonNull(mode, "mode");
        this.baritone = baritone;
        this.nativeDriver = nativeDriver;
    }

    /** 包装内嵌 Baritone 客户端寻路实现。 */
    static ClientWalkChoice baritone(BaritoneInternals baritone) {
        return new ClientWalkChoice(ClientNavigationMode.BARITONE,
                Objects.requireNonNull(baritone, "baritone"), null);
    }

    /** 包装自研纯世界客户端寻路驱动。 */
    static ClientWalkChoice nativeEngine(ClientWalkDriver driver) {
        return new ClientWalkChoice(ClientNavigationMode.NATIVE,
                null, Objects.requireNonNull(driver, "driver"));
    }

    /**
     * 按选中的客户端寻路模式构造对应实现并打印启动日志：自研模式将全部世界与交互依赖显式注入，
     * Baritone 模式沿用既有构造参数，不改变默认体验。
     */
    static ClientWalkChoice create(
            ClientNavigationMode mode,
            Supplier<PlayerContext> contexts,
            Interactions interactions,
            MovesToMainhand hands,
            DigToolRule digTools,
            Supplier<Protection> protection,
            Supplier<Set<String>> protectedLandmarks,
            ItemsToKeep kept,
            NavigationObstacles obstacles,
            Supplier<Set<Block>> painfulBlocks) {
        Objects.requireNonNull(mode, "mode");
        Objects.requireNonNull(kept, "kept");
        Objects.requireNonNull(digTools, "digTools");
        if (mode == ClientNavigationMode.NATIVE) {
            WalkDriverDependencies deps = WalkDriverDependencies.ofClientDefaults(
                    interactions, hands, digTools, protection, protectedLandmarks,
                    () -> kept, () -> obstacles, painfulBlocks);
            ClientWalkDriver driver = new ClientWalkDriver(contexts, deps);
            LOG.info("客户端寻路已启用自研纯世界寻路驱动（当前 -D{}=native，可通过 -D{}=native|baritone 切换）",
                    ClientNavigationMode.PROPERTY, ClientNavigationMode.PROPERTY);
            return nativeEngine(driver);
        }
        BaritoneInternals internals = new BaritoneInternals(kept, digTools, obstacles);
        LOG.info("客户端寻路已启用内嵌 Baritone 引擎（默认模式，可通过 -D{}=native|baritone 切换）",
                ClientNavigationMode.PROPERTY);
        return baritone(internals);
    }

    /** 当前选中的客户端寻路模式。 */
    ClientNavigationMode mode() {
        return mode;
    }

    @Override
    public WalkRun start(GoalCompiler.Compiled target, TerrainPermit permit) {
        return nativeDriver != null ? nativeDriver.start(target, permit) : baritone.start(target, permit);
    }

    @Override
    public WalkRun start(GoalCompiler.Compiled target, TerrainPermit permit, int partialRouteLimitTicks) {
        return nativeDriver != null
                ? nativeDriver.start(target, permit, partialRouteLimitTicks)
                : baritone.start(target, permit, partialRouteLimitTicks);
    }

    @Override
    public List<BlockPos> placedDuringCurrentWalk() {
        return nativeDriver != null ? nativeDriver.placedDuringCurrentWalk() : baritone.placedDuringCurrentWalk();
    }

    @Override
    public List<String> landingsDuringCurrentWalk() {
        return nativeDriver != null ? nativeDriver.landingsDuringCurrentWalk() : baritone.landingsDuringCurrentWalk();
    }

    @Override
    public List<String> trapEscapesDuringCurrentWalk() {
        return nativeDriver != null
                ? nativeDriver.trapEscapesDuringCurrentWalk()
                : baritone.trapEscapesDuringCurrentWalk();
    }

    @Override
    public List<OthersBlockBroken> othersBlocksBrokenDuringCurrentWalk() {
        return nativeDriver != null
                ? nativeDriver.othersBlocksBrokenDuringCurrentWalk()
                : baritone.othersBlocksBrokenDuringCurrentWalk();
    }

    @Override
    public List<String> brokenDuringCurrentWalk() {
        return nativeDriver != null ? nativeDriver.brokenDuringCurrentWalk() : baritone.brokenDuringCurrentWalk();
    }

    /** 接上走路前须收起装备的联动来源（例如误开的喷气背包）。 */
    void stowBeforeWalking(Supplier<List<StowBeforeWalking>> stows) {
        if (nativeDriver != null) {
            nativeDriver.stowBeforeWalking(stows);
        } else {
            baritone.stowBeforeWalking(stows);
        }
    }

    /** 接上垂直飞升装备的联动来源（例如喷气背包）。 */
    void flyUpGear(Supplier<List<FlyUpGear>> flyUps) {
        if (nativeDriver != null) {
            nativeDriver.flyUpGear(flyUps);
        } else {
            baritone.flyUpGear(flyUps);
        }
    }

    /** 接上高空空中刹车装备的联动来源。 */
    void fallBrakes(Supplier<List<FallBrake>> brakes) {
        if (nativeDriver != null) {
            nativeDriver.fallBrakes(brakes);
        } else {
            baritone.fallBrakes(brakes);
        }
    }

    /** 接上任务事件出口。 */
    void reportTo(TaskEventSink events) {
        if (nativeDriver != null) {
            nativeDriver.reportTo(events);
        } else {
            baritone.reportTo(events);
        }
    }

    /** 接上走不通时的寻死出路建议来源。 */
    void offerSuicideWith(SuicideWayOut wayOut) {
        if (nativeDriver != null) {
            nativeDriver.offerSuicideWith(wayOut);
        } else {
            baritone.offerSuicideWith(wayOut);
        }
    }

    /** 读取当前正在走的路线快照，供调试面板绘制路径预览。 */
    Optional<NavigationPathSnapshot> currentPath() {
        return nativeDriver != null ? nativeDriver.currentPath() : baritone.currentPath();
    }

    /** 玩家按 F8 接管角色：立即撤路线并释放寻路按键与朝向控制。 */
    void humanTookPlayer() {
        if (nativeDriver != null) {
            nativeDriver.humanTookPlayer();
        } else {
            baritone.humanTookPlayer();
        }
    }

    /** 玩家交回角色控制权：解除挂起标记，允许寻路从当前位置继续。 */
    void automationTookPlayer() {
        if (nativeDriver != null) {
            nativeDriver.automationTookPlayer();
        } else {
            baritone.automationTookPlayer();
        }
    }

    /**
     * 当前寻路是否正自行管理空中下落（计划内落地救援、空中刹车或喷气背包飞升），
     * 成立时生存需求的坠落防护主动让行，避免两套救援互抢视角与主手。
     */
    boolean handlesFall() {
        if (nativeDriver != null) {
            return nativeDriver.landingInProgress() || nativeDriver.flyingUp();
        }
        return BaritoneInternals.landingInProgress() || BaritoneInternals.flyingUp();
    }

    /** 客户端退出时释放自研寻路的后台算路线程池；Baritone 模式无需额外释放。 */
    @Override
    public void close() {
        if (nativeDriver != null) {
            nativeDriver.close();
        }
    }
}
