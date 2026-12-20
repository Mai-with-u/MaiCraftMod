// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.travel.settle;

import java.util.List;
import java.util.UUID;

import net.minecraft.core.BlockPos;

import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.navigation.TerrainPermit;
import org.maiwithu.maicraft.behavior.navigation.WalkReport;
import org.maiwithu.maicraft.behavior.permission.ReadsCreatureSituation.LeashLink;
import org.maiwithu.maicraft.behavior.permission.ReadsCreatureSituation.LeashedCreature;
import org.maiwithu.maicraft.behavior.travel.LeashCompanion;
import org.maiwithu.maicraft.behavior.travel.TravelFakes.FakeBag;
import org.maiwithu.maicraft.behavior.travel.TravelFakes.FakeLeashFacts;
import org.maiwithu.maicraft.behavior.travel.TravelFakes.FakePlaces;
import org.maiwithu.maicraft.behavior.travel.TravelFakes.FakePlaced;
import org.maiwithu.maicraft.behavior.travel.TravelFakes.FakePlayer;
import org.maiwithu.maicraft.behavior.travel.TravelFakes.FakeSeen;
import org.maiwithu.maicraft.behavior.travel.TravelFakes.FakeWalks;
import org.maiwithu.maicraft.behavior.travel.TravelFakes.FakeWorld;
import org.maiwithu.maicraft.behavior.travel.TravelFakes.ProgressRecorder;
import org.maiwithu.maicraft.behavior.travel.TravelFakes.ScriptedWalk;
import org.maiwithu.maicraft.behavior.travel.TravelFakes.TestTick;
import org.maiwithu.maicraft.behavior.travel.planning.DestinationResolver;
import org.maiwithu.maicraft.behavior.travel.planning.TravelWorldView;
import org.maiwithu.maicraft.kernel.goal.Target;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.TickResult;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.maiwithu.maicraft.behavior.travel.settle.TravelTaskTestDoubles.HOME;

/** 出行手里拴绳牵着动物的同行：起步认出随行实体、按下一步预测停步等、到达先收拢、连接消失逐个退出。 */
class TravelLeashFollowTest {

    private static final UUID PIG = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID COW = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final UUID SELF = UUID.fromString("00000000-0000-0000-0000-00000000000a");
    private static final UUID OTHER = UUID.fromString("00000000-0000-0000-0000-00000000000b");
    private static final UUID KNOT = UUID.fromString("00000000-0000-0000-0000-00000000000c");
    /** 测试里角色站在家格中心；随行实体坐标与距离都相对这里摆。 */
    private static final double HX = 12.5;
    private static final double HY = 64;
    private static final double HZ = -1.5;

    private final FakeWorld world = new FakeWorld();
    private final FakePlaces places = new FakePlaces();
    private final FakeSeen seen = new FakeSeen();
    private final FakeWalks walks = new FakeWalks();
    private final FakePlaced placed = new FakePlaced();
    private final ProgressRecorder progress = new ProgressRecorder();
    private final TerrainPermit permit = TerrainPermit.NATURAL;
    private final TestTick tick = new TestTick();
    private final FakeLeashFacts leash = new FakeLeashFacts();

    TravelLeashFollowTest() {
        world.motion = new TravelWorldView.Motion(HX, HY, HZ, 0, 0, 0);
    }

    /** 在离角色 (dx, dy, dz) 的位置拴一只随行实体；距离按三维直线算，与游戏里读到的连接一致。 */
    private static LeashedCreature near(UUID id, UUID holder, boolean holderIsSelf, boolean knot,
            double dx, double dy, double dz) {
        double x = HX + dx;
        double y = HY + dy;
        double z = HZ + dz;
        double distance = Math.sqrt(dx * dx + dy * dy + dz * dz);
        return new LeashedCreature(id, "minecraft:pig", "1, 64, 2",
                holder == null ? null : new LeashLink(holder, knot, distance), holderIsSelf,
                x, y, z, false, false);
    }

    private static LeashedCreature near(UUID id, double dx, double dy, double dz) {
        return near(id, SELF, true, false, dx, dy, dz);
    }

    private TravelTask task() {
        DestinationResolver resolver = new DestinationResolver(world, places, seen);
        var ready = assertInstanceOf(DestinationResolver.Resolution.Ready.class,
                resolver.resolve(new Target.Position(12, 64, -2, null), 2));
        return new TravelTask(ready.destination(), 0, permit, walks, placed, progress,
                world, null, null, null, leash);
    }

    /** 推进到出结果为止。 */
    private TaskResult runToFinish(TravelTask travel, int maxTicks) {
        travel.start(tick);
        for (int i = 0; i < maxTicks; i++) {
            TickResult result = travel.tick(tick);
            if (result instanceof TickResult.Finished finished) {
                return finished.result();
            }
            tick.nextTick();
        }
        throw new AssertionError("出行任务没有按脚本收场");
    }

    @Test
    void startRecognizesAnimalsLeashedToSelfAndReportsThemOnArrival() {
        // 起步识别：拴绳者是本人的猪算随行，全程照它的脚步走，到达收拢后按跟随到达报。
        leash.put(near(PIG, 2, 0, 0));
        ScriptedWalk leg = new ScriptedWalk(
                WalkReport.onTheWay(new BlockPos(4, 64, 0), false),
                WalkReport.arrived(HOME, false));
        walks.enqueue(leg);
        TaskResult result = runToFinish(task(), 50);

        assertEquals(TaskResult.Status.DONE, result.status());
        TravelSettlement details = assertInstanceOf(TravelSettlement.class, result.details());
        assertNotNull(details.leashedCompanions(), "随行实体逐只进结果细节");
        assertEquals(1, details.leashedCompanions().size());
        LeashCompanion.Report row = details.leashedCompanions().get(0);
        assertEquals(PIG, row.id());
        assertEquals("minecraft:pig", row.type());
        assertEquals(LeashCompanion.Ending.ARRIVED, row.ending());
        assertFalse(leg.sprintCommands.isEmpty(), "控速走疾跑通道：跟得紧放开了疾跑");
        assertTrue(leg.sprintCommands.get(leg.sprintCommands.size() - 1));
    }

    @Test
    void animalsLeashedToSomeoneElseAreNotCompanions() {
        // 拴绳者是别人的猪不算随行：不控速不等它，结果里没有随行细节。
        leash.put(near(PIG, OTHER, false, false, 2, 0, 0));
        walks.enqueue(new ScriptedWalk(WalkReport.arrived(HOME, false)));
        TaskResult result = runToFinish(task(), 50);

        assertEquals(TaskResult.Status.DONE, result.status());
        TravelSettlement details = assertInstanceOf(TravelSettlement.class, result.details());
        assertNull(details.leashedCompanions());
    }

    @Test
    void knotTetheredAnimalNearbyIsMentionedWithoutBlockingTheTrip() {
        // 拴在栏结上的动物不随行：报一句事实（走远会把绳拉断），不拦行程。
        leash.put(near(PIG, KNOT, false, true, 3, 0, 0));
        walks.enqueue(new ScriptedWalk(WalkReport.arrived(HOME, false)));
        TaskResult result = runToFinish(task(), 50);

        assertEquals(TaskResult.Status.DONE, result.status());
        assertTrue(result.summary().contains("栏结"), result.summary());
        TravelSettlement details = assertInstanceOf(TravelSettlement.class, result.details());
        assertNull(details.leashedCompanions(), "栏结上的动物不算随行实体");
    }

    @Test
    void spreadOutCompanionRetractsSprintWhileCloseCompanionKeepsIt() {
        // 控速：跟得紧疾跑放开；拉开到跟沿线外疾跑收起；判据是拴绳连接，主手拿什么无关（替身里没有主手）。
        leash.put(near(PIG, 2, 0, 0));
        ScriptedWalk leg = new ScriptedWalk(
                WalkReport.onTheWay(new BlockPos(2, 64, 0), false),
                WalkReport.onTheWay(new BlockPos(3, 64, 0), false),
                WalkReport.onTheWay(new BlockPos(4, 64, 0), false));
        walks.enqueue(leg);
        TravelTask travel = task();
        travel.start(tick);
        assertTrue(travel.tick(tick) instanceof TickResult.Running);
        tick.nextTick();
        // 第二刻拉开距离：此后疾跑指令应是收起。
        leash.put(near(PIG, 4.5, 0, 0));
        travel.tick(tick);
        tick.nextTick();
        travel.tick(tick);

        List<Boolean> commands = leg.sprintCommands;
        assertTrue(commands.contains(true), "跟得紧时放开过疾跑：" + commands);
        assertFalse(commands.get(commands.size() - 1), "拉开后收起疾跑：" + commands);
    }

    @Test
    void nextStepWouldLeaveFollowRangeStopsAndWaitsWithoutTimeout() {
        // 下一步会把随行实体甩到 5 格安全线外：收步等它；等很久也不按固定时限结束。
        leash.put(near(PIG, 4.5, 0, 0));
        world.motion = new TravelWorldView.Motion(HX, HY, HZ, -1, 0, 0);
        ScriptedWalk leg = new ScriptedWalk(WalkReport.onTheWay(new BlockPos(2, 64, 0), false));
        walks.enqueue(leg);
        TravelTask travel = task();
        travel.start(tick);
        assertTrue(travel.tick(tick) instanceof TickResult.Running, "第一步预测不通过：留在出行里等");
        assertTrue(leg.stopRequests >= 1, "向走到请求收步");
        for (int i = 0; i < 300; i++) {
            tick.nextTick();
            assertTrue(travel.tick(tick) instanceof TickResult.Running, "等待没有固定秒数时限，不提前失败");
        }
        assertFalse(leg.resumes > 0, "还没回到恢复线以内，不接着走");
    }

    @Test
    void waitsForStrayedCompanionThenContinuesSameWalk() {
        // 停步等待：随行实体超出预测安全线就站住等；它回到恢复线以内把同一趟运行续上，同段行程不清零。
        leash.put(near(PIG, 7, 0, 0));
        ScriptedWalk leg = new ScriptedWalk(
                WalkReport.onTheWay(new BlockPos(2, 64, 0), false),
                WalkReport.stopped(new BlockPos(2, 64, 0), false),
                WalkReport.onTheWay(new BlockPos(3, 64, 0), false),
                WalkReport.arrived(HOME, false));
        walks.enqueue(leg);
        TravelTask travel = task();
        travel.start(tick);
        assertTrue(travel.tick(tick) instanceof TickResult.Running, "第一刻就超线：请求停步等待");
        assertTrue(leg.stopRequests >= 1, "向走到请求停");
        tick.nextTick();
        // 它凑回来了：从停稳的运行续上接着走。
        leash.put(near(PIG, 2, 0, 0));
        travel.tick(tick);
        tick.nextTick();
        travel.tick(tick);

        assertEquals(1, leg.resumes, "同一趟运行续上，不收掉重开");
        assertEquals(1, walks.started.size(), "同段行程不清零重算");
        TaskResult result = runToFinish(travel, 50);
        assertEquals(TaskResult.Status.DONE, result.status());
    }

    @Test
    void blockedPathStopsForwardMotionUntilItCanFollowAgain() {
        // 下一步位置没有可走的跟随路径：收步等它，路径恢复后同一趟续走，不把等待交回模型。
        leash.put(near(PIG, 2, 0, 0));
        leash.reach(PIG, false);
        ScriptedWalk leg = new ScriptedWalk(
                WalkReport.onTheWay(new BlockPos(2, 64, 0), false),
                WalkReport.stopped(new BlockPos(2, 64, 0), false),
                WalkReport.onTheWay(new BlockPos(3, 64, 0), false),
                WalkReport.arrived(HOME, false));
        walks.enqueue(leg);
        TravelTask travel = task();
        travel.start(tick);
        assertTrue(travel.tick(tick) instanceof TickResult.Running);
        assertTrue(leg.stopRequests >= 1, "没有可走路径就收步");
        tick.nextTick();
        leash.reach(PIG, true);
        travel.tick(tick);
        tick.nextTick();
        travel.tick(tick);

        assertEquals(1, leg.resumes, "路径恢复后同一趟运行续上");
        assertEquals(1, walks.started.size(), "同段行程不清零重算");
        TaskResult result = runToFinish(travel, 50);
        assertEquals(TaskResult.Status.DONE, result.status());
    }

    @Test
    void blockedCompanionMakesSameWalkRetreatThenReturnToDestination() {
        // 随行实体没有可走的路：同一趟走到退回去接它，恢复后从身边重新算路去原目的地，不另起出行。
        leash.put(near(PIG, 2, 0, 0));
        leash.reach(PIG, false);
        ScriptedWalk leg = new ScriptedWalk(
                WalkReport.onTheWay(new BlockPos(2, 64, 0), false),
                WalkReport.stopped(new BlockPos(2, 64, 0), false));
        walks.enqueue(leg);
        TravelTask travel = task();
        travel.start(tick);
        assertTrue(travel.tick(tick) instanceof TickResult.Running);
        tick.nextTick();
        travel.tick(tick);

        assertEquals(1, leg.retargets.size(), "退回去接它：同一趟走到换目标");
        assertEquals(1, leg.resumes, "停稳后从原地续上去接它");
        assertEquals(1, walks.started.size(), "不新开出行，也不另起一趟走到");

        tick.nextTick();
        leash.reach(PIG, true);
        travel.tick(tick);
        assertEquals(2, leg.retargets.size(), "接到后换回原目的地重新算路");
        assertEquals(1, walks.started.size(), "恢复后还在同一趟走到里");

        leg.rerun(WalkReport.arrived(HOME, false));
        tick.nextTick();
        TaskResult result = assertInstanceOf(TickResult.Finished.class, travel.tick(tick)).result();
        assertEquals(TaskResult.Status.DONE, result.status());
    }

    @Test
    void blockedRouteSwitchesToCompanionReachableDetourThenContinuesToDestination() {
        // 换路：原路线随行实体过不去时，在脚边找一块它也能跟到的干地绕过去，落脚后换回原目的地。
        leash.put(near(PIG, 2, 0, 0));
        leash.reach(PIG, false);
        ScriptedWalk leg = new ScriptedWalk(
                WalkReport.onTheWay(new BlockPos(2, 64, 0), false),
                WalkReport.stopped(new BlockPos(2, 64, 0), false));
        walks.enqueue(leg);
        world.surface = 64;
        TravelTask travel = task();
        travel.start(tick);
        assertTrue(travel.tick(tick) instanceof TickResult.Running);
        tick.nextTick();
        travel.tick(tick);
        tick.nextTick();
        leash.reach(PIG, true);
        travel.tick(tick);

        assertEquals(2, leg.retargets.size(), "接上后换到绕行落脚点");
        BlockPos detour = leg.retargets.get(1).goal().center();
        assertNotEquals(HOME, detour, "绕行落脚点不是目的地本身");

        leg.rerun(WalkReport.arrived(detour, false));
        tick.nextTick();
        assertTrue(travel.tick(tick) instanceof TickResult.Running, "到绕行落脚点不算到目的地");
        assertTrue(walks.started.size() >= 2, "从绕行落脚点另开一段往目的地走");
        leg.rerun(WalkReport.arrived(HOME, false));
        tick.nextTick();
        TaskResult result = assertInstanceOf(TickResult.Finished.class, travel.tick(tick)).result();
        assertEquals(TaskResult.Status.DONE, result.status());
    }

    @Test
    void detourArrivalStartsOnwardWalkAsTheTaskAction() {
        // 绕行落脚后另开的那段走到必须成为任务当前推进的运行：不走阶段走向另开的话，
        // 基类还在逐刻推进已到达的旧段，旧段的"做完"跟新段的"正在算路"拼在一起，
        // 会冒出"走到报了做完，但到达情况不是到达：PLANNING"的内部错误。
        leash.put(near(PIG, 2, 0, 0));
        leash.reach(PIG, false);
        ScriptedWalk leg = new ScriptedWalk(
                WalkReport.onTheWay(new BlockPos(2, 64, 0), false),
                WalkReport.stopped(new BlockPos(2, 64, 0), false));
        ScriptedWalk onward = new ScriptedWalk(WalkReport.arrived(HOME, false));
        walks.enqueue(leg);
        walks.enqueue(onward);
        world.surface = 64;
        TravelTask travel = task();
        travel.start(tick);
        assertTrue(travel.tick(tick) instanceof TickResult.Running);
        tick.nextTick();
        travel.tick(tick);
        tick.nextTick();
        leash.reach(PIG, true);
        travel.tick(tick);

        leg.rerun(WalkReport.arrived(leg.retargets.get(1).goal().center(), false));
        tick.nextTick();
        assertTrue(travel.tick(tick) instanceof TickResult.Running, "到绕行落脚点不算到目的地");
        assertEquals(2, walks.started.size(), "从绕行落脚点另开一段往目的地走");
        tick.nextTick();
        TaskResult result = assertInstanceOf(TickResult.Finished.class, travel.tick(tick)).result();
        assertEquals(TaskResult.Status.DONE, result.status(), "另开的那段走到到达后出行如实完成");
    }

    @Test
    void retreatReachingCompanionWithoutAnyPathEndsAsLeftBehind() {
        // 退到随行实体身边它仍没有可走的路（且不在水里也不恐慌）：按走不下去收场，不把等待无限拖下去。
        leash.put(near(PIG, 2, 0, 0));
        leash.reach(PIG, false);
        walks.enqueue(new ScriptedWalk(
                WalkReport.onTheWay(new BlockPos(2, 64, 0), false),
                WalkReport.stopped(new BlockPos(2, 64, 0), false),
                WalkReport.arrived(new BlockPos(14, 64, -1), false)));
        TravelTask travel = task();
        travel.start(tick);
        assertTrue(travel.tick(tick) instanceof TickResult.Running);
        tick.nextTick();
        travel.tick(tick);
        tick.nextTick();
        TaskResult result = assertInstanceOf(TickResult.Finished.class, travel.tick(tick)).result();

        assertEquals(TaskResult.Status.FAILED, result.status());
        assertTrue(result.problem().message().contains("走不下去"), result.problem().message());
        TravelSettlement details = assertInstanceOf(TravelSettlement.class, result.details());
        assertEquals(LeashCompanion.Ending.LEFT_BEHIND, details.leashedCompanions().get(0).ending());
    }

    @Test
    void retreatWalkFailureEndsAsLeftBehind() {
        // 连退回去的路都没有：如实按走不下去收场，结果里写清它最后在哪。
        leash.put(near(PIG, 2, 0, 0));
        leash.reach(PIG, false);
        walks.enqueue(new ScriptedWalk(
                WalkReport.onTheWay(new BlockPos(2, 64, 0), false),
                WalkReport.stopped(new BlockPos(2, 64, 0), false),
                WalkReport.failed(Problem.of(Problem.Kind.STUCK, "退路被挡住"),
                        new BlockPos(2, 64, 0), false)));
        TravelTask travel = task();
        travel.start(tick);
        assertTrue(travel.tick(tick) instanceof TickResult.Running);
        tick.nextTick();
        travel.tick(tick);
        tick.nextTick();
        TaskResult result = assertInstanceOf(TickResult.Finished.class, travel.tick(tick)).result();

        assertEquals(TaskResult.Status.FAILED, result.status());
        assertTrue(result.problem().message().contains("走不下去"), result.problem().message());
        assertTrue(result.problem().message().contains("1, 64, 2"), result.problem().message());
        TravelSettlement details = assertInstanceOf(TravelSettlement.class, result.details());
        assertEquals(LeashCompanion.Ending.LEFT_BEHIND, details.leashedCompanions().get(0).ending());
    }

    @Test
    void companionInWaterWaitsAtShoreThenRestartsForwardWalk() {
        // 退到岸边、随行实体还在水里：继续等不误判走不下去；它出水能走后另开一段走到回目的地。
        LeashedCreature inWater = new LeashedCreature(PIG, "minecraft:pig", "1, 64, 2",
                new LeashLink(SELF, false, 2), true, HX + 2, HY, HZ, true, false);
        leash.put(inWater);
        leash.reach(PIG, false);
        ScriptedWalk leg = new ScriptedWalk(
                WalkReport.onTheWay(new BlockPos(2, 64, 0), false),
                WalkReport.stopped(new BlockPos(2, 64, 0), false),
                WalkReport.arrived(new BlockPos(14, 64, -1), false));
        walks.enqueue(leg);
        TravelTask travel = task();
        travel.start(tick);
        assertTrue(travel.tick(tick) instanceof TickResult.Running);
        tick.nextTick();
        travel.tick(tick);
        tick.nextTick();
        assertTrue(travel.tick(tick) instanceof TickResult.Running, "它还在水里：在岸边继续等，不误判走不下去");

        leash.put(near(PIG, 2, 0, 0));
        leash.reach(PIG, true);
        tick.nextTick();
        assertTrue(travel.tick(tick) instanceof TickResult.Running, "它出水了：同一趟出行重新算路");
        assertEquals(2, walks.started.size(), "倒退到它身边后另开一段走到往目的地走");

        leg.rerun(WalkReport.arrived(HOME, false));
        tick.nextTick();
        TaskResult result = assertInstanceOf(TickResult.Finished.class, travel.tick(tick)).result();
        assertEquals(TaskResult.Status.DONE, result.status());
    }

    @Test
    void retreatArrivalStartsOnwardWalkAsTheTaskAction() {
        // 倒退到随行实体身边后另开的那段走到同样必须成为任务当前推进的运行：
        // 已到达的旧段是终态，不再接换目标；不经阶段走向另开的话，基类还在推进旧段，
        // 旧段的"做完"跟新段的"正在算路"拼在一起，会冒出"报了做完但没到达"的内部错误。
        LeashedCreature inWater = new LeashedCreature(PIG, "minecraft:pig", "1, 64, 2",
                new LeashLink(SELF, false, 2), true, HX + 2, HY, HZ, true, false);
        leash.put(inWater);
        leash.reach(PIG, false);
        ScriptedWalk leg = new ScriptedWalk(
                WalkReport.onTheWay(new BlockPos(2, 64, 0), false),
                WalkReport.stopped(new BlockPos(2, 64, 0), false),
                WalkReport.arrived(new BlockPos(14, 64, -1), false));
        ScriptedWalk onward = new ScriptedWalk(WalkReport.arrived(HOME, false));
        walks.enqueue(leg);
        walks.enqueue(onward);
        TravelTask travel = task();
        travel.start(tick);
        assertTrue(travel.tick(tick) instanceof TickResult.Running);
        tick.nextTick();
        travel.tick(tick);
        tick.nextTick();
        assertTrue(travel.tick(tick) instanceof TickResult.Running, "它还在水里：在岸边继续等，不误判走不下去");

        leash.put(near(PIG, 2, 0, 0));
        leash.reach(PIG, true);
        tick.nextTick();
        assertTrue(travel.tick(tick) instanceof TickResult.Running, "它出水了：同一趟出行重新算路");
        tick.nextTick();
        TaskResult result = assertInstanceOf(TickResult.Finished.class, travel.tick(tick)).result();
        assertEquals(TaskResult.Status.DONE, result.status(), "另开的那段走到到达后出行如实完成");
    }

    @Test
    void arrivalWaitsForCompanionToGatherBeforeReportingArrived() {
        // 到达与牵行分开：人到了但随行实体还没收拢到 3 格恢复线内，先站着等它，不写"跟随到达"。
        leash.put(near(PIG, 4, 0, 0));
        walks.enqueue(new ScriptedWalk(WalkReport.arrived(HOME, false)));
        TravelTask travel = task();
        travel.start(tick);
        assertTrue(travel.tick(tick) instanceof TickResult.Running, "人到了但还没收拢：先等，不结算");
        for (int i = 0; i < 50; i++) {
            tick.nextTick();
            assertTrue(travel.tick(tick) instanceof TickResult.Running, "收拢前一直等，不冒充跟随到达");
        }
        leash.put(near(PIG, 2, 0, 0));
        tick.nextTick();
        TickResult done = travel.tick(tick);
        TaskResult result = assertInstanceOf(TickResult.Finished.class, done).result();
        assertEquals(TaskResult.Status.DONE, result.status());
        TravelSettlement details = assertInstanceOf(TravelSettlement.class, result.details());
        assertEquals(LeashCompanion.Ending.ARRIVED, details.leashedCompanions().get(0).ending());
    }

    @Test
    void arrivalSplitsGatheredAndBlockedCompanionsInsteadOfCallingThemArrived() {
        // 到达时随行实体仍确实无路可走：到达照报，身边的写跟随到达，被挡在后头的写走不下去。
        leash.put(near(PIG, 2, 0, 0));
        leash.put(near(COW, 2, 0, 0));
        leash.reach(COW, false);
        walks.enqueue(new ScriptedWalk(WalkReport.arrived(HOME, false)));
        TaskResult result = runToFinish(task(), 20);

        assertEquals(TaskResult.Status.DONE, result.status());
        TravelSettlement details = assertInstanceOf(TravelSettlement.class, result.details());
        LeashCompanion.Report pig = details.leashedCompanions().stream()
                .filter(row -> row.id().equals(PIG)).findFirst().orElseThrow();
        LeashCompanion.Report cow = details.leashedCompanions().stream()
                .filter(row -> row.id().equals(COW)).findFirst().orElseThrow();
        assertEquals(LeashCompanion.Ending.ARRIVED, pig.ending(), "身边能跟上的写跟随到达");
        assertEquals(LeashCompanion.Ending.LEFT_BEHIND, cow.ending(), "没跟上且无路的写走不下去");
    }

    @Test
    void linkLostCompanionExitsWhileOthersKeepGoing() {
        // 连接消失逐个退出：一头退了随行如实报，另一头还在就继续走，到达时各按各的现场写。
        leash.put(near(PIG, 2, 0, 0));
        leash.put(near(COW, 2, 0, 0));
        walks.enqueue(new ScriptedWalk(
                WalkReport.onTheWay(new BlockPos(2, 64, 0), false),
                WalkReport.onTheWay(new BlockPos(4, 64, 0), false),
                WalkReport.arrived(HOME, false)));
        TravelTask travel = task();
        travel.start(tick);
        assertTrue(travel.tick(tick) instanceof TickResult.Running);
        tick.nextTick();
        // 这一刻猪不见了（断绳后掉出加载区之类的现场）：退出随行，牛还在就继续走。
        leash.remove(PIG);
        travel.tick(tick);
        TaskResult result = runToFinish(travel, 50);

        assertEquals(TaskResult.Status.DONE, result.status(), "还有随行实体在，继续走完");
        TravelSettlement details = assertInstanceOf(TravelSettlement.class, result.details());
        assertEquals(2, details.leashedCompanions().size());
        LeashCompanion.Report pig = details.leashedCompanions().stream()
                .filter(row -> row.id().equals(PIG)).findFirst().orElseThrow();
        LeashCompanion.Report cow = details.leashedCompanions().stream()
                .filter(row -> row.id().equals(COW)).findFirst().orElseThrow();
        assertEquals(LeashCompanion.Ending.LINK_GONE, pig.ending());
        assertEquals("1, 64, 2", pig.lastSeenAt(), "退场时写最后目击位置");
        assertEquals(LeashCompanion.Ending.ARRIVED, cow.ending());
    }

    @Test
    void arrivalStillReportsDoneWhenCompanionWasLostEarlier() {
        // 到达与牵行分开：角色站进容差照报到达，早前丢了的随行实体另列在结果细节里。
        leash.put(near(PIG, 2, 0, 0));
        FakeBag bag = new FakeBag();
        bag.put("minecraft:lead", 1);
        tick.withPlayer(new FakePlayer(bag));
        walks.enqueue(new ScriptedWalk(
                WalkReport.onTheWay(new BlockPos(2, 64, 0), false),
                WalkReport.onTheWay(new BlockPos(4, 64, 0), false),
                WalkReport.arrived(HOME, false)));
        TravelTask travel = task();
        travel.start(tick);
        assertTrue(travel.tick(tick) instanceof TickResult.Running);
        tick.nextTick();
        // 这一刻猪绳断了：背包里没有多出拴绳，按断绳报，拴绳应掉在它最后所在的位置。
        leash.put(near(PIG, null, false, false, 2, 0, 0));
        travel.tick(tick);
        TaskResult result = runToFinish(travel, 50);

        assertEquals(TaskResult.Status.DONE, result.status(), "到达照报");
        assertTrue(result.summary().contains("走到了目的地"), result.summary());
        TravelSettlement details = assertInstanceOf(TravelSettlement.class, result.details());
        assertEquals(LeashCompanion.Ending.SNAPPED, details.leashedCompanions().get(0).ending());
        assertEquals(LeashCompanion.Ending.SNAPPED.word(), "断绳");
    }

    @Test
    void unropedCompanionIsToldApartFromSnappedByTheLeadComingBack() {
        // 手动解绳与断绳分得清：解绳这一刻背包里多出拴绳，报"拴绳回到了背包"。
        leash.put(near(PIG, 2, 0, 0));
        FakeBag bag = new FakeBag();
        bag.put("minecraft:lead", 1);
        tick.withPlayer(new FakePlayer(bag));
        walks.enqueue(new ScriptedWalk(
                WalkReport.onTheWay(new BlockPos(2, 64, 0), false),
                WalkReport.onTheWay(new BlockPos(4, 64, 0), false),
                WalkReport.arrived(HOME, false)));
        TravelTask travel = task();
        travel.start(tick);
        assertTrue(travel.tick(tick) instanceof TickResult.Running, "第一刻记下背包基线");
        tick.nextTick();
        // 解了绳：拴绳回到背包（1 → 2 条），猪退出随行。
        bag.stacks.clear();
        bag.put("minecraft:lead", 2);
        leash.put(near(PIG, null, false, false, 2, 0, 0));
        travel.tick(tick);
        TaskResult result = runToFinish(travel, 50);

        assertEquals(TaskResult.Status.DONE, result.status());
        TravelSettlement details = assertInstanceOf(TravelSettlement.class, result.details());
        assertEquals(LeashCompanion.Ending.LINK_GONE, details.leashedCompanions().get(0).ending());
        assertEquals("解下的拴绳回到了背包", details.leashedCompanions().get(0).leadWhere());
    }
}
