// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation.engine;

import org.maiwithu.maicraft.behavior.navigation.NavigationObstacles;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;
import static org.maiwithu.maicraft.behavior.navigation.engine.ClientWalkDriverTestDoubles.ClientRig;
import static org.maiwithu.maicraft.behavior.navigation.engine.ClientWalkDriverTestDoubles.StubCatchesFall;
import static org.maiwithu.maicraft.behavior.navigation.engine.ClientWalkDriverTestDoubles.twoTickAction;

import org.maiwithu.maicraft.behavior.interaction.Interactions;
import org.maiwithu.maicraft.behavior.inventory.ItemsToKeep;
import org.maiwithu.maicraft.behavior.inventory.hands.MovesToMainhand;
import org.maiwithu.maicraft.behavior.navigation.TerrainPermit;
import org.maiwithu.maicraft.behavior.navigation.WalkReport;
import org.maiwithu.maicraft.behavior.navigation.WalkRun;
import org.maiwithu.maicraft.behavior.navigation.debug.NavigationPathSnapshot;
import org.maiwithu.maicraft.behavior.navigation.goal.GoalCompiler;
import org.maiwithu.maicraft.behavior.navigation.spi.FlyUpGear;
import org.maiwithu.maicraft.behavior.navigation.spi.NavSolidEntityObstacles;
import org.maiwithu.maicraft.behavior.navigation.spi.ObstacleSource;
import org.maiwithu.maicraft.behavior.navigation.spi.StowBeforeWalking;
import org.maiwithu.maicraft.behavior.survival.SuicideWayOut;
import org.maiwithu.maicraft.game.interaction.DigToolRule;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.event.TaskEventSink;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.Interruptibility;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 离线验证第二批原语逐刻控制逻辑（柱跳、安全下挖、高空救援下落、喷气背包飞升）
 * 以及 {@link ClientWalkDriver} 全部协调能力（装备开关、落地救援与记账、动态障碍等待、
 * F8 人工接管与交回续走、调试路径快照、寻死出路建议与依赖默认值）。
 */
class ClientWalkDriverTest {

    @Test
    void 柱跳识别安全下挖居中阈值与空中停稳红线准确判断() {
        BlockPos from = new BlockPos(4, 5, 4);
        NavMove pillarMove = new NavMove(NavMove.Kind.PILLAR_UP, from, from.above(),
                26.0, 0, List.of(), List.of(from), List.of(), false);
        assertTrue(NavStepBlockWork.isPillarPlacement(pillarMove, from));

        NavMove digDownMove = new NavMove(NavMove.Kind.DIG_DOWN, from, from.below(),
                6.0, 1, List.of(from.below()), List.of(), List.of(), false);
        // 偏离出发格中心 (4.5, 4.5) 超过 0.24 格且着地时要求先轻柔居中。
        assertTrue(NavStepBlockWork.needsDigDownCentering(digDownMove, from.below(), 4.80, 4.50, true));
        assertFalse(NavStepBlockWork.needsDigDownCentering(digDownMove, from.below(), 4.65, 4.55, true));
        assertFalse(NavStepBlockWork.needsDigDownCentering(digDownMove, from.below(), 4.80, 4.50, false));
        assertFalse(NavStepBlockWork.needsDigDownCentering(pillarMove, from.below(), 4.80, 4.50, true));

        // 飞升、高空救援下落与柱跳在半空时均视为停下不安全，着地后恢复安全。
        assertTrue(NavMoveStepper.isMoveMidAirUnsafe(NavMove.Kind.FLY_UP, false, false, false, false, false));
        assertTrue(NavMoveStepper.isMoveMidAirUnsafe(NavMove.Kind.RESCUE_FALL, false, false, false, false, false));
        assertTrue(NavMoveStepper.isMoveMidAirUnsafe(NavMove.Kind.PILLAR_UP, false, false, false, false, false));
        assertFalse(NavMoveStepper.isMoveMidAirUnsafe(NavMove.Kind.FLY_UP, true, false, false, false, false));
        assertFalse(NavMoveStepper.isMoveMidAirUnsafe(NavMove.Kind.RESCUE_FALL, true, false, false, false, false));
        assertFalse(NavMoveStepper.isMoveMidAirUnsafe(NavMove.Kind.PILLAR_UP, true, false, false, false, false));
    }

    @Test
    void 喷气背包飞升逐阶段物理控制覆盖全部七条分支且绝不潜行() {
        BlockPos from = new BlockPos(2, 1, 2);
        BlockPos to = new BlockPos(3, 6, 2);

        // 着地踩稳目标格 -> 完成。
        assertEquals(NavMoveStepper.FlyUpAction.COMPLETED,
                NavMoveStepper.decideFlyUp(from, to, to, new Vec3(3.5, 6.0, 2.5), true, true));
        // 掉到起点下方 -> 立即重算。
        assertEquals(NavMoveStepper.FlyUpAction.NEEDS_REPLAN,
                NavMoveStepper.decideFlyUp(from, to, new BlockPos(2, 0, 2), new Vec3(2.5, 0.2, 2.5), false, true));
        // 装备未就绪：着地等待开启，半空立即重算。
        assertEquals(NavMoveStepper.FlyUpAction.WAIT_GEAR,
                NavMoveStepper.decideFlyUp(from, to, from, new Vec3(2.5, 1.0, 2.5), true, false));
        assertEquals(NavMoveStepper.FlyUpAction.NEEDS_REPLAN,
                NavMoveStepper.decideFlyUp(from, to, new BlockPos(2, 4, 2), new Vec3(2.5, 4.0, 2.5), false, false));
        // 高度不足且距目标顶面较远 -> 纯垂直拉升。
        assertEquals(NavMoveStepper.FlyUpAction.ASCEND_PURE,
                NavMoveStepper.decideFlyUp(from, to, new BlockPos(2, 4, 2), new Vec3(2.5, 4.0, 2.5), false, true));
        // 高度接近 to.y + 0.2 且水平未对正 -> 提前轻推向目标防脚尖勾沿。
        assertEquals(NavMoveStepper.FlyUpAction.ASCEND_NUDGE,
                NavMoveStepper.decideFlyUp(from, to, new BlockPos(2, 6, 2), new Vec3(2.5, 6.24, 2.5), false, true));
        // 高度越过 to.y + 0.3 且水平未对正 -> 横向飞向落点。
        assertEquals(NavMoveStepper.FlyUpAction.MOVE_HORIZONTAL,
                NavMoveStepper.decideFlyUp(from, to, new BlockPos(2, 6, 2), new Vec3(2.5, 6.40, 2.5), false, true));
        // 到达目标正上方 -> 松键悬停柔和下落，绝不按潜行。
        assertEquals(NavMoveStepper.FlyUpAction.HOVER_DESCEND,
                NavMoveStepper.decideFlyUp(from, to, to, new Vec3(3.45, 6.35, 2.52), false, true));
    }

    @Test
    void 喷气背包飞升前先地面开启装备飞升中报flyingUp落地后自动收起() {
        // 搭建 5 格高台：起点 (2, 1, 2)，高台表面 (3..6, 6, 2)，目标 (5, 6, 2)。
        NavWorldSnapshot cliff = NavWorldSnapshot.builder(0, 0, 0, 8, 10, 5)
                .fillAir()
                .fillFloor(0)
                .fillBox(3, 1, 0, 7, 5, 4, NavWorldSnapshot.Builder.defaultSolid(false))
                .build();

        AtomicBoolean jetpackOn = new AtomicBoolean(false);
        AtomicInteger prepareCalls = new AtomicInteger();
        AtomicInteger stowCalls = new AtomicInteger();
        FlyUpGear gear = new FlyUpGear() {
            @Override public Optional<Reach> reach(PlayerContext ctx) {
                return Optional.of(new Reach(16, 4.0));
            }
            @Override public boolean ready(PlayerContext ctx) {
                return jetpackOn.get();
            }
            @Override public Action prepare(PlayerContext ctx) {
                prepareCalls.incrementAndGet();
                return twoTickAction(() -> jetpackOn.set(true), true);
            }
        };
        StowBeforeWalking stow = ctx -> {
            if (!jetpackOn.get()) return Optional.empty();
            stowCalls.incrementAndGet();
            return Optional.of(twoTickAction(() -> jetpackOn.set(false), true));
        };

        ClientRig rig = new ClientRig(new BlockPos(2, 1, 2), (c, s, o) -> cliff);
        rig.flyUpCapability = new NavPlanRequest.FlyUpCapability(16, 4.0);
        rig.flyUpGears = List.of(gear);
        rig.stowGears = List.of(stow);

        WalkRun run = rig.driver.start(GoalCompiler.standOn(new BlockPos(5, 6, 2)), TerrainPermit.WALK_ONLY);

        boolean sawFlyingUpTrue = false;
        for (int i = 0; i < 40 && run.report().state() != WalkReport.State.ARRIVED
                && run.report().state() != WalkReport.State.FAILED; i++) {
            rig.tick(run);
            if (rig.driver.flyingUp()) {
                sawFlyingUpTrue = true;
            }
        }

        assertEquals(WalkReport.State.ARRIVED, run.report().state());
        assertEquals(new BlockPos(5, 6, 2), run.report().feet());
        assertTrue(prepareCalls.get() >= 1, "执行飞升步前应先开启喷气背包");
        assertTrue(sawFlyingUpTrue, "飞升步开启装备就绪后 driver.flyingUp() 应为真");
        assertTrue(stowCalls.get() >= 1, "飞升落地进入平走步后应自动收起喷气背包");
        assertFalse(jetpackOn.get(), "收起完成后喷气背包应处于关闭状态");
    }

    @Test
    void 喷气背包开启失败时触发重算而非原地死等() {
        NavWorldSnapshot cliff = NavWorldSnapshot.builder(0, 0, 0, 8, 10, 5)
                .fillAir()
                .fillFloor(0)
                .fillBox(3, 1, 0, 7, 5, 4, NavWorldSnapshot.Builder.defaultSolid(false))
                .build();

        AtomicInteger prepareAttempts = new AtomicInteger();
        ClientRig rig = new ClientRig(new BlockPos(2, 1, 2), (c, s, o) -> cliff);
        rig.flyUpCapability = new NavPlanRequest.FlyUpCapability(16, 4.0);
        rig.flyUpGears = List.of(new FlyUpGear() {
            @Override public Optional<Reach> reach(PlayerContext ctx) {
                return Optional.of(new Reach(16, 4.0));
            }
            @Override public boolean ready(PlayerContext ctx) {
                return false;
            }
            @Override public Action prepare(PlayerContext ctx) {
                prepareAttempts.incrementAndGet();
                // 模拟开启失败后装备不再可用，下一次重算能正常回退或报无路。
                rig.flyUpCapability = NavPlanRequest.FlyUpCapability.NONE;
                return twoTickAction(() -> {}, false);
            }
        });

        WalkRun run = rig.driver.start(GoalCompiler.standOn(new BlockPos(5, 6, 2)), TerrainPermit.WALK_ONLY);
        for (int i = 0; i < 20 && run.report().state() != WalkReport.State.FAILED; i++) {
            rig.tick(run);
        }

        assertEquals(1, prepareAttempts.get());
        assertTrue(rig.captureCount.get() >= 2, "飞升装备开启失败后应立即触发重算");
        assertEquals(WalkReport.State.FAILED, run.report().state());
    }

    @Test
    void 高空救援下落备料收回期间禁止骤停且结束后保留救援经过与残留方块账本() {
        // 16 格高崖（净下落扣 13 血超过半血线，必须走 RESCUE_FALL）：起点高台 (1..2, 17, 2)，目标 (6, 1, 2)。
        NavWorldSnapshot dropWorld = NavWorldSnapshot.builder(0, 0, 0, 9, 20, 5)
                .fillAir()
                .fillFloor(0)
                .fillBox(0, 1, 0, 2, 16, 4, NavWorldSnapshot.Builder.defaultSolid(false))
                .build();

        BlockPos leftBlock = new BlockPos(3, 1, 2);
        StubCatchesFall rescue = new StubCatchesFall("minecraft:hay_block", leftBlock, true);
        ClientRig rig = new ClientRig(new BlockPos(2, 17, 2), (c, s, o) -> dropWorld);
        rig.hasScaffold = false;
        rig.landingCapability = new NavPlanRequest.LandingCapability(false, false, true, false, false);
        rig.plannedRescueFactory = () -> Optional.of(rescue);

        WalkRun run = rig.driver.start(GoalCompiler.standOn(new BlockPos(6, 1, 2)), TerrainPermit.TEMPORARY);

        boolean sawLandingInProgress = false;
        boolean sawUnsafeStopDuringRescue = false;
        for (int i = 0; i < 40 && run.report().state() != WalkReport.State.ARRIVED
                && run.report().state() != WalkReport.State.FAILED; i++) {
            rig.tick(run);
            if (rig.driver.landingInProgress()) {
                sawLandingInProgress = true;
                if (run.interruptibility() == Interruptibility.UNSAFE_TO_STOP) {
                    sawUnsafeStopDuringRescue = true;
                }
            }
        }

        assertEquals(WalkReport.State.ARRIVED, run.report().state());
        assertEquals(new BlockPos(6, 1, 2), run.report().feet());
        assertTrue(sawLandingInProgress, "高空救援过程中 landingInProgress() 应为真");
        assertTrue(sawUnsafeStopDuringRescue, "落地救援进行中不得允许安全骤停");
        // 运行结束后仍保留本趟救援经过与留在原地的方块供结算方读取。
        assertTrue(rig.driver.placedDuringCurrentWalk().contains(leftBlock));
        assertFalse(rig.driver.landingsDuringCurrentWalk().isEmpty());
        assertTrue(rig.driver.landingsDuringCurrentWalk().getFirst().contains("minecraft:hay_block"));
    }

    @Test
    void 高空下落现场无可用救援时绝不跳崖立即触发重算绕行() {
        // 16 格高崖，算路时以为有水桶，但站在崖边准备跳时现场探测已无可用救援（返回 empty -> BLOCKED）。
        NavWorldSnapshot dropWorld = NavWorldSnapshot.builder(0, 0, 0, 9, 20, 5)
                .fillAir()
                .fillFloor(0)
                .fillBox(0, 1, 0, 2, 16, 4, NavWorldSnapshot.Builder.defaultSolid(false))
                .build();

        ClientRig rig = new ClientRig(new BlockPos(2, 17, 2), (c, s, o) -> dropWorld);
        rig.hasScaffold = false;
        rig.landingCapability = new NavPlanRequest.LandingCapability(false, true, false, false, false);
        rig.plannedRescueFactory = () -> {
            // 现场发现无水桶，同时更新传感器状态让重算立刻放弃救援跳落。
            rig.landingCapability = NavPlanRequest.LandingCapability.NONE;
            return Optional.empty();
        };

        WalkRun run = rig.driver.start(GoalCompiler.standOn(new BlockPos(6, 1, 2)), TerrainPermit.TEMPORARY);
        for (int i = 0; i < 20 && run.report().state() != WalkReport.State.FAILED; i++) {
            rig.tick(run);
        }

        assertEquals(new BlockPos(2, 17, 2), rig.feet, "缺少救援时绝不能迈下悬崖");
        assertTrue(rig.captureCount.get() >= 2, "BLOCKED 应立即触发重算");
        assertEquals(WalkReport.State.FAILED, run.report().state());
        assertTrue(run.report().noRouteFromHere());
    }

    @Test
    void 人工接管立即清路线释放按键挂起交回控制权后从新位置重算续走() {
        NavWorldSnapshot flat = NavWorldSnapshot.builder(0, 0, 0, 14, 4, 4)
                .fillAir().fillFloor(0).build();
        ClientRig rig = new ClientRig(new BlockPos(1, 1, 1), (c, s, o) -> flat);
        WalkRun run = rig.driver.start(GoalCompiler.standOn(new BlockPos(10, 1, 1)), TerrainPermit.WALK_ONLY);

        // 先走两刻，确认有活动路线快照。
        rig.tick(run);
        rig.tick(run);
        Optional<NavigationPathSnapshot> beforeTakeover = rig.driver.currentPath();
        assertTrue(beforeTakeover.isPresent());
        assertFalse(beforeTakeover.get().points().isEmpty());
        assertEquals(1.08, beforeTakeover.get().points().getFirst().y, 1.0e-6);

        // 人按 F8 接管：路线清空、按键释放、本趟保留非终态挂起且后续刻不移动角色。
        int releaseBefore = rig.input.releasedCount;
        rig.driver.humanTookPlayer();
        assertTrue(rig.driver.currentPath().isEmpty());
        assertTrue(rig.input.releasedCount > releaseBefore);
        assertEquals(WalkReport.State.PLANNING, run.report().state());

        BlockPos movedByHuman = new BlockPos(6, 1, 1);
        rig.feet = movedByHuman;
        rig.position = Vec3.atBottomCenterOf(movedByHuman);
        int capturesWhileHuman = rig.captureCount.get();
        rig.tick(run);
        rig.tick(run);
        assertEquals(capturesWhileHuman, rig.captureCount.get(), "人工接管期间不应算路或推进角色");
        assertEquals(movedByHuman, rig.feet);

        // 交回控制权：从人工带到的新位置 (6, 1, 1) 重算并顺利走到目标 (10, 1, 1)。
        rig.driver.automationTookPlayer();
        for (int i = 0; i < 20 && run.report().state() != WalkReport.State.ARRIVED; i++) {
            rig.tick(run);
        }
        assertEquals(WalkReport.State.ARRIVED, run.report().state());
        assertEquals(new BlockPos(10, 1, 1), run.report().feet());
        assertTrue(rig.captureCount.get() > capturesWhileHuman);
        assertTrue(rig.driver.currentPath().isEmpty());
    }

    @Test
    void 不可达失败拼接寻死出路建议并校验默认依赖半径与硬碰撞实体前置() {
        NavWorldSnapshot enclosed = NavWorldSnapshot.builder(0, 0, 0, 8, 5, 8)
                .fillBox(0, 0, 0, 7, 4, 7, NavCell.pack(NavCell.SOLID, NavCell.FULL_TOP_SIXTEENTHS,
                        NavCell.FLAG_CAN_WALK_ON | NavCell.FLAG_PROTECTED, 15))
                .fillBox(2, 1, 2, 4, 2, 4, NavWorldSnapshot.Builder.defaultAir())
                .build();
        ClientRig rig = new ClientRig(new BlockPos(3, 1, 3), (c, s, o) -> enclosed);
        rig.driver.offerSuicideWith(() -> Optional.of(SuicideWayOut.WHEN_ON));
        rig.driver.reportTo(null);
        assertSame(TaskEventSink.NONE, rig.driver.currentEventSink());

        WalkRun run = rig.driver.start(GoalCompiler.standOn(new BlockPos(12, 1, 3)), TerrainPermit.ANY);
        ActionStatus status = rig.tick(run);
        assertTrue(status instanceof ActionStatus.Failed);
        assertEquals(WalkReport.State.FAILED, run.report().state());
        assertNotNull(run.report().problem().suggestion());
        assertTrue(run.report().problem().suggestion().contains("suicide"));

        // 校验 Dependencies.of 默认半径（32, 32, 24）与硬碰撞实体障碍源前置。
        WalkDriverDependencies deps = WalkDriverDependencies.ofClientDefaults(
                new Interactions(null),
                itemId -> Optional.empty(),
                DigToolRule.HELD,
                null, null, () -> ItemsToKeep.NOTHING, null, null);
        assertEquals(32, deps.snapshotHorizontalRadius());
        assertEquals(32, deps.snapshotVerticalDown());
        assertEquals(24, deps.snapshotVerticalUp());

        // 硬碰撞实体障碍源前置由障碍服务负责：装上联动来源后，唯一实现在前、联动来源随后。
        ObstacleSource modSource = (level, viewer, region, sink) -> {};
        NavigationObstacles service = new NavigationObstacles();
        service.install(List.of(modSource));
        List<ObstacleSource> combined = service.sources();
        assertEquals(2, combined.size());
        assertSame(NavSolidEntityObstacles.INSTANCE, combined.get(0));
        assertSame(modSource, combined.get(1));

        // 验证 close() 正常清理不抛异常且保留账本。
        rig.driver.close();
        assertTrue(rig.driver.currentPath().isEmpty());
    }

    @Test
    void 调试路径快照裁剪到上限并从当前步起算() {
        List<NavMove> moves = new ArrayList<>();
        BlockPos cursor = new BlockPos(0, 1, 0);
        for (int i = 0; i < NavigationPathSnapshot.MAX_POINTS + 20; i++) {
            BlockPos next = cursor.east();
            moves.add(NavMove.simple(NavMove.Kind.WALK, cursor, next, 4.63, 0, false));
            cursor = next;
        }
        NavPlan longPlan = NavPlan.complete(new BlockPos(0, 1, 0), cursor, moves, 1000.0, 10, 100L, false);

        Optional<NavigationPathSnapshot> snap = NavRunCoordinators.snapshotOf(longPlan, 10);
        assertTrue(snap.isPresent());
        assertEquals(NavigationPathSnapshot.MAX_POINTS, snap.get().points().size());
        assertEquals(0, snap.get().currentIndex());
        assertEquals(new Vec3(10.5, 1.08, 0.5), snap.get().points().getFirst());
        assertEquals(new Vec3(11.5, 1.08, 0.5), snap.get().steeringTarget());
        assertEquals(new Vec3(cursor.getX() + 0.5, 1.08, 0.5), snap.get().destination());
    }

    @Test
    void 动态障碍等待期间暂停步进并刷新停滞超时后触发重算() {
        NavMovingObstacleWait wait = new NavMovingObstacleWait();
        List<BlockPos> ahead = List.of(
                new BlockPos(1, 1, 1), new BlockPos(2, 1, 1), new BlockPos(3, 1, 1));
        List<AABB> train = List.of(new AABB(2.0, 1.0, 0.5, 3.0, 3.0, 1.5));

        assertTrue(wait.holds(10L, ahead, train));
        assertTrue(wait.waiting());
        assertFalse(wait.timedOutNeedReplan());
        // 等满 100 刻后放弃等待并标记需要重算。
        assertFalse(wait.holds(110L, ahead, train));
        assertTrue(wait.timedOutNeedReplan());
        wait.reset();
        assertFalse(wait.timedOutNeedReplan());
    }
}
