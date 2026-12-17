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
import org.maiwithu.maicraft.kernel.goal.Target;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.TickResult;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.maiwithu.maicraft.behavior.travel.settle.TravelTaskTestDoubles.HOME;

/** 出行手里拴绳牵着动物的同行：起步认出随行实体、控速、停步等待、提前终态与到达和牵行分开的回报。 */
class TravelLeashFollowTest {

    private static final UUID PIG = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID COW = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final UUID SELF = UUID.fromString("00000000-0000-0000-0000-00000000000a");
    private static final UUID OTHER = UUID.fromString("00000000-0000-0000-0000-00000000000b");
    private static final UUID KNOT = UUID.fromString("00000000-0000-0000-0000-00000000000c");

    private final FakeWorld world = new FakeWorld();
    private final FakePlaces places = new FakePlaces();
    private final FakeSeen seen = new FakeSeen();
    private final FakeWalks walks = new FakeWalks();
    private final FakePlaced placed = new FakePlaced();
    private final ProgressRecorder progress = new ProgressRecorder();
    private final TerrainPermit permit = TerrainPermit.NATURAL;
    private final TestTick tick = new TestTick();
    private final FakeLeashFacts leash = new FakeLeashFacts();

    private static LeashedCreature tiedTo(UUID id, UUID holder, boolean holderIsSelf, boolean knot, double distance) {
        return new LeashedCreature(id, "minecraft:pig", "1, 64, 2",
                holder == null ? null : new LeashLink(holder, knot, distance), holderIsSelf);
    }

    private TravelTask task() {
        DestinationResolver resolver = new DestinationResolver(world, places, seen);
        var ready = assertInstanceOf(DestinationResolver.Resolution.Ready.class,
                resolver.resolve(new Target.Position(12, 64, -2, null), 2));
        return new TravelTask(ready.destination(), 0, permit, walks, placed, progress, null, null, null, null, leash);
    }

    /** 推进到出结果为止；等随行实体的场给足刻数（等待满 10 秒要 200 刻以上）。 */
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
        // 起步识别：拴绳者是本人的猪算随行，全程照它的脚步走，到达时它在身边按跟随到达报。
        leash.put(tiedTo(PIG, SELF, true, false, 2));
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
        leash.put(tiedTo(PIG, OTHER, false, false, 2));
        walks.enqueue(new ScriptedWalk(WalkReport.arrived(HOME, false)));
        TaskResult result = runToFinish(task(), 50);

        assertEquals(TaskResult.Status.DONE, result.status());
        TravelSettlement details = assertInstanceOf(TravelSettlement.class, result.details());
        assertNull(details.leashedCompanions());
    }

    @Test
    void knotTetheredAnimalNearbyIsMentionedWithoutBlockingTheTrip() {
        // 拴在栏结上的动物不随行：报一句事实（走远会把绳拉断），不拦行程。
        leash.put(tiedTo(PIG, KNOT, false, true, 3));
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
        leash.put(tiedTo(PIG, SELF, true, false, 2));
        ScriptedWalk leg = new ScriptedWalk(
                WalkReport.onTheWay(new BlockPos(2, 64, 0), false),
                WalkReport.onTheWay(new BlockPos(3, 64, 0), false),
                WalkReport.onTheWay(new BlockPos(4, 64, 0), false),
                WalkReport.arrived(HOME, false));
        walks.enqueue(leg);
        TravelTask travel = task();
        travel.start(tick);
        assertTrue(travel.tick(tick) instanceof TickResult.Running);
        tick.nextTick();
        // 第二刻拉开距离：此后疾跑指令应是收起。
        leash.put(tiedTo(PIG, SELF, true, false, 5));
        travel.tick(tick);
        tick.nextTick();
        travel.tick(tick);

        List<Boolean> commands = leg.sprintCommands;
        assertTrue(commands.contains(true), "跟得紧时放开过疾跑：" + commands);
        assertFalse(commands.get(commands.size() - 1), "拉开后收起疾跑：" + commands);
        runToFinish(travel, 50);
    }

    @Test
    void waitsForStrayedCompanionThenContinuesSameWalk() {
        // 停步等待：随行实体超过停步线就站住等；它回到恢复线以内把同一趟运行续上，同段行程不清零。
        leash.put(tiedTo(PIG, SELF, true, false, 7));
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
        leash.put(tiedTo(PIG, SELF, true, false, 2));
        travel.tick(tick);
        tick.nextTick();
        travel.tick(tick);

        assertEquals(1, leg.resumes, "同一趟运行续上，不收掉重开");
        assertEquals(1, walks.started.size(), "同段行程不清零重算");
        TaskResult result = runToFinish(travel, 50);
        assertEquals(TaskResult.Status.DONE, result.status());
    }

    @Test
    void waitingTenSecondsStraightEndsEarlyAsLeftBehind() {
        // 停步连续满 10 秒没等到：提前终态按掉队回报，不等外部取消，也不走到终点才暴露。
        leash.put(tiedTo(PIG, SELF, true, false, 7));
        walks.enqueue(new ScriptedWalk(WalkReport.onTheWay(new BlockPos(2, 64, 0), false)));
        TaskResult result = runToFinish(task(), 400);

        assertEquals(TaskResult.Status.FAILED, result.status());
        assertTrue(result.problem().message().contains("掉队"), result.problem().message());
        TravelSettlement details = assertInstanceOf(TravelSettlement.class, result.details());
        assertNotNull(details.leashedCompanions());
        assertEquals(LeashCompanion.Ending.LEFT_BEHIND, details.leashedCompanions().get(0).ending());
    }

    @Test
    void snappedLeadEndsTheTripBeforeVanillaBreaksIt() {
        // 距离超过终态线（9 格）：不等原版断绳，整趟提前停下，写清是哪只、最后在哪。
        leash.put(tiedTo(PIG, SELF, true, false, 9.5));
        walks.enqueue(new ScriptedWalk(WalkReport.onTheWay(new BlockPos(2, 64, 0), false)));
        TaskResult result = runToFinish(task(), 50);

        assertEquals(TaskResult.Status.FAILED, result.status());
        assertTrue(result.problem().message().contains("minecraft:pig"), result.problem().message());
        assertTrue(result.problem().message().contains("1, 64, 2"), result.problem().message());
        TravelSettlement details = assertInstanceOf(TravelSettlement.class, result.details());
        assertEquals(LeashCompanion.Ending.LEFT_BEHIND, details.leashedCompanions().get(0).ending());
    }

    @Test
    void nearlySnappedTripKeepsTheCompanionBesideMeOutOfTheLeftBehindRow() {
        // 多头并牵一只超终态线：整趟提前停下，远的按掉队报，近的（2 格）报"行程停下时还在牵着"。
        leash.put(tiedTo(PIG, SELF, true, false, 9.5));
        leash.put(tiedTo(COW, SELF, true, false, 2));
        walks.enqueue(new ScriptedWalk(WalkReport.onTheWay(new BlockPos(2, 64, 0), false)));
        TaskResult result = runToFinish(task(), 50);

        assertEquals(TaskResult.Status.FAILED, result.status());
        TravelSettlement details = assertInstanceOf(TravelSettlement.class, result.details());
        assertEquals(LeashCompanion.Ending.LEFT_BEHIND, endingOf(details, PIG));
        assertEquals(LeashCompanion.Ending.STILL_TETHERED, endingOf(details, COW));
        assertFalse(result.problem().message().contains("2, 64, 2"), "收场说明不点名还在脚边的那只：" + result.problem().message());
    }

    @Test
    void waitingTimeoutSplitsLeftBehindFromStillTethered() {
        // 等待满 10 秒没等到：还在线外的（7 格，过停步线没过终态线）按掉队报，凑到恢复线内的（2 格）不冒充掉队。
        leash.put(tiedTo(PIG, SELF, true, false, 7));
        leash.put(tiedTo(COW, SELF, true, false, 2));
        walks.enqueue(new ScriptedWalk(WalkReport.onTheWay(new BlockPos(2, 64, 0), false)));
        TaskResult result = runToFinish(task(), 400);

        assertEquals(TaskResult.Status.FAILED, result.status());
        TravelSettlement details = assertInstanceOf(TravelSettlement.class, result.details());
        assertEquals(LeashCompanion.Ending.LEFT_BEHIND, endingOf(details, PIG));
        assertEquals(LeashCompanion.Ending.STILL_TETHERED, endingOf(details, COW));
    }

    private LeashCompanion.Ending endingOf(TravelSettlement details, UUID id) {
        return details.leashedCompanions().stream()
                .filter(row -> row.id().equals(id)).findFirst().orElseThrow().ending();
    }

    @Test
    void linkLostCompanionExitsWhileOthersKeepGoing() {
        // 连接消失逐个退出：一头退了随行如实报，另一头还在就继续走，到达时各按各的现场写。
        leash.put(tiedTo(PIG, SELF, true, false, 2));
        leash.put(tiedTo(COW, SELF, true, false, 2));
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

        assertEquals(TaskResult.Status.DONE, result.status(), "还有随行实体在，不提前终态");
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
        leash.put(tiedTo(PIG, SELF, true, false, 2));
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
        leash.put(tiedTo(PIG, null, false, false, 0));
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
        leash.put(tiedTo(PIG, SELF, true, false, 2));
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
        leash.put(tiedTo(PIG, null, false, false, 0));
        travel.tick(tick);
        TaskResult result = runToFinish(travel, 50);

        assertEquals(TaskResult.Status.DONE, result.status());
        TravelSettlement details = assertInstanceOf(TravelSettlement.class, result.details());
        assertEquals(LeashCompanion.Ending.LINK_GONE, details.leashedCompanions().get(0).ending());
        assertEquals("解下的拴绳回到了背包", details.leashedCompanions().get(0).leadWhere());
    }
}
