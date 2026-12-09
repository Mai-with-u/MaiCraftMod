// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation.engine;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;

import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.inventory.ItemsToKeep;
import org.maiwithu.maicraft.behavior.navigation.TerrainPermit;
import org.maiwithu.maicraft.behavior.navigation.WalkReport;
import org.maiwithu.maicraft.behavior.navigation.WalkRun;
import org.maiwithu.maicraft.behavior.navigation.goal.GoalCompiler;
import org.maiwithu.maicraft.game.interaction.InteractionSender;
import org.maiwithu.maicraft.game.interaction.PendingInteraction;
import org.maiwithu.maicraft.game.menu.MenuActions;
import org.maiwithu.maicraft.game.player.FallDamage;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.player.PlayerInput;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.Interruptibility;
import org.maiwithu.maicraft.kernel.task.TickContext;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 离线验证 {@link ServerWalkDriver}、{@link ServerWalkRun}、{@link NavPlanPool} 与 {@link NavStallTracker}
 * 的完整状态机与边界语义（空中安全停稳、续走、动态换目标、疾跑开关、无路失败、临时障碍绕行、垫块记账与分段重算）。
 */
class ServerWalkDriverTest {

    @Test
    void 后台有界算路池异步算路期间报正在算路并支持取消过时算路() throws InterruptedException {
        try (NavPlanPool pool = new NavPlanPool(2, 8)) {
            CountDownLatch started = new CountDownLatch(1);
            CountDownLatch gate = new CountDownLatch(1);
            NavWorldSnapshot flat = NavWorldSnapshot.builder(0, 0, 0, 10, 4, 4)
                    .fillAir().fillFloor(0).build();
            NavPlanner planner = new NavPlanner();

            NavPlanPool.PlanTicket first = pool.submit(() -> {
                started.countDown();
                try {
                    gate.await(2, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
                return planner.plan(flat, NavPlanRequest.of(
                        GoalCompiler.standOn(new BlockPos(8, 1, 1)), new BlockPos(1, 1, 1), TerrainPermit.WALK_ONLY));
            });
            assertTrue(started.await(2, TimeUnit.SECONDS));
            assertFalse(first.isDone());
            first.cancel();
            assertTrue(first.isCancelled());
            assertTrue(first.isDone());
            gate.countDown();

            NavPlanPool.PlanTicket second = pool.submit(() -> planner.plan(flat, NavPlanRequest.of(
                    GoalCompiler.standOn(new BlockPos(6, 1, 1)), new BlockPos(1, 1, 1), TerrainPermit.WALK_ONLY)));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (!second.isDone() && System.nanoTime() < deadline) {
                Thread.yield();
            }
            assertTrue(second.isDone());
            assertNotNull(second.pollResult());
            assertEquals(NavPlan.Status.COMPLETE, second.pollResult().status());
        }
    }

    @Test
    void 空中请求停下延迟到安全落地才停稳且停稳后可续走并到达() {
        NavWorldSnapshot flat = NavWorldSnapshot.builder(0, 0, 0, 12, 5, 4)
                .fillAir().fillFloor(0).build();
        TestRig rig = new TestRig(new BlockPos(1, 1, 1), (center, sacred, obstacles) -> flat);
        WalkRun run = rig.driver.start(GoalCompiler.standOn(new BlockPos(8, 1, 1)), TerrainPermit.WALK_ONLY);

        // 第 1 刻算路完成进入行走；第 2 刻把角色置于空中半程并请求停下。
        rig.tick(run);
        assertEquals(WalkReport.State.ON_THE_WAY, run.report().state());

        rig.onGround = false;
        rig.midAirUnsafe = true;
        rig.tick(run);
        assertEquals(Interruptibility.UNSAFE_TO_STOP, run.interruptibility());
        assertFalse(run.stop());
        assertEquals(WalkReport.State.ON_THE_WAY, run.report().state());
        assertFalse(run.stoppedSafely());

        // 落地回到安全边界，下一次推进立刻停稳释放输入。
        rig.onGround = true;
        rig.midAirUnsafe = false;
        ActionStatus stoppedStatus = rig.tick(run);
        assertTrue(stoppedStatus instanceof ActionStatus.Done);
        assertEquals(WalkReport.State.STOPPED, run.report().state());
        assertTrue(run.stoppedSafely());
        assertTrue(rig.input.releasedCount > 0);

        // 从停稳脚位续走直到到达目标。
        assertTrue(run.resume());
        assertEquals(WalkReport.State.PLANNING, run.report().state());
        for (int i = 0; i < 30 && run.report().state() != WalkReport.State.ARRIVED; i++) {
            rig.tick(run);
        }
        assertEquals(WalkReport.State.ARRIVED, run.report().state());
        assertEquals(new BlockPos(8, 1, 1), run.report().feet());
        // 已到达后不能再续走。
        assertFalse(run.resume());
    }

    @Test
    void 动态换目标接近原路线时延后重算方向偏离时立即重算并透传疾跑开关() {
        NavWorldSnapshot arena = NavWorldSnapshot.builder(0, 0, 0, 16, 4, 16)
                .fillAir().fillFloor(0).build();
        TestRig rig = new TestRig(new BlockPos(8, 1, 8), (center, sacred, obstacles) -> arena);
        WalkRun run = rig.driver.start(GoalCompiler.standOn(new BlockPos(14, 1, 8)), TerrainPermit.WALK_ONLY);

        run.allowSprint(false);
        rig.tick(run);
        assertEquals(1, rig.captureCount.get());
        rig.tick(run);
        assertFalse(rig.lastObservedSprintAllowed.get());

        // 目标只向东微移 1 格：原路线仍在向新目标靠近，不应立即废弃路线重算。
        assertTrue(run.retarget(GoalCompiler.standOn(new BlockPos(15, 1, 8))));
        assertEquals(WalkReport.State.ON_THE_WAY, run.report().state());
        rig.tick(run);
        assertEquals(1, rig.captureCount.get());

        // 目标突然反向换到西边：方向已偏离，立刻取消旧路线按新目标重算并开启疾跑走过去。
        run.allowSprint(true);
        assertTrue(run.retarget(GoalCompiler.standOn(new BlockPos(2, 1, 8))));
        assertEquals(WalkReport.State.PLANNING, run.report().state());
        for (int i = 0; i < 30 && run.report().state() != WalkReport.State.ARRIVED; i++) {
            rig.tick(run);
        }
        assertTrue(rig.captureCount.get() >= 2);
        assertTrue(rig.lastObservedSprintAllowed.get());
        assertEquals(WalkReport.State.ARRIVED, run.report().state());
        assertEquals(new BlockPos(2, 1, 8), run.report().feet());
        assertFalse(run.retarget(GoalCompiler.standOn(new BlockPos(4, 1, 8))));
    }

    @Test
    void 封闭石室立即报从这里到不了不空耗超时() {
        NavWorldSnapshot enclosed = NavWorldSnapshot.builder(0, 0, 0, 8, 5, 8)
                .fillBox(0, 0, 0, 7, 4, 7, NavCell.pack(NavCell.SOLID, NavCell.FULL_TOP_SIXTEENTHS,
                        NavCell.FLAG_CAN_WALK_ON | NavCell.FLAG_PROTECTED, 15))
                .fillBox(2, 1, 2, 4, 2, 4, NavWorldSnapshot.Builder.defaultAir())
                .build();
        TestRig rig = new TestRig(new BlockPos(3, 1, 3), (center, sacred, obstacles) -> enclosed);
        WalkRun run = rig.driver.start(GoalCompiler.standOn(new BlockPos(12, 1, 3)), TerrainPermit.ANY);

        ActionStatus status = rig.tick(run);
        assertTrue(status instanceof ActionStatus.Failed);
        assertEquals(WalkReport.State.FAILED, run.report().state());
        assertTrue(run.report().noRouteFromHere());
    }

    @Test
    void 连续卡住记录临时障碍触发重算绕行并准确记账垫块与挖块() {
        // 两条走廊：直走经过 (4,1,3) 和绕南路经过 (4,1,5)。前两次走向 (4,1,3) 时模拟卡住，
        // 记为临时障碍后重算绕南路走通，同时模拟步进器垫了一块并挖了一块，验证 ReadsPlacedBlocks 记账。
        BlockPos jammedCell = new BlockPos(4, 1, 3);
        BlockPos placedExample = new BlockPos(5, 0, 5);
        TestRig rig = new TestRig(new BlockPos(1, 1, 3), (center, sacred, obstacles) -> {
            NavWorldSnapshot.Builder b = NavWorldSnapshot.builder(0, 0, 0, 10, 4, 8)
                    .fillAir().fillFloor(0);
            obstacles.forEach(key -> {
                BlockPos pos = BlockPos.of(key);
                b.setDynamicObstacle(pos.getX(), pos.getY(), pos.getZ());
            });
            return b.build();
        });
        rig.stallAtCell = jammedCell;
        rig.extraPlaceOnStep = placedExample;
        rig.extraBreakOnStep = "5, 1, 5 的 minecraft:dirt";

        WalkRun run = rig.driver.start(GoalCompiler.standOn(new BlockPos(7, 1, 3)), TerrainPermit.NATURAL);
        for (int i = 0; i < 160 && run.report().state() != WalkReport.State.ARRIVED
                && run.report().state() != WalkReport.State.FAILED; i++) {
            rig.tick(run);
        }

        assertEquals(WalkReport.State.ARRIVED, run.report().state());
        assertEquals(new BlockPos(7, 1, 3), run.report().feet());
        assertTrue(rig.observedObstaclesSnapshot.stream().anyMatch(set -> set.contains(jammedCell.asLong())));
        assertTrue(rig.driver.placedDuringCurrentWalk().contains(placedExample));
        assertTrue(rig.driver.brokenDuringCurrentWalk().contains("5, 1, 5 的 minecraft:dirt"));
    }

    @Test
    void 目标超出快照半径时分段推进重算直至最终到达() {
        // 每次快照仅覆盖起点四周 6 格，目标在 16 格远处，验证多段 PARTIAL 路线接力走到终点。
        TestRig rig = new TestRig(new BlockPos(1, 1, 1), (center, sacred, obstacles) -> {
            int minX = center.getX() - 6;
            int maxX = center.getX() + 6;
            return NavWorldSnapshot.builder(minX, 0, 0, maxX, 4, 4)
                    .fillAir().fillFloor(0).build();
        });
        WalkRun run = rig.driver.start(GoalCompiler.standOn(new BlockPos(17, 1, 1)), TerrainPermit.WALK_ONLY);

        for (int i = 0; i < 60 && run.report().state() != WalkReport.State.ARRIVED; i++) {
            rig.tick(run);
        }
        assertEquals(WalkReport.State.ARRIVED, run.report().state());
        assertEquals(new BlockPos(17, 1, 1), run.report().feet());
        assertTrue(rig.captureCount.get() >= 3);
    }

    @Test
    void 水下持续缺氧无法浮出水面时触发重算并最终报从这里到不了() {
        // 模拟水下被石顶板挡住、眼睛始终在水下且氧气告急，紧急上浮每刻返回 WORKING；
        // 验证驱动不会死循环重置卡住计时，而是在超时后重算并累满换气上限报 failedNoRoute。
        NavWorldSnapshot flat = NavWorldSnapshot.builder(0, 0, 0, 12, 4, 4)
                .fillAir().fillFloor(0).build();
        TestRig rig = new TestRig(new BlockPos(1, 1, 1), (center, sacred, obstacles) -> flat);
        rig.inWater = true;
        rig.eyeInWater = true;
        rig.airSupply = 20;

        WalkRun run = rig.driver.start(GoalCompiler.standOn(new BlockPos(10, 1, 1)), TerrainPermit.WALK_ONLY);
        int maxTicks = ServerWalkRun.BREATH_ASCENT_LIMIT_TICKS * 4 + 20;
        for (int i = 0; i < maxTicks && run.report().state() != WalkReport.State.FAILED; i++) {
            rig.tick(run);
        }

        assertEquals(WalkReport.State.FAILED, run.report().state());
        assertTrue(run.report().noRouteFromHere());
        assertTrue(rig.captureCount.get() >= 2);
    }

    @Test
    void 柱跳垫块超时或遭服务端拒绝时立即转重算并触发障碍绕行() {
        // 验证柱跳超时阈值与服务端拒绝终态判别均直接返回 NEEDS_REPLAN。
        assertFalse(NavStepBlockWork.isPillarTimedOut(NavStepBlockWork.PILLAR_MAX_TICKS));
        assertTrue(NavStepBlockWork.isPillarTimedOut(NavStepBlockWork.PILLAR_MAX_TICKS + 1));
        assertEquals(NavWalkApi.StepResult.NEEDS_REPLAN,
                NavStepBlockWork.evaluatePillarTerminal(PendingInteraction.Status.CONFIRMED_NOT_APPLIED, true));
        assertEquals(NavWalkApi.StepResult.WORKING,
                NavStepBlockWork.evaluatePillarTerminal(PendingInteraction.Status.CONFIRMED_APPLIED, true));
        assertEquals(NavWalkApi.StepResult.WORKING,
                NavStepBlockWork.evaluatePillarTerminal(PendingInteraction.Status.CONFIRMED_NOT_APPLIED, false));

        // 模拟步进器因柱跳超时/拒绝反复返回 NEEDS_REPLAN：两次后将受阻格记入临时障碍并绕行到达目标。
        BlockPos rejectedCell = new BlockPos(4, 1, 3);
        TestRig rig = new TestRig(new BlockPos(1, 1, 3), (center, sacred, obstacles) -> {
            NavWorldSnapshot.Builder b = NavWorldSnapshot.builder(0, 0, 0, 10, 4, 8)
                    .fillAir().fillFloor(0);
            obstacles.forEach(key -> {
                BlockPos pos = BlockPos.of(key);
                b.setDynamicObstacle(pos.getX(), pos.getY(), pos.getZ());
            });
            return b.build();
        });
        rig.replanAtCell = rejectedCell;

        WalkRun run = rig.driver.start(GoalCompiler.standOn(new BlockPos(7, 1, 3)), TerrainPermit.TEMPORARY);
        for (int i = 0; i < 60 && run.report().state() != WalkReport.State.ARRIVED
                && run.report().state() != WalkReport.State.FAILED; i++) {
            rig.tick(run);
        }

        assertEquals(WalkReport.State.ARRIVED, run.report().state());
        assertTrue(rig.observedObstaclesSnapshot.stream().anyMatch(set -> set.contains(rejectedCell.asLong())));
    }

    @Test
    void 停稳报告停下原因自己叫的停被暂停的停与被让路的停各报各的() {
        NavWorldSnapshot flat = NavWorldSnapshot.builder(0, 0, 0, 12, 5, 4)
                .fillAir().fillFloor(0).build();
        TestRig rig = new TestRig(new BlockPos(1, 1, 1), (center, sacred, obstacles) -> flat);
        WalkRun run = rig.driver.start(GoalCompiler.standOn(new BlockPos(8, 1, 1)), TerrainPermit.WALK_ONLY);
        rig.tick(run);
        assertEquals(WalkReport.State.ON_THE_WAY, run.report().state());

        // 自己叫的停：站在地上现在就能停稳，报自己请求的停。
        assertTrue(run.stop());
        assertEquals(WalkReport.State.STOPPED, run.report().state());
        assertEquals(WalkReport.StopCause.REQUESTED, run.report().stopCause());

        // 已停稳的运行又被暂停：这次停的归属改记被暂停的停，恢复后调用方才从原地接着走。
        run.pause();
        assertEquals(WalkReport.StopCause.PAUSED, run.report().stopCause());
        // 暂停过的停稳运行又被叫停：归属改回自己叫的停，调用方按取消结算。
        assertTrue(run.stop());
        assertEquals(WalkReport.StopCause.REQUESTED, run.report().stopCause());

        // 被暂停的停：目标被暂停（生存需求插进来、GoalRunner 暂停）走的停，与取消分开报。
        assertTrue(run.resume());
        run.pause();
        assertEquals(WalkReport.State.STOPPED, run.report().state());
        assertEquals(WalkReport.StopCause.PAUSED, run.report().stopCause());

        // 被让路的停：另起一趟走向别处，旧运行几刻没人推进让出身体，是寻路自己停的。
        assertTrue(run.resume());
        WalkRun second = rig.driver.start(GoalCompiler.standOn(new BlockPos(3, 1, 1)), TerrainPermit.WALK_ONLY);
        for (int i = 0; i < 20 && run.report().stopCause() != WalkReport.StopCause.YIELDED; i++) {
            rig.tick(second);
        }
        assertEquals(WalkReport.State.STOPPED, run.report().state());
        assertEquals(WalkReport.StopCause.YIELDED, run.report().stopCause(), "让出身体不是谁对这一趟叫的停");
    }

    @Test
    void 停稳后带新目标续走从原地重算走向新目标() {
        NavWorldSnapshot flat = NavWorldSnapshot.builder(0, 0, 0, 12, 5, 8)
                .fillAir().fillFloor(0).build();
        TestRig rig = new TestRig(new BlockPos(1, 1, 1), (center, sacred, obstacles) -> flat);
        WalkRun run = rig.driver.start(GoalCompiler.standOn(new BlockPos(10, 1, 1)), TerrainPermit.WALK_ONLY);
        rig.tick(run);
        assertTrue(run.stop());

        // 带新目标续走：不收掉重开，从停稳的地方按新目标重新算路并走到。
        assertTrue(run.resumeWith(GoalCompiler.standOn(new BlockPos(4, 1, 4))));
        assertEquals(WalkReport.State.PLANNING, run.report().state());
        for (int i = 0; i < 30 && run.report().state() != WalkReport.State.ARRIVED; i++) {
            rig.tick(run);
        }
        assertEquals(WalkReport.State.ARRIVED, run.report().state());
        assertEquals(new BlockPos(4, 1, 4), run.report().feet());

        // 已经到达的运行续不上：带新目标续走也返回 false，调用方另开一趟。
        assertFalse(run.resumeWith(GoalCompiler.standOn(new BlockPos(6, 1, 1))));
    }

    @Test
    void 停稳续走保留这一趟垫下的方块账本() {
        // 垫块账本跟着运行走：被停下后续走不收账，收掉重开一趟两样全丢——这正是换续走要保住的东西。
        BlockPos placedExample = new BlockPos(5, 0, 5);
        NavWorldSnapshot flat = NavWorldSnapshot.builder(0, 0, 0, 12, 5, 8)
                .fillAir().fillFloor(0).build();
        TestRig rig = new TestRig(new BlockPos(1, 1, 1), (center, sacred, obstacles) -> flat);
        rig.extraPlaceOnStep = placedExample;
        WalkRun run = rig.driver.start(GoalCompiler.standOn(new BlockPos(10, 1, 1)), TerrainPermit.TEMPORARY);
        // 第 1 刻算路完成，第 2 刻迈出第一步垫上这块。
        rig.tick(run);
        rig.tick(run);
        assertTrue(rig.driver.placedDuringCurrentWalk().contains(placedExample));

        // 中途被停下再从原地续走：停稳前垫的方块还在账上，直到这趟走完照旧报给结算。
        assertTrue(run.stop());
        assertTrue(run.resume());
        for (int i = 0; i < 40 && run.report().state() != WalkReport.State.ARRIVED; i++) {
            rig.tick(run);
        }
        assertEquals(WalkReport.State.ARRIVED, run.report().state());
        assertTrue(rig.driver.placedDuringCurrentWalk().contains(placedExample), "续走不清垫块账本");
    }

    @Test
    void 悬空算路无路时等待落地或短暂退避_不在半空连刻重复采集快照() {
        // 全空无地面导致起点悬空算路立即返回 UNREACHABLE，且角色处于悬空态（onGround=false）。
        NavWorldSnapshot emptyAir = NavWorldSnapshot.builder(0, 0, 0, 8, 5, 4).fillAir().build();
        TestRig rig = new TestRig(new BlockPos(1, 2, 1), (center, sacred, obstacles) -> emptyAir);
        rig.onGround = false;
        WalkRun run = rig.driver.start(GoalCompiler.standOn(new BlockPos(6, 2, 1)), TerrainPermit.WALK_ONLY);

        // 第 1 刻首次采集并返回 UNREACHABLE，进入悬空等待退避。
        rig.tick(run);
        assertEquals(1, rig.captureCount.get());
        assertEquals(WalkReport.State.PLANNING, run.report().state());

        // 连续 3 刻仍悬在同一脚位：等待落地，不重复采集快照。
        rig.tick(run);
        rig.tick(run);
        rig.tick(run);
        assertEquals(1, rig.captureCount.get(), "原地悬空退避窗内不应连刻重复采集整图快照");

        // 角色落回地面后立即触发重算并如实结算无路。
        rig.onGround = true;
        rig.tick(run);
        assertEquals(2, rig.captureCount.get(), "落地站稳后应立刻触发重试");
        assertEquals(WalkReport.State.FAILED, run.report().state());
    }

    /** 离线驱动测试台：用同步算路调度与可控步进替身精确驱动 ServerWalkDriver 状态机。 */
    private static final class TestRig {
        final StubInput input = new StubInput();
        final AtomicInteger captureCount = new AtomicInteger();
        final AtomicBoolean lastObservedSprintAllowed = new AtomicBoolean(true);
        final List<LongSet> observedObstaclesSnapshot = new ArrayList<>();
        final ServerWalkDriver driver;

        BlockPos feet;
        Vec3 position;
        boolean onGround = true;
        boolean inWater;
        boolean eyeInWater;
        int airSupply = NavPlanRequest.DEFAULT_FULL_AIR;
        boolean midAirUnsafe;
        BlockPos stallAtCell;
        BlockPos replanAtCell;
        BlockPos extraPlaceOnStep;
        String extraBreakOnStep;
        long gameTick = 1L;

        private NavMove currentMove;

        TestRig(BlockPos startFeet, SnapshotFactory factory) {
            this.feet = startFeet;
            this.position = Vec3.atBottomCenterOf(startFeet);

            AtomicReference<PlayerContext> contextRef = new AtomicReference<>();
            NavWalkApi.WalkPlayerSensor sensor = new NavWalkApi.WalkPlayerSensor() {
                @Override public BlockPos feet(PlayerContext ctx) { return feet; }
                @Override public Vec3 position(PlayerContext ctx) { return position; }
                @Override public boolean onGround(PlayerContext ctx) { return onGround; }
                @Override public boolean inWater(PlayerContext ctx) { return inWater; }
                @Override public boolean eyeInWater(PlayerContext ctx) { return eyeInWater; }
                @Override public int airSupply(PlayerContext ctx) { return airSupply; }
                @Override public boolean hasScaffoldBlocks(PlayerContext ctx, ItemsToKeep keep) { return true; }
                @Override public FallDamage fallDamage(PlayerContext ctx) { return NavPlanRequest.DEFAULT_FALL_DAMAGE; }
                @Override public float maxHealth(PlayerContext ctx) { return NavPlanRequest.DEFAULT_MAX_HEALTH; }
            };

            NavWalkApi.SnapshotCapturer capturer = (ctx, center, sacred, temporaryObstacles) -> {
                captureCount.incrementAndGet();
                observedObstaclesSnapshot.add(temporaryObstacles);
                return factory.build(center, sacred, temporaryObstacles);
            };

            NavWalkApi.MoveStepDriver stepDriver = new NavWalkApi.MoveStepDriver() {
                @Override public void beginMove(NavMove move, NavMove lookAhead, boolean isFinalStep) {
                    currentMove = move;
                }

                @Override public NavWalkApi.StepResult step(TickContext tick, TerrainPermit permit, LongSet sacred,
                                                              boolean sprintAllowed, boolean urgentBreathAscent,
                                                              List<BlockPos> placedSink, List<String> brokenSink) {
                    lastObservedSprintAllowed.set(sprintAllowed);
                    if (urgentBreathAscent) {
                        // 模拟真实步进器在水下紧急上浮期间返回 WORKING（撞顶板无法浮出）。
                        return NavWalkApi.StepResult.WORKING;
                    }
                    if (currentMove == null) return NavWalkApi.StepResult.NEEDS_REPLAN;
                    if (replanAtCell != null && currentMove.to().equals(replanAtCell)) {
                        return NavWalkApi.StepResult.NEEDS_REPLAN;
                    }
                    if (stallAtCell != null && currentMove.to().equals(stallAtCell)) {
                        // 模拟卡在目标格前不动，等待停滞追踪器记入临时障碍。
                        return NavWalkApi.StepResult.MOVING;
                    }
                    if (extraPlaceOnStep != null && !placedSink.contains(extraPlaceOnStep)) {
                        placedSink.add(extraPlaceOnStep);
                    }
                    if (extraBreakOnStep != null && !brokenSink.contains(extraBreakOnStep)) {
                        brokenSink.add(extraBreakOnStep);
                    }
                    feet = currentMove.to();
                    position = Vec3.atBottomCenterOf(feet);
                    return NavWalkApi.StepResult.COMPLETED;
                }

                @Override public boolean isMidAirUnsafe(PlayerContext ctx) { return midAirUnsafe; }
                @Override public BlockPos suspectedBlockedCell() { return currentMove == null ? null : currentMove.to(); }
                @Override public Problem lastProblem() { return null; }
                @Override public void stopSubActions() { currentMove = null; }
            };

            this.driver = new ServerWalkDriver(
                    contextRef::get,
                    new NavPlanner(),
                    NavPlanPool.inlineScheduler(),
                    () -> ItemsToKeep.NOTHING,
                    sensor,
                    capturer,
                    () -> stepDriver);
            contextRef.set(new StubPlayerContext(input, () -> gameTick));
        }

        ActionStatus tick(WalkRun run) {
            long tickNow = gameTick++;
            PlayerContext ctx = new StubPlayerContext(input, () -> tickNow);
            return run.tick(new SimpleTick(tickNow, ctx));
        }
    }

    @FunctionalInterface
    private interface SnapshotFactory {
        NavWorldSnapshot build(BlockPos center, LongSet sacred, LongSet temporaryObstacles);
    }

    private record SimpleTick(long gameTick, PlayerContext player) implements TickContext {}

    private static final class StubPlayerContext implements PlayerContext {
        private final PlayerInput input;
        private final LongSupplier tickSupplier;

        StubPlayerContext(PlayerInput input, LongSupplier tickSupplier) {
            this.input = input;
            this.tickSupplier = tickSupplier;
        }

        @Override public PlayerInput input() { return input; }
        @Override public InteractionSender interactionSender() { return null; }
        @Override public MenuActions menuActions() { return null; }
        @Override public long gameTick() { return tickSupplier.getAsLong(); }
        @Override public boolean isCurrent() { return true; }
        @Override public boolean canInteractThisTick() { return true; }
        @Override public boolean tryClaimInteraction() { return true; }
    }

    private static final class StubInput implements PlayerInput {
        int releasedCount;

        @Override public boolean automationOwnsControls() { return true; }
        @Override public void applyMovement(Movement movement, long requestTick) {}
        @Override public void requestLook(float yaw, float pitch, long requestTick) {}
        @Override public void clearLook() {}
        @Override public void releaseAll() { releasedCount++; }
        @Override public void lookAt(Player player, Vec3 point) {}
        @Override public void halt(Player player) {}
    }
}
