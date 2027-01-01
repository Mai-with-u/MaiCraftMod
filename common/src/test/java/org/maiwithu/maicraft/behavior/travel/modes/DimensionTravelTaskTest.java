// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.travel.modes;

import org.maiwithu.maicraft.behavior.experience.AttemptCollector;
import org.maiwithu.maicraft.behavior.experience.AttemptEnd;
import org.maiwithu.maicraft.behavior.experience.ActionExperience;
import org.maiwithu.maicraft.behavior.experience.AttemptLog;
import org.maiwithu.maicraft.behavior.experience.ExperienceMode;
import org.maiwithu.maicraft.game.player.PlayerContext;
import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.Deque;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Blocks;

import org.junit.jupiter.api.BeforeEach;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.navigation.WalkReport;
import org.maiwithu.maicraft.behavior.navigation.calc.NavGoal;
import org.maiwithu.maicraft.behavior.navigation.goal.GoalCompiler;
import org.maiwithu.maicraft.behavior.travel.spi.TravelVia;
import org.maiwithu.maicraft.game.player.BackpackStack;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.result.Attempt;
import org.maiwithu.maicraft.kernel.result.Change;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.CloseReason;
import org.maiwithu.maicraft.kernel.task.Interruptibility;
import org.maiwithu.maicraft.kernel.task.Task;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.kernel.task.TickResult;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.maiwithu.maicraft.behavior.travel.modes.DimensionTravelTaskTestDoubles.EAST_GATE;
import static org.maiwithu.maicraft.behavior.travel.modes.DimensionTravelTaskTestDoubles.ENTRANCE;
import static org.maiwithu.maicraft.behavior.travel.modes.DimensionTravelTaskTestDoubles.HeldSegment;
import static org.maiwithu.maicraft.behavior.travel.modes.DimensionTravelTaskTestDoubles.MAIN_LANDING;
import static org.maiwithu.maicraft.behavior.travel.modes.DimensionTravelTaskTestDoubles.OUTER_FEET;
import static org.maiwithu.maicraft.behavior.travel.modes.DimensionTravelTaskTestDoubles.OUTER_GATE;
import static org.maiwithu.maicraft.behavior.travel.modes.DimensionTravelTaskTestDoubles.OUTER_TARGET;
import static org.maiwithu.maicraft.behavior.travel.modes.DimensionTravelTaskTestDoubles.PLATFORM;
import static org.maiwithu.maicraft.behavior.travel.modes.DimensionTravelTaskTestDoubles.RARE;
import static org.maiwithu.maicraft.behavior.travel.modes.DimensionTravelTaskTestDoubles.followsTheTrip;
import static org.maiwithu.maicraft.behavior.travel.modes.DimensionTravelTaskTestDoubles.run;
import static org.maiwithu.maicraft.behavior.travel.modes.DimensionTravelTaskTestDoubles.tick;
import static org.maiwithu.maicraft.behavior.travel.modes.DimensionTravelTaskTestDoubles.touch;
import org.maiwithu.maicraft.behavior.travel.modes.EndIslands;
import org.maiwithu.maicraft.behavior.travel.modes.DimensionTravelDetails;
import org.maiwithu.maicraft.behavior.travel.planning.TravelDestination;
import org.maiwithu.maicraft.behavior.travel.planning.SameDimensionTravel;
import org.maiwithu.maicraft.behavior.travel.planning.JourneyTask;
import org.maiwithu.maicraft.behavior.travel.modes.EndIslands;
import org.maiwithu.maicraft.behavior.travel.modes.DimensionTravelDetails;
import org.maiwithu.maicraft.behavior.travel.TravelFakes;
import org.maiwithu.maicraft.behavior.travel.DimensionFakes;

/**
 * 跨维度段的任务：扫描没完成不收场、门没了换下一候选、20 秒进不去排除、
 * 维度变了才算到、先离门口再结算、没门且不许动地形就按没门结束；
 * 主世界一趟去外岛的坐标中途过折跃门、外岛一趟回主世界先过门回主岛，各自的失败收场；
 * 交给子任务的阶段（接着去坐标、建门、去要塞激活末地门）跟着整趟暂停、先到安全处再停、收尾。
 */
class DimensionTravelTaskTest {

    @BeforeAll
    static void bootMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }


    private DimensionFakes.FakeWorld world;
    private DimensionFakes.FakeContext context;
    private DimensionFakes.FakeWalks walks;
    private DimensionTravelServices services;

    @BeforeEach
    void setUp() {
        world = new DimensionFakes.FakeWorld();
        context = new DimensionFakes.FakeContext();
        walks = new DimensionFakes.FakeWalks();
        services = new DimensionTravelServices(world, () -> context, walks,
                new DimensionFakes.FakeObtain(), new DimensionFakes.FakeToMainhand(),
                new DimensionFakes.FakeUses(), permissions -> null, null,
                () -> List.of(), progress -> {}, null, null);
    }


    private void crossToNetherOnThirdRead() {
        world.touchScript.add(new AbstractMap.SimpleEntry<>(true, null));
        world.touchScript.add(new AbstractMap.SimpleEntry<>(true, null));
        world.touchScript.add(new AbstractMap.SimpleEntry<>(true,
                () -> world.dimension = DimensionRoute.NETHER));
    }

    private DimensionTravelTask taskToNether(Permissions permissions) {
        return new DimensionTravelTask(new DimensionTravelTask.Journey(
                DimensionRoute.NETHER, null, 128, 0, permissions), services, SameDimensionTravel.walkingOnly(services));
    }

    @Test
    void crossingUsesOnlySettledEntrancesInTheSameDimension() {
        BlockPos second = new BlockPos(-12, 64, 4);
        var a = new PortalFinder.Entrance(ENTRANCE, Set.of(ENTRANCE.asLong()));
        var b = new PortalFinder.Entrance(second, Set.of(second.asLong()));
        world.putPortal(Blocks.NETHER_PORTAL, second);
        world.enqueuePortals(new PortalFinder.Round(List.of(a, b), true));
        world.enqueuePortals(new PortalFinder.Round(List.of(b), true));
        crossToNetherOnThirdRead();
        var journey = new DimensionTravelTask.Journey(DimensionRoute.NETHER, null, 128, 0, Permissions.DEFAULT);
        var history = new ActionExperience();
        var applied = new AttemptCollector(history, AttemptLog.NONE, () -> 100, ExperienceMode.APPLY);
        var task = new DimensionTravelTask(journey, services, SameDimensionTravel.walkingOnly(services), applied);
        assertEquals(TaskResult.Status.DONE, run(task).status());
        assertEquals(2, history.size());
        assertTrue(history.snapshot().stream().anyMatch(row -> row.end() == AttemptEnd.BLOCKED
                && row.key().method().equals(ENTRANCE.toShortString())));
        assertTrue(history.snapshot().stream().anyMatch(row -> row.end() == AttemptEnd.DONE
                && row.anchor().dimension().equals(DimensionRoute.NETHER)));
        var passage = new PortalExperience(applied, journey);
        var candidates = List.of(a, a, b);
        assertEquals(b, passage.choose(DimensionRoute.OVERWORLD, world.feet, candidates));
        assertEquals(a, passage.choose(DimensionRoute.END, world.feet, candidates));
        var observe = new AttemptCollector(history, AttemptLog.NONE, () -> 101, ExperienceMode.OBSERVE);
        assertEquals(a, new PortalExperience(observe, journey).choose(DimensionRoute.OVERWORLD, world.feet, candidates));
    }

    @Test
    void actualLandingChangesTheOnwardRouteButNotDimensionOnlyTravel() {
        // 两扇门走过去一样远，过门时间也相同。只有第二扇的实际落点在目标附近。
        var a = new PortalFinder.Entrance(ENTRANCE, Set.of(ENTRANCE.asLong()));
        var other = new BlockPos(-6, 64, 8);
        var b = new PortalFinder.Entrance(other, Set.of(other.asLong()));
        var order = List.of(a, b);
        var history = new ActionExperience();
        var applied = new AttemptCollector(history, AttemptLog.NONE, () -> 100, ExperienceMode.APPLY);
        var goal = new DimensionTravelTask.Journey(DimensionRoute.NETHER, null, 128, 0, Permissions.DEFAULT);
        var passage = new PortalExperience(applied, goal);
        var start = new BlockPos(0, 64, 0);
        passage.advance(DimensionRoute.OVERWORLD, start, a.cell(), 1);
        passage.finish(AttemptEnd.DONE, "", new BlockPos(-50, 70, 8));
        passage.advance(DimensionRoute.OVERWORLD, start, b.cell(), 2);
        passage.finish(AttemptEnd.DONE, "", new BlockPos(50, 70, 8));
        assertEquals(a, passage.choose(DimensionRoute.OVERWORLD, start, order));
        for (var destination : List.of(WorldPosition.here(51, 70, 8),
                new WorldPosition(51, 70, 8, DimensionRoute.NETHER))) {
            var onward = new DimensionTravelTask.Journey(DimensionRoute.NETHER,
                    TravelDestination.confirmed(destination, 2), 128, 0, Permissions.DEFAULT);
            assertEquals(b, new PortalExperience(applied, onward).choose(DimensionRoute.OVERWORLD, start, order));
        }
    }

    @Test
    void scanIncompleteNeverConcludesNotFound() {
        // 扫描分刻推进：没扫完时任务不结束，也不冒充"没有"。
        world.enqueuePortals(new PortalFinder.Round(List.of(), false));
        DimensionTravelTask task = taskToNether(Permissions.DEFAULT);
        task.start(tick());
        assertFalse(task.tick(tick()) instanceof TickResult.Finished, "没扫完不下没找到的结论");
        assertFalse(task.tick(tick()) instanceof TickResult.Finished, "下一刻继续等扫描");
    }

    @Test
    void walksToDoorEntersAndSettlesAwayFromIt() {
        world.putPortal(Blocks.NETHER_PORTAL, ENTRANCE);
        world.enqueuePortals(new PortalFinder.Round(List.of(
                new PortalFinder.Entrance(ENTRANCE, Set.of(ENTRANCE.asLong(), ENTRANCE.above().asLong()))), true));
        crossToNetherOnThirdRead();
        DimensionTravelTask task = taskToNether(Permissions.DEFAULT);
        TaskResult result = run(task);

        assertEquals(TaskResult.Status.DONE, result.status(), result.summary() + " / " + result.problem());
        // 走向门口的导航目标把门格当要点到的方块并受保护：路线不穿门抄近路、不拆门。
        GoalCompiler.Compiled approach = walks.started.get(0);
        assertTrue(approach.sacred().contains(ENTRANCE.asLong()), "门格受保护");
        assertInstanceOf(NavGoal.GetToBlock.class, approach.goal(), "走到门口是站到门格旁边");
        assertEquals(2, walks.started.size(), "走近门口 + 离门口各走一段");
        DimensionTravelDetails details = (DimensionTravelDetails) result.details();
        assertEquals(DimensionRoute.NETHER, details.arrivedDimension());
        assertEquals(new WorldPosition(ENTRANCE.getX(), ENTRANCE.getY(), ENTRANCE.getZ(),
                DimensionRoute.OVERWORLD), details.portalAt());
    }

    @Test
    void standingInCoolingPortalStepsOutAndWaitsForLoadedLanding() {
        world.putPortal(Blocks.NETHER_PORTAL, ENTRANCE);
        world.enqueuePortals(new PortalFinder.Round(List.of(
                new PortalFinder.Entrance(ENTRANCE, Set.of(ENTRANCE.asLong()))), true));
        // 回程时还在门格，先离门。冷却结束后才进门，切换维度后地形比位置晚到。
        world.cooling = true;
        world.touchScript.add(touch(() -> world.cooling = false));
        world.landingDelay = 5;
        crossToNetherOnThirdRead();
        TaskResult result = run(taskToNether(Permissions.DEFAULT));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertEquals(0, world.landingDelay);
        assertEquals(3, walks.started.size(), "走近、冷却时退出、过门后离开落点");
    }

    @Test
    void doorGoneBeforeEntryTriesTheNextCandidate() {
        BlockPos second = new BlockPos(-12, 64, 4);
        world.putPortal(Blocks.NETHER_PORTAL, second);
        world.enqueuePortals(new PortalFinder.Round(List.of(
                new PortalFinder.Entrance(ENTRANCE, Set.of(ENTRANCE.asLong()))), true));
        world.enqueuePortals(new PortalFinder.Round(List.of(
                new PortalFinder.Entrance(second, Set.of(second.asLong()))), true));
        crossToNetherOnThirdRead();
        DimensionTravelTask task = taskToNether(Permissions.DEFAULT);
        TaskResult result = run(task);

        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        // 第一扇门进门前复核发现没了：排除并如实交代，最后进的是第二扇。
        assertTrue(result.attempts().stream().anyMatch(attempt -> attempt.result().contains("门方块已经不在了")),
                "进门前复核的交代要留在结果里：" + result.attempts());
        assertEquals(new WorldPosition(second.getX(), second.getY(), second.getZ(), DimensionRoute.OVERWORLD),
                ((DimensionTravelDetails) result.details()).portalAt());
    }

    @Test
    void approachFailureOnlyExcludesTheTriedEntrance() {
        world.putPortal(Blocks.NETHER_PORTAL, ENTRANCE);
        world.enqueuePortals(new PortalFinder.Round(List.of(
                new PortalFinder.Entrance(ENTRANCE, Set.of(ENTRANCE.asLong()))), true));
        world.enqueuePortals(new PortalFinder.Round(List.of(), false));
        world.enqueueScan();

        DimensionTravelTask task = taskToNether(Permissions.DEFAULT);
        TaskResult result = run(task);

        // 接近失败只排除这一格；扫描窗口已试败但没扫完，任务还在（另一侧仍在候选里）。
        assertTrue(result.attempts().stream().anyMatch(attempt -> attempt.tried().contains("6, 64, 8")),
                "试过哪个门口要写清楚：" + result.attempts());
        assertTrue(result.problem().message().contains("平整空地") || result.problem().kind() == Problem.Kind.NOT_FOUND,
                "失败交代现场：" + result.problem());
    }

    @Test
    void builtPortalIsWalkedThrough() {
        // 附近没门：建门子任务点着火、门面出现之后，回去找这扇门走进去，不按"没验出活门"收场。
        NetherPortalFrame frame = new NetherPortalFrame(new BlockPos(10, 65, 10), Direction.Axis.X, 2, 3);
        for (BlockPos cell : frame.frame()) {
            world.blocks.put(cell, Blocks.OBSIDIAN.defaultBlockState());
        }
        for (BlockPos cell : frame.interior()) {
            world.blocks.put(cell, Blocks.AIR.defaultBlockState());
        }
        world.carried = PortalBuilder.FLINT_AND_STEEL;
        world.enqueueScan(new DimensionWorldView.Scan(List.of(frame.cell(0, -1)), true));
        DimensionFakes.FakeUses lights = new DimensionFakes.FakeUses();
        lights.effects.add(() -> {
            for (BlockPos cell : frame.interior()) {
                world.blocks.put(cell, Blocks.NETHER_PORTAL.defaultBlockState());
            }
        });
        BlockPos doorway = frame.interior().get(0);
        world.enqueuePortals(new PortalFinder.Round(List.of(), true));
        world.enqueuePortals(new PortalFinder.Round(List.of(
                new PortalFinder.Entrance(doorway, Set.of(doorway.asLong()))), true));
        crossToNetherOnThirdRead();
        DimensionTravelServices building = new DimensionTravelServices(world, () -> context, walks,
                new DimensionFakes.FakeObtain(), new DimensionFakes.FakeToMainhand(), lights,
                permissions -> null, null, () -> List.of(), progress -> {}, null, null);
        TaskResult result = run(new DimensionTravelTask(new DimensionTravelTask.Journey(
                DimensionRoute.NETHER, null, 128, 0, Permissions.DEFAULT), building, SameDimensionTravel.walkingOnly(building)));

        assertEquals(TaskResult.Status.DONE, result.status(), result.summary() + " / " + result.problem());
        assertEquals(DimensionRoute.NETHER, ((DimensionTravelDetails) result.details()).arrivedDimension());
    }

    @Test
    void entryTimeoutExcludesTheDoor() {
        world.putPortal(Blocks.NETHER_PORTAL, ENTRANCE);
        world.enqueuePortals(new PortalFinder.Round(List.of(
                new PortalFinder.Entrance(ENTRANCE, Set.of(ENTRANCE.asLong()))), true));
        world.enqueuePortals(new PortalFinder.Round(List.of(), true));
        // 门一直在，身体一直没进门格：20 秒后排除这扇门，随后按没门走建门收场（附近也没有空地）。
        world.enqueueScan();
        DimensionTravelTask task = taskToNether(Permissions.DEFAULT);
        TaskResult result = run(task);

        assertEquals(TaskResult.Status.FAILED, result.status());
        assertTrue(result.attempts().stream().anyMatch(attempt -> attempt.result().contains("秒没能走进门格")),
                "20 秒进不去要如实交代：" + result.attempts());
    }

    @Test
    void noTerrainPermissionEndsWithoutBuildingOrAsking() {
        // change_blocks=none：没门就按没门结束并建议提许可，不开工建门、不向 LLM 提问。
        world.enqueuePortals(new PortalFinder.Round(List.of(), true));
        Permissions noChange = Permissions.DEFAULT.mergedWith(Permissions.BlockChanges.NONE,
                null, null, null, null, null);
        DimensionTravelTask task = taskToNether(noChange);
        TaskResult result = run(task);

        assertEquals(TaskResult.Status.FAILED, result.status());
        assertEquals(Problem.Kind.NOT_FOUND, result.problem().kind());
        assertTrue(result.problem().suggestion().contains("change_blocks"),
                "建议里写明提许可：" + result.problem().suggestion());
    }

    private DimensionTravelTask taskHomeFromTheEnd() {
        world.dimension = DimensionRoute.END;
        return new DimensionTravelTask(new DimensionTravelTask.Journey(
                DimensionRoute.OVERWORLD, null, 128, 0, Permissions.DEFAULT), services, SameDimensionTravel.walkingOnly(services));
    }

    @Test
    void litExitPortalIsWalkedIntoAndSettledAtTheRespawnPoint() {
        // 龙死了门亮着：不扫描，直接从出口门挑入口走过去跳进去；落在重生点，不再离落点几步。
        world.feet = new BlockPos(30, 61, 4);
        world.lightExitPortal();
        world.touchScript.add(touch(null));
        world.touchScript.add(touch(() -> {
            world.dimension = DimensionRoute.OVERWORLD;
            world.feet = new BlockPos(120, 70, -35);
        }));
        TaskResult result = run(taskHomeFromTheEnd());

        assertEquals(TaskResult.Status.DONE, result.status(), result.summary() + " / " + result.problem());
        assertEquals(1, walks.started.size(), "只走近门口一段，到了重生点不离落点");
        DimensionTravelDetails details = (DimensionTravelDetails) result.details();
        assertEquals(DimensionRoute.OVERWORLD, details.arrivedDimension());
        WorldPosition door = details.portalAt();
        assertEquals(DimensionRoute.END, door.dimension(), "用的门按末地坐标写");
        assertEquals(Blocks.END_PORTAL, world.blocks.get(new BlockPos(door.x(), door.y(), door.z())).getBlock(),
                "入口是出口门的门格：" + door);
        assertNull(details.expectedLanding(), "出口门落在重生点，没有换算预期");
        assertEquals(-1, details.landingOffset());
        assertFalse(details.oneWay(), "走出口门回来不再提回程要打龙");
        assertTrue(result.summary().contains("重生点"), result.summary());
        assertTrue(result.summary().contains("120, 70, -35"), "报实测落点：" + result.summary());
    }

    @Test
    void firstExitPlaysTheEndPoemAndItIsSkipped() {
        // 第一次过出口门原版放终末之诗：像按 Esc 一样关掉一次，原版随即把人送回去，结果里写明跳过了。
        world.lightExitPortal();
        world.touchScript.add(touch(() -> world.poemShowing = true));
        world.onPoemClosed = () -> {
            world.poemShowing = false;
            world.dimension = DimensionRoute.OVERWORLD;
        };
        TaskResult result = run(taskHomeFromTheEnd());

        assertEquals(TaskResult.Status.DONE, result.status(), result.summary() + " / " + result.problem());
        assertEquals(1, world.poemCloses, "关一次就够");
        assertTrue(result.summary().contains("终末之诗"), result.summary());
    }

    @Test
    void poemIsNeverTouchedOnOtherRoutes() {
        // 不是走出口门：屏幕上就算有那张界面也不去关，只认维度。
        world.poemShowing = true;
        world.putPortal(Blocks.NETHER_PORTAL, ENTRANCE);
        world.enqueuePortals(new PortalFinder.Round(List.of(
                new PortalFinder.Entrance(ENTRANCE, Set.of(ENTRANCE.asLong()))), true));
        crossToNetherOnThirdRead();
        TaskResult result = run(taskToNether(Permissions.DEFAULT));

        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertEquals(0, world.poemCloses);
    }

    @Test
    void unlitExitPortalSaysBeatTheDragonFirst() {
        // 门座在、门洞是空的：龙还活着，一步不走，说要先用 fight 打龙，不去找别的门。
        TaskResult result = run(taskHomeFromTheEnd());

        assertEquals(TaskResult.Status.FAILED, result.status());
        assertEquals(Problem.Kind.NOT_POSSIBLE_HERE, result.problem().kind());
        assertTrue(result.problem().message().contains("末影龙"), result.problem().message());
        assertTrue(result.problem().suggestion().contains("fight"), result.problem().suggestion());
        assertTrue(walks.started.isEmpty(), "门没亮不往哪儿走");
    }

    @Test
    void unloadedIslandCenterSaysGoBackToTheIsland() {
        // 主岛中心那一片没加载（人在外岛）：看不见门，不冒充"没亮"，也不自己往虚空那边走。
        world.exitLoaded = false;
        TaskResult result = run(taskHomeFromTheEnd());

        assertEquals(TaskResult.Status.FAILED, result.status());
        assertEquals(Problem.Kind.NOT_FOUND, result.problem().kind());
        assertTrue(result.problem().suggestion().contains("主岛"), result.problem().suggestion());
        assertTrue(walks.started.isEmpty());
    }

    @Test
    void onTheOuterIslandsTheSuggestionPointsAtTheEndGateway() {
        // 人在外岛：回主岛走不过去，建议里直接说用 via=end_gateway 过折跃门回去。
        world.exitLoaded = false;
        world.dimension = DimensionRoute.END;
        world.feet = new BlockPos(1100, 60, 0);
        TaskResult result = run(taskHomeFromTheEnd());

        assertEquals(Problem.Kind.NOT_FOUND, result.problem().kind());
        assertTrue(result.problem().suggestion().contains("via=end_gateway"), result.problem().suggestion());
    }

    @Test
    void respawnAnchorInTheNetherKeepsGoingThroughANetherPortal() {
        // 重生锚设在下界：出口门先送到下界，从那里接着走下界门回主世界，结果里先交代这一段。
        world.lightExitPortal();
        world.touchScript.add(touch(null));
        world.touchScript.add(touch(() -> {
            world.dimension = DimensionRoute.NETHER;
            world.feet = new BlockPos(10, 70, 10);
        }));
        world.putPortal(Blocks.NETHER_PORTAL, ENTRANCE);
        world.enqueuePortals(new PortalFinder.Round(List.of(
                new PortalFinder.Entrance(ENTRANCE, Set.of(ENTRANCE.asLong()))), true));
        world.touchScript.add(touch(null));
        world.touchScript.add(touch(() -> world.dimension = DimensionRoute.OVERWORLD));
        TaskResult result = run(taskHomeFromTheEnd());

        assertEquals(TaskResult.Status.DONE, result.status(), result.summary() + " / " + result.problem());
        assertTrue(result.summary().contains("重生锚"), result.summary());
        DimensionTravelDetails details = (DimensionTravelDetails) result.details();
        assertEquals(DimensionRoute.OVERWORLD, details.arrivedDimension());
        assertEquals(DimensionRoute.NETHER, details.portalAt().dimension(), "后一段用的是下界门");
        assertEquals(3, walks.started.size(), "走近出口门、走近下界门、离下界门落点各一段");
    }

    @Test
    void everyExitCellTriedEndsUnreachableWithEachReason() {
        // 门洞边一格都走不过去：二十格逐个排除，不去找别的门；每格的原因各记一条，条数就是门格数。
        world.lightExitPortal();
        for (int i = 0; i < 20; i++) {
            walks.enqueue(new TravelFakes.ScriptedWalk(WalkReport.failed(
                    Problem.of(Problem.Kind.UNREACHABLE, "门洞边被围死了"), new BlockPos(30, 61, 4), false)));
        }
        TaskResult result = run(taskHomeFromTheEnd());

        assertEquals(TaskResult.Status.FAILED, result.status());
        assertEquals(Problem.Kind.UNREACHABLE, result.problem().kind());
        assertTrue(result.problem().message().contains("20 个门格"), result.problem().message());
        assertEquals(20, result.attempts().size(), "一格一条：" + result.attempts());
        assertEquals(20, walks.started.size());
    }

    @Test
    void dimensionOnlyGoalAlreadyThereFinishesAtOnce() {
        DimensionTravelTask task = new DimensionTravelTask(new DimensionTravelTask.Journey(
                DimensionRoute.OVERWORLD, null, 128, 0, Permissions.DEFAULT), services, SameDimensionTravel.walkingOnly(services));
        TaskResult result = run(task);
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertEquals(DimensionRoute.OVERWORLD, ((DimensionTravelDetails) result.details()).arrivedDimension());
    }

    @Test
    void coordinateGoalKeepsWalkingAfterCrossing() {
        // 带坐标的目标：跨完接着走步行段，最后一段到了整趟才算到。
        world.putPortal(Blocks.NETHER_PORTAL, ENTRANCE);
        world.enqueuePortals(new PortalFinder.Round(List.of(
                new PortalFinder.Entrance(ENTRANCE, Set.of(ENTRANCE.asLong()))), true));
        crossToNetherOnThirdRead();
        TravelDestination there = TravelDestination.confirmed(
                new WorldPosition(80, 40, -20, DimensionRoute.NETHER), 2);
        DimensionTravelTask task = new DimensionTravelTask(new DimensionTravelTask.Journey(
                DimensionRoute.NETHER, there, 128, 0, Permissions.DEFAULT), services, SameDimensionTravel.walkingOnly(services));
        TaskResult result = run(task);
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary() + " / " + result.problem()
);
        assertTrue(result.summary().contains("the_nether"), "总结里先说到哪个维度：" + result.summary());
        assertEquals(3, walks.started.size(), "走近门口、离门口、最后一段步行各一次");
    }

    @Test
    void settlementCarriesScaleExpectationAndOffset() {
        world.feet = new BlockPos(808, 64, -248);
        world.putPortal(Blocks.NETHER_PORTAL, ENTRANCE);
        world.enqueuePortals(new PortalFinder.Round(List.of(
                new PortalFinder.Entrance(ENTRANCE, Set.of(ENTRANCE.asLong()))), true));
        world.touchScript.add(new AbstractMap.SimpleEntry<>(true, null));
        world.touchScript.add(new AbstractMap.SimpleEntry<>(true, null));
        world.touchScript.add(new AbstractMap.SimpleEntry<>(true, () -> {
            world.dimension = DimensionRoute.NETHER;
            world.feet = new BlockPos(101, 40, -31);
        }));
        DimensionTravelTask task = taskToNether(Permissions.DEFAULT);
        TaskResult result = run(task);
        DimensionTravelDetails details = (DimensionTravelDetails) result.details();
        // 从主世界 (808, *, -248) 过门，预期落在下界 (101, *, -31)：实测就在预期上，水平偏差 0。
        WorldPosition expected = details.expectedLanding();
        assertEquals(DimensionRoute.NETHER, expected.dimension());
        assertEquals(101, expected.x());
        assertEquals(-31, expected.z());
        assertEquals(0, details.landingOffset());
    }

    private final DimensionFakes.Throws throwing = new DimensionFakes.Throws();
    /** 行程走路那几段要去的地方：一刻就到。 */
    private final List<TravelDestination> walkedTo = new ArrayList<>();

    /** 能扔珍珠的一份现场部件：用一格方块的接口换成扔东西的替身。 */
    private DimensionTravelServices pearlServices() {
        return new DimensionTravelServices(world, () -> context, walks, new DimensionFakes.FakeObtain(),
                new DimensionFakes.FakeToMainhand(), throwing, permissions -> null, null, () -> List.of(), progress -> {}, null, null);
    }

    /**
     * 照出行能力那一份的取舍演的同维度出行：此刻在末地就是行程（只登记折跃门），别处只走路；
     * 走路的几段一刻就到，记下去哪。
     */
    private SameDimensionTravel journeysIn(DimensionTravelServices with) {
        return new SameDimensionTravel() {
            @Override public Task toward(TravelDestination destination, Permissions permissions, int maxSeconds) {
                if (!DimensionRoute.END.equals(world.dimension)) {
                    walkedTo.add(destination);
                    return new DimensionFakes.ArrivingWalk();
                }
                return journey(destination, null, permissions, with);
            }

            @Override public Optional<Task> only(TravelVia via, Permissions permissions, int maxSeconds) {
                return Optional.of(journey(null, via.name(), permissions, with));
            }
        };
    }

    private Task journey(TravelDestination destination, String via, Permissions permissions, DimensionTravelServices with) {
        return new JourneyTask(new JourneyTask.Journey(destination, via, Map.of(), permissions, 0),
                DimensionFakes.spots(world), List.of(new PearlCrossing(with)), to -> {
                    walkedTo.add(to);
                    return new DimensionFakes.ArrivingWalk();
                });
    }

    private void carryOnePearl() {
        world.stacks.add(new BackpackStack(PearlCrossingSegment.PEARL, 1, 16, false, false, true, false));
    }

    /** 扔一颗就过去：手上的珍珠没了，人落到 landing。 */
    private void throwLandsAt(BlockPos landing, Runnable alsoThen) {
        throwing.plan.add(new DimensionFakes.Throw(null, () -> {
            world.stacks.clear();
            world.feet = landing;
            if (alsoThen != null) {
                alsoThen.run();
            }
        }));
    }

    /** 主世界里摆一扇开着的末地门，走进去第三次读沾门时落在末地平台上。 */
    private void endPortalToPlatform() {
        world.putPortal(Blocks.END_PORTAL, ENTRANCE);
        world.enqueuePortals(new PortalFinder.Round(List.of(
                new PortalFinder.Entrance(ENTRANCE, Set.of(ENTRANCE.asLong()))), true));
        world.touchScript.add(touch(null));
        world.touchScript.add(touch(null));
        world.touchScript.add(touch(() -> {
            world.dimension = DimensionRoute.END;
            world.feet = PLATFORM;
        }));
    }

    private DimensionTravelTask taskToOuterIslands(Permissions permissions, DimensionTravelServices with) {
        TravelDestination there = TravelDestination.confirmed(new WorldPosition(OUTER_TARGET.getX(), OUTER_TARGET.getY(),
                OUTER_TARGET.getZ(), DimensionRoute.END), 2);
        return new DimensionTravelTask(new DimensionTravelTask.Journey(DimensionRoute.END, there, 128, 0, permissions),
                with, journeysIn(with));
    }

    @Test
    void overworldToAnOuterIslandSpotCrossesTheGatewayInOneTrip() {
        // 主世界一趟去外岛的坐标：进末地门落在平台，行程认出隔着虚空只问折跃门，扔一颗过去，落地后走完剩下的路。
        DimensionTravelServices with = pearlServices();
        endPortalToPlatform();
        DimensionFakes.gateAt(world, EAST_GATE);
        world.blocks.put(EAST_GATE.offset(3, -2, 0), Blocks.END_STONE.defaultBlockState());
        carryOnePearl();
        throwLandsAt(OUTER_FEET, null);
        TaskResult result = run(taskToOuterIslands(RARE, with));

        assertEquals(TaskResult.Status.DONE, result.status(), result.summary() + " / " + result.problem());
        assertEquals(List.of(EAST_GATE), throwing.aimedAt, "对着主岛那一圈正东那扇门扔");
        assertEquals(1, walkedTo.size(), "过门后走完剩下的路");
        assertTrue(result.summary().contains("the_end") && result.summary().contains("落在外岛"),
                "总结写到了末地、过的哪扇门、落在哪：" + result.summary());
        assertTrue(result.changes().stream().anyMatch(change -> change.kind() == Change.Kind.ITEM_CONSUMED),
                "扔掉的珍珠并进结果：" + result.changes());
        assertEquals(DimensionRoute.END, ((DimensionTravelDetails) result.details()).arrivedDimension());
    }

    @Test
    void outerIslandSpotWithoutRareItemsStillGoesInOneTrip() {
        // use_rare_items 关着也照走：珍珠是过门用的，进末地门、对着门扔一颗过去、走完剩下的路。
        DimensionTravelServices with = pearlServices();
        endPortalToPlatform();
        DimensionFakes.gateAt(world, EAST_GATE);
        world.blocks.put(EAST_GATE.offset(3, -2, 0), Blocks.END_STONE.defaultBlockState());
        carryOnePearl();
        throwLandsAt(OUTER_FEET, null);
        TaskResult result = run(taskToOuterIslands(Permissions.DEFAULT, with));

        assertEquals(TaskResult.Status.DONE, result.status(), result.summary() + " / " + result.problem());
        assertEquals(List.of(EAST_GATE), throwing.aimedAt);
    }

    @Test
    void noGatewayOnTheMainIslandEndsSayingWeAreAlreadyInTheEnd() {
        // 进了末地，主岛那一圈看得见、一扇折跃门都没有：照折跃门的原因结束，原因前面说清已经到了末地（单程）。
        endPortalToPlatform();
        for (BlockPos slot : EndIslands.ringSlots()) {
            world.blocks.put(slot, Blocks.AIR.defaultBlockState());
        }
        TaskResult result = run(taskToOuterIslands(RARE, pearlServices()));

        assertEquals(TaskResult.Status.FAILED, result.status());
        assertEquals(Problem.Kind.NOT_FOUND, result.problem().kind());
        String message = result.problem().message();
        assertTrue(message.startsWith("已经到了 the_end（末地门是单程），剩下那段没走成："), message);
        assertTrue(message.contains("一扇折跃门都没有"), message);
        assertTrue(throwing.aimedAt.isEmpty());
        DimensionTravelDetails details = (DimensionTravelDetails) result.details();
        assertEquals(DimensionRoute.END, details.arrivedDimension());
        assertTrue(details.oneWay(), "结果写明末地门是单程");
    }

    /** 站在外岛、头顶有一扇折跃门、主岛中心那一片没加载：要回主世界。 */
    private DimensionTravelTask taskHomeFromTheOuterIslands(Permissions permissions) {
        world.dimension = DimensionRoute.END;
        world.feet = OUTER_FEET;
        world.exitLoaded = false;
        DimensionFakes.gateAt(world, OUTER_GATE);
        world.enqueueScan(new DimensionWorldView.Scan(List.of(OUTER_GATE), true));
        carryOnePearl();
        DimensionTravelServices with = pearlServices();
        return new DimensionTravelTask(new DimensionTravelTask.Journey(DimensionRoute.OVERWORLD, null, 128, 0,
                permissions), with, journeysIn(with));
    }

    @Test
    void outerIslandsHomeCrossesBackToTheMainIslandThenTakesTheExitPortal() {
        // 外岛一趟回主世界：先对着头顶那扇门扔珍珠回主岛，那一片加载出来看到出口门亮着，走过去跳进去落在重生点。
        DimensionTravelTask task = taskHomeFromTheOuterIslands(RARE);
        throwLandsAt(MAIN_LANDING, () -> {
            world.exitLoaded = true;
            world.lightExitPortal();
        });
        world.touchScript.add(touch(null));
        world.touchScript.add(touch(() -> {
            world.dimension = DimensionRoute.OVERWORLD;
            world.feet = new BlockPos(120, 70, -35);
        }));
        TaskResult result = run(task);

        assertEquals(TaskResult.Status.DONE, result.status(), result.summary() + " / " + result.problem());
        assertEquals(List.of(OUTER_GATE), throwing.aimedAt, "只过一次门");
        assertTrue(result.summary().contains("人在外岛，先回主岛") && result.summary().contains("落在主岛"),
                result.summary());
        assertTrue(result.summary().contains("重生点"), result.summary());
        DimensionTravelDetails details = (DimensionTravelDetails) result.details();
        assertEquals(DimensionRoute.OVERWORLD, details.arrivedDimension());
        assertEquals(DimensionRoute.END, details.portalAt().dimension(), "用的门是出口门，按末地坐标写");
        assertTrue(result.changes().stream().anyMatch(change -> change.kind() == Change.Kind.ITEM_CONSUMED));
    }

    @Test
    void outerIslandsGatewayMissingEndsSayingStillOnTheOuterIslands() {
        // 外岛附近一扇折跃门都没有：回主岛的那一段过不了，照它的原因结束，说清人还在外岛，一步不往别处走。
        world.dimension = DimensionRoute.END;
        world.feet = OUTER_FEET;
        world.exitLoaded = false;
        world.enqueueScan(new DimensionWorldView.Scan(List.of(), true));
        carryOnePearl();
        DimensionTravelServices with = pearlServices();
        TaskResult result = run(new DimensionTravelTask(new DimensionTravelTask.Journey(DimensionRoute.OVERWORLD, null,
                128, 0, Permissions.DEFAULT), with, journeysIn(with)));

        assertEquals(TaskResult.Status.FAILED, result.status());
        assertEquals(Problem.Kind.NOT_FOUND, result.problem().kind());
        assertTrue(result.problem().message().startsWith("人在外岛，回主岛的折跃门没过成："), result.problem().message());
        assertTrue(walks.started.isEmpty());
        assertTrue(throwing.aimedAt.isEmpty());
    }

    @Test
    void backOnTheMainIslandWithTheCenterStillUnloadedSaysSoAfterWaiting() {
        // 回到主岛后主岛中心一直没加载（视距太小）：等满 10 秒如实说看不见，写明已经在主岛，不再过门。
        DimensionTravelTask task = taskHomeFromTheOuterIslands(RARE);
        throwLandsAt(MAIN_LANDING, null);
        TaskResult result = run(task);

        assertEquals(TaskResult.Status.FAILED, result.status());
        assertEquals(Problem.Kind.NOT_FOUND, result.problem().kind());
        assertTrue(result.problem().message().startsWith("已经过折跃门回到主岛 (95, 1)"), result.problem().message());
        assertTrue(result.problem().suggestion().contains("0, 0"), result.problem().suggestion());
        assertEquals(1, throwing.aimedAt.size(), "只过一次门");
    }

    @Test
    void backOnTheMainIslandWithAnUnlitExitSaysBeatTheDragon() {
        // 回到主岛看见出口门没亮（龙又被复活了）：说要先打败末影龙，交代已经回到主岛。
        DimensionTravelTask task = taskHomeFromTheOuterIslands(RARE);
        throwLandsAt(MAIN_LANDING, () -> world.exitLoaded = true);
        TaskResult result = run(task);

        assertEquals(TaskResult.Status.FAILED, result.status());
        assertEquals(Problem.Kind.NOT_POSSIBLE_HERE, result.problem().kind());
        assertTrue(result.problem().message().startsWith("已经过折跃门回到主岛"), result.problem().message());
        assertTrue(result.problem().suggestion().contains("fight"), result.problem().suggestion());
    }

    @Test
    void theOnwardSegmentIsPausedStoppedAndClosedWithTheTrip() {
        // 接着去坐标的那段按动作推进：整趟暂停、能不能停、收尾都转给它。
        world.dimension = DimensionRoute.NETHER;
        HeldSegment held = new HeldSegment();
        SameDimensionTravel holding = new SameDimensionTravel() {
            @Override public Task toward(TravelDestination destination, Permissions permissions, int maxSeconds) {
                return held;
            }

            @Override public Optional<Task> only(TravelVia via, Permissions permissions, int maxSeconds) {
                return Optional.empty();
            }
        };
        TravelDestination there = TravelDestination.confirmed(new WorldPosition(80, 40, -20, DimensionRoute.NETHER), 2);
        DimensionTravelTask task = new DimensionTravelTask(new DimensionTravelTask.Journey(DimensionRoute.NETHER, there,
                128, 0, Permissions.DEFAULT), services, holding);
        task.start(tick());
        for (int i = 0; i < 5; i++) {
            task.tick(tick());
        }
        assertTrue(held.ticks > 0, "那段在走");
        assertEquals(Interruptibility.UNSAFE_TO_STOP, task.interruptibility(tick()), "那段说停不得，整趟就停不得");
        task.pause();
        assertEquals(1, held.pauses, "整趟暂停，那段跟着暂停");
        TaskResult closed = task.close(CloseReason.CANCELLED);
        assertEquals(1, held.closes, "整趟收尾，那段按取消收尾");
        assertTrue(closed.attempts().stream().anyMatch(attempt -> attempt.tried().equals("悬空搭桥")),
                "那段收尾交代的事实并进整趟：" + closed.attempts());
    }

    @Test
    void crossingDuringConstructionStopsWork() {
        checkCrossingWhileBuilding(DimensionRoute.NETHER, TaskResult.Status.DONE);
    }

    @Test
    void wrongDimensionAlsoStopsWork() {
        checkCrossingWhileBuilding(DimensionRoute.END, TaskResult.Status.FAILED);
    }

    @Test
    void crossingBeforeTheFinalScanSkipsConstructionAndWalksOn() {
        // 还没扫完就穿过门面，另一侧即使一扇门也没有，也只能离门后继续去原定坐标。
        world.enqueuePortals(new PortalFinder.Round(List.of(), false));
        TravelDestination destination = TravelDestination.confirmed(new WorldPosition(8, 64, 8, DimensionRoute.NETHER), 2);
        var journey = new DimensionTravelTask.Journey(DimensionRoute.NETHER, destination, 128, 0, Permissions.DEFAULT);
        var task = new DimensionTravelTask(journey, services, SameDimensionTravel.walkingOnly(services),
                () -> { throw new AssertionError("已过门，不能在落点建门"); },
                () -> { throw new AssertionError("去下界不找末地门房间"); });
        task.start(tick());
        task.tick(tick());
        task.tick(tick());
        world.dimension = DimensionRoute.NETHER;
        world.landingDelay = 3;
        for (int i = 0; i < 20; i++) {
            if (task.tick(tick()) instanceof TickResult.Finished done) {
                assertEquals(TaskResult.Status.DONE, done.result().status(), done.result().summary());
                assertEquals(2, walks.started.size(), "离门和继续去坐标各走一段");
                return;
            }
        }
        throw new AssertionError("过门后没有继续走完行程");
    }

    private void checkCrossingWhileBuilding(String arrival, TaskResult.Status expected) {
        // 清障时被送走，交接空档和新世界都不能再施工。
        world.enqueuePortals(new PortalFinder.Round(List.of(), true));
        HeldSegment building = new HeldSegment();
        DimensionTravelTask task = new DimensionTravelTask(new DimensionTravelTask.Journey(DimensionRoute.NETHER, null,
                128, 0, Permissions.DEFAULT), services, SameDimensionTravel.walkingOnly(services),
                () -> building, () -> { throw new AssertionError("去下界不找末地门房间"); });
        task.start(tick());
        for (int i = 0; i < 5; i++) task.tick(tick());
        int ticks = building.ticks;
        assertTrue(ticks > 0);
        world.dimension = null;
        task.tick(tick());
        assertEquals(ticks, building.ticks);
        world.dimension = arrival;
        for (int i = 0; i < 20; i++) {
            if (task.tick(tick()) instanceof TickResult.Finished done) {
                assertEquals(expected, done.result().status(), done.result().summary());
                assertEquals(1, building.closes);
                assertEquals(ticks, building.ticks);
                assertTrue(done.result().attempts().stream().anyMatch(a -> a.tried().equals("悬空搭桥")));
                return;
            }
        }
        throw new AssertionError("人已经换维，仍未离开施工阶段");
    }

    @Test
    void buildingThePortalIsPausedStoppedAndClosedWithTheTrip() {
        // 附近没下界门：建门按动作推进，整趟暂停、先到安全处再停、能不能停、收尾都转给它。
        world.enqueuePortals(new PortalFinder.Round(List.of(), true));
        HeldSegment building = new HeldSegment();
        DimensionTravelTask task = new DimensionTravelTask(new DimensionTravelTask.Journey(DimensionRoute.NETHER, null,
                128, 0, Permissions.DEFAULT), services, SameDimensionTravel.walkingOnly(services),
                () -> building, () -> {
                    throw new AssertionError("去下界不找末地门房间");
                });
        followsTheTrip(task, building);
    }

    @Test
    void activatingTheEndPortalIsPausedStoppedAndClosedWithTheTrip() {
        // 附近没开着的末地门：去要塞激活按动作推进，同样跟着整趟暂停、停稳、收尾。
        world.enqueuePortals(new PortalFinder.Round(List.of(), true));
        HeldSegment activating = new HeldSegment();
        DimensionTravelTask task = new DimensionTravelTask(new DimensionTravelTask.Journey(DimensionRoute.END, null,
                128, 0, Permissions.DEFAULT), services, SameDimensionTravel.walkingOnly(services),
                () -> {
                    throw new AssertionError("去末地不建下界门");
                }, () -> activating);
        followsTheTrip(task, activating);
    }

}
