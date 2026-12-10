// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.machine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import net.minecraft.SharedConstants;
import java.util.EnumSet;
import java.util.Set;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.ability.machine.spi.ExchangePoint;
import org.maiwithu.maicraft.ability.machine.spi.LineMaterials;
import org.maiwithu.maicraft.ability.machine.spi.MachineRole;
import org.maiwithu.maicraft.ability.machine.spi.MachineState;
import org.maiwithu.maicraft.ability.machine.spi.MountedPart;
import org.maiwithu.maicraft.ability.machine.spi.NetworkKind;
import org.maiwithu.maicraft.ability.machine.spi.NetworkSummary;
import org.maiwithu.maicraft.behavior.recipe.GameRecipeTable;
import org.maiwithu.maicraft.behavior.recipe.RecipeLookup;
import org.maiwithu.maicraft.behavior.worldmemory.WorldMemory;
import org.maiwithu.maicraft.game.player.PlayerContext;
import com.google.gson.JsonParser;
import org.maiwithu.maicraft.kernel.goal.Goal;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.goal.StepContext;
import org.maiwithu.maicraft.kernel.goal.StepDecision;
import org.maiwithu.maicraft.kernel.goal.Target;
import org.maiwithu.maicraft.kernel.param.ParamValues;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.Attempt;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.CloseReason;
import org.maiwithu.maicraft.kernel.task.Interruptibility;
import org.maiwithu.maicraft.kernel.task.Task;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.kernel.task.TickResult;
import java.nio.file.Path;
import org.junit.jupiter.api.io.TempDir;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.storage.DocumentStore;

/**
 * 接网络的任务与核对判断：已接着不再动、转速为零照实说、不同网如实说差一段、没给来源扫一片找；
 * 铺线路那一段跟着接网络暂停、先到安全处再停、收尾；接上后整网读数在路上时等一会儿再交。
 */
class MachineConnectTaskTest {

    private static final BlockPos TARGET = new BlockPos(6, 64, 6);
    private static final BlockPos SOURCE = new BlockPos(2, 64, 2);

    @TempDir
    Path tempDir;

    @BeforeAll
    static void bootMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static MachineConnectInput input(String kind, Target target, Target source) {
        return new MachineConnectInput(kind, target,
                source == null ? Optional.empty() : Optional.of(source), 16, null, Permissions.DEFAULT);
    }

    @Test
    void 两端同一张网且机器在转_完成不再动() {
        Rig rig = new Rig(tempDir);
        rig.reader.put(TARGET, "net1");
        rig.reader.put(SOURCE, "net1");
        rig.machineRuns();
        TaskResult result = rig.run(input("kinetic", positionOf(TARGET), positionOf(SOURCE)));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        MachineConnectDetails details = (MachineConnectDetails) result.details();
        assertTrue(details.joined());
        assertTrue(details.running());
        assertTrue(result.summary().contains("已经接着"), result.summary());
    }

    @Test
    void 同一张网但转速为零_照实说接上了没在转() {
        Rig rig = new Rig(tempDir);
        rig.reader.put(TARGET, "net1");
        rig.reader.put(SOURCE, "net1");
        rig.type.state = () -> new MachineState(MachineState.Activity.IDLE, 0.0, null, List.of(), Map.of(), "");
        TaskResult result = rig.run(input("kinetic", positionOf(TARGET), positionOf(SOURCE)));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        MachineConnectDetails details = (MachineConnectDetails) result.details();
        assertTrue(details.joined());
        assertFalse(details.running(), result.summary());
        assertTrue(result.summary().contains("转速为 0"), result.summary());
    }

    @Test
    void 两端不同网_如实说铺不了线路() {
        Rig rig = new Rig(tempDir);
        rig.reader.put(TARGET, "net2");
        rig.reader.put(SOURCE, "net1");
        rig.machineRuns();
        TaskResult result = rig.run(input("kinetic", positionOf(TARGET), positionOf(SOURCE)));
        assertEquals(TaskResult.Status.FAILED, result.status());
        assertEquals(Problem.Kind.UNSUPPORTED, result.problem().kind());
        assertTrue(result.problem().message().contains("还不是同一张"), result.problem().message());
        MachineConnectDetails details = (MachineConnectDetails) result.details();
        assertFalse(details.joined());
    }

    @Test
    void 网络型线缆指到非网机器且旁有唯一贴面部件格_自动改接部件格并铺线完成() {
        Rig rig = new Rig(tempDir);
        BlockPos busCell = TARGET.east();
        BlockPos meSource = new BlockPos(10, 64, 6);
        NetworkKind meKind = new NetworkKind("me", "ME 网络");
        MachineTestDoubles.FakeMachineType cableBusType = new MachineTestDoubles.FakeMachineType(
                "ae2:cable_bus", "ME 线缆", MachineRole.CABLE, state -> state.is(Blocks.GLASS));
        // 线缆格西面（朝向 TARGET）装着输入总线，北面空着可以接 ME 线缆。
        cableBusType.parts = pos -> pos.equals(busCell)
                ? List.of(new MountedPart(Direction.WEST, "ae2:import_bus",
                        MachineState.unknown("未接网")))
                : List.of();
        cableBusType.portsAt = pos -> List.of(
                new ExchangePoint(pos, Direction.NORTH, null, meKind, ExchangePoint.Flow.BOTH, "空着"));
        rig.type.portsAt = pos -> List.of();

        MachineTestDoubles.FakeNetworkReader meReader = new MachineTestDoubles.FakeNetworkReader("me", "ME 网络");
        meReader.lines = new MeCableLines(meKind);
        meReader.put(meSource, "me1");
        MachineTestDoubles.FakeMachineType controllerType = new MachineTestDoubles.FakeMachineType(
                "ae2:controller", "ME 控制器", MachineRole.POWER_SOURCE, state -> state.is(Blocks.OBSIDIAN));
        controllerType.portsAt = pos -> List.of(
                new ExchangePoint(pos, Direction.NORTH, null, meKind, ExchangePoint.Flow.BOTH, "控制器"));

        rig.world.blocks.put(busCell, Blocks.GLASS.defaultBlockState());
        rig.world.blocks.put(meSource, Blocks.OBSIDIAN.defaultBlockState());
        for (int x = 6; x <= 11; x++) {
            rig.world.blocks.put(new BlockPos(x, 64, 5), Blocks.AIR.defaultBlockState());
            rig.world.blocks.put(new BlockPos(x, 63, 5), Blocks.STONE.defaultBlockState());
        }
        MachineServices meServices = new MachineServices(() -> null, rig.world,
                List.of(rig.type, cableBusType, controllerType), List.of(meReader),
                rig.area, new RecipeLookup(List.of(), new GameRecipeTable(Optional::empty)),
                new MachineTestDoubles.FakeNeeds(), new MachineTestDoubles.FakeClose(),
                new MachineTestDoubles.FakeClicks(), new MachineTestDoubles.FakeSeen(),
                new MachineTestDoubles.FakePlaces());
        DocumentStore docs = new DocumentStore(tempDir.resolve("me-redirect.sqlite"));
        MachineConnectTask task = new MachineConnectTask(
                input("me", positionOf(TARGET), positionOf(meSource)),
                meServices, new MachineArchives(docs, "world1"), new WorldMemory(docs, "world1"),
                line -> new LaidAtOnce(() -> meReader.put(busCell, "me1")));
        task.start(rig.tick());
        TaskResult result = null;
        for (long i = 0; i < 2000; i++) {
            if (task.tick(rig.tick()) instanceof TickResult.Finished finished) {
                result = finished.result();
                break;
            }
        }
        assertNotNull(result);
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertTrue(result.summary().contains(busCell.toShortString()),
                "摘要应写明已自动改接相邻贴面部件格坐标：" + result.summary());
        assertTrue(result.summary().contains("ae2:import_bus"), result.summary());
    }

    @Test
    void 网络型线缆指到非网机器且旁有多个贴面部件格_报错列出全部候选() {
        Rig rig = new Rig(tempDir);
        NetworkKind meKind = new NetworkKind("me", "ME 网络");
        BlockPos eastBus = TARGET.east();
        BlockPos westBus = TARGET.west();
        MachineTestDoubles.FakeMachineType cableBusType = new MachineTestDoubles.FakeMachineType(
                "ae2:cable_bus", "ME 线缆", MachineRole.CABLE, state -> state.is(Blocks.GLASS));
        cableBusType.parts = pos -> {
            if (pos.equals(eastBus)) return List.of(new MountedPart(Direction.WEST, "ae2:import_bus", MachineState.unknown("")));
            if (pos.equals(westBus)) return List.of(new MountedPart(Direction.EAST, "ae2:export_bus", MachineState.unknown("")));
            return List.of();
        };
        cableBusType.portsAt = pos -> List.of(
                new ExchangePoint(pos, Direction.UP, null, meKind, ExchangePoint.Flow.BOTH, "空着"));
        rig.type.portsAt = pos -> List.of();
        MachineTestDoubles.FakeNetworkReader meReader = new MachineTestDoubles.FakeNetworkReader("me", "ME 网络");
        meReader.lines = new MeCableLines(meKind);
        meReader.put(new BlockPos(10, 64, 6), "me1");
        rig.world.blocks.put(eastBus, Blocks.GLASS.defaultBlockState());
        rig.world.blocks.put(westBus, Blocks.GLASS.defaultBlockState());
        rig.world.blocks.put(new BlockPos(10, 64, 6), Blocks.GLASS.defaultBlockState());

        MachineServices meServices = new MachineServices(() -> null, rig.world,
                List.of(rig.type, cableBusType), List.of(meReader),
                rig.area, new RecipeLookup(List.of(), new GameRecipeTable(Optional::empty)),
                new MachineTestDoubles.FakeNeeds(), new MachineTestDoubles.FakeClose(),
                new MachineTestDoubles.FakeClicks(), new MachineTestDoubles.FakeSeen(),
                new MachineTestDoubles.FakePlaces());
        DocumentStore docs = new DocumentStore(tempDir.resolve("me-multi.sqlite"));
        MachineConnectTask task = new MachineConnectTask(
                input("me", positionOf(TARGET), positionOf(new BlockPos(10, 64, 6))),
                meServices, new MachineArchives(docs, "world1"), new WorldMemory(docs, "world1"),
                line -> { throw new AssertionError("多个候选时不该进入施工"); });
        task.start(rig.tick());
        TaskResult result = null;
        for (long i = 0; i < 200; i++) {
            if (task.tick(rig.tick()) instanceof TickResult.Finished finished) {
                result = finished.result();
                break;
            }
        }
        assertNotNull(result);
        assertEquals(TaskResult.Status.FAILED, result.status());
        assertEquals(Problem.Kind.INVALID_PARAMETER, result.problem().kind());
        assertTrue(result.problem().message().contains(eastBus.toShortString())
                && result.problem().message().contains(westBus.toShortString()), result.problem().message());
    }

    @Test
    void 网络型线缆指到非网机器且旁无贴面部件格_明确提示先装总线或接口() {
        Rig rig = new Rig(tempDir);
        NetworkKind meKind = new NetworkKind("me", "ME 网络");
        rig.type.portsAt = pos -> List.of();
        MachineTestDoubles.FakeNetworkReader meReader = new MachineTestDoubles.FakeNetworkReader("me", "ME 网络");
        meReader.lines = new MeCableLines(meKind);
        BlockPos meSource = new BlockPos(10, 64, 6);
        meReader.put(meSource, "me1");
        MachineTestDoubles.FakeMachineType controllerType = new MachineTestDoubles.FakeMachineType(
                "ae2:controller", "ME 控制器", MachineRole.POWER_SOURCE, state -> state.is(Blocks.OBSIDIAN));
        controllerType.portsAt = pos -> List.of(
                new ExchangePoint(pos, Direction.NORTH, null, meKind, ExchangePoint.Flow.BOTH, "控制器"));
        rig.world.blocks.put(meSource, Blocks.OBSIDIAN.defaultBlockState());

        MachineServices meServices = new MachineServices(() -> null, rig.world,
                List.of(rig.type, controllerType), List.of(meReader),
                rig.area, new RecipeLookup(List.of(), new GameRecipeTable(Optional::empty)),
                new MachineTestDoubles.FakeNeeds(), new MachineTestDoubles.FakeClose(),
                new MachineTestDoubles.FakeClicks(), new MachineTestDoubles.FakeSeen(),
                new MachineTestDoubles.FakePlaces());
        DocumentStore docs = new DocumentStore(tempDir.resolve("me-nobus.sqlite"));
        MachineConnectTask task = new MachineConnectTask(
                input("me", positionOf(TARGET), positionOf(meSource)),
                meServices, new MachineArchives(docs, "world1"), new WorldMemory(docs, "world1"),
                line -> { throw new AssertionError("无接入面时不该进入施工"); });
        task.start(rig.tick());
        TaskResult result = null;
        for (long i = 0; i < 200; i++) {
            if (task.tick(rig.tick()) instanceof TickResult.Finished finished) {
                result = finished.result();
                break;
            }
        }
        assertNotNull(result);
        assertEquals(TaskResult.Status.FAILED, result.status());
        assertEquals(Problem.Kind.NOT_POSSIBLE_HERE, result.problem().kind());
        assertTrue(result.problem().message().contains("总线或接口"), result.problem().message());
    }

    @Test
    void 没给来源_扫一片挑挂着这种网的格子() {
        Rig rig = new Rig(tempDir);
        rig.reader.put(TARGET, "net2");
        rig.reader.put(SOURCE, "net1");
        rig.machineRuns();
        rig.area.offer(new ReadsMachineArea.Round(
                List.of(new ReadsMachineArea.Cell(SOURCE, Blocks.FURNACE.defaultBlockState(), false)), 0, true, false));
        TaskResult result = rig.run(input("kinetic", positionOf(TARGET), null));
        assertEquals(TaskResult.Status.FAILED, result.status());
        MachineConnectDetails details = (MachineConnectDetails) result.details();
        assertNotNull(details.sourceCell(), "来源扫到了并写进细节");
        assertEquals(new WorldPosition(SOURCE.getX(), SOURCE.getY(),
                SOURCE.getZ(), "minecraft:overworld"), details.sourceCell());
    }

    @Test
    void 这个种类没有读取器_按参数不对说() {
        Rig rig = new Rig(tempDir);
        rig.machineRuns();
        TaskResult result = rig.run(input("fluid", positionOf(TARGET), null));
        assertEquals(TaskResult.Status.FAILED, result.status());
        assertEquals(Problem.Kind.INVALID_PARAMETER, result.problem().kind());
    }

    @Test
    void 铺线路跟着接网络暂停_先停稳与收尾() {
        // 两台机器在一条线上、中间空着：规划出直线后铺线路按动作推进，接网络的暂停、先停稳、收尾都转到那段施工上。
        Rig rig = new Rig(tempDir);
        BlockPos source = new BlockPos(2, 64, 6);
        rig.world.blocks.put(source, Blocks.FURNACE.defaultBlockState());
        for (int x = 0; x <= 8; x++) {
            BlockPos cell = new BlockPos(x, 64, 6);
            if (!cell.equals(source) && !cell.equals(TARGET)) rig.world.blocks.put(cell, Blocks.AIR.defaultBlockState());
        }
        rig.reader.put(TARGET, "net2");
        rig.reader.put(source, "net1");
        rig.reader.lines = new ShaftLines();
        rig.type.ports = List.of(
                new ExchangePoint(BlockPos.ZERO, Direction.EAST, ExchangePoint.Medium.ROTATION, ExchangePoint.Flow.BOTH, ""),
                new ExchangePoint(BlockPos.ZERO, Direction.WEST, ExchangePoint.Medium.ROTATION, ExchangePoint.Flow.BOTH, ""));
        HeldBuild laying = new HeldBuild();
        rig.lineBuilding = line -> laying;
        MachineConnectTask task = rig.task(input("kinetic", positionOf(TARGET), positionOf(source)));
        task.start(rig.tick());
        for (int i = 0; i < 50 && laying.ticks == 0; i++) {
            assertFalse(task.tick(rig.tick()) instanceof TickResult.Finished, "接网络没走到铺线路就收场了");
        }
        assertTrue(laying.ticks > 0, "铺线路那段在做");

        assertEquals(Interruptibility.UNSAFE_TO_STOP, task.interruptibility(rig.tick()),
                "铺线路手上那一下停不得，接网络就停不得");
        assertTrue(task.stopSafely(), "叫接网络先到安全处再停，转给铺线路去收尾");
        assertEquals(1, laying.stops, "铺线路收到先停稳");
        assertFalse(task.stoppedSafely(), "那段还没停稳，接网络也没停稳");
        task.pause();
        assertEquals(1, laying.pauses, "接网络暂停，铺线路跟着暂停");
        TaskResult closed = task.close(CloseReason.CANCELLED);
        assertEquals(1, laying.closes, "接网络收尾，铺线路按取消收尾");
        assertTrue(closed.attempts().stream().anyMatch(attempt -> attempt.tried().equals("铺线路")),
                "铺线路收尾交代的事实并进接网络的结果：" + closed.attempts());
    }

    /** 一面能量进出口：替身机器的面都写在 BlockPos.ZERO，接线面按认领它的那一格算。 */
    private static ExchangePoint energy(Direction side, ExchangePoint.Flow flow) {
        return new ExchangePoint(BlockPos.ZERO, side, ExchangePoint.Medium.ENERGY, flow, "");
    }

    /** 两台机器摆在 z=6 一行、四周一圈空气：线路只能铺在这一片里。 */
    private static void openGround(Rig rig, BlockPos source) {
        rig.world.blocks.put(source, Blocks.FURNACE.defaultBlockState());
        for (int x = 0; x <= 8; x++) {
            for (int z = 3; z <= 9; z++) {
                BlockPos cell = new BlockPos(x, 64, z);
                if (!cell.equals(source) && !cell.equals(TARGET)) rig.world.blocks.put(cell, Blocks.AIR.defaultBlockState());
            }
        }
    }

    @Test
    void 来源挑往外送的面_目标挑往里收的面() {
        Rig rig = new Rig(tempDir);
        BlockPos source = new BlockPos(2, 64, 6);
        openGround(rig, source);
        rig.reader.put(TARGET, "net2");
        rig.reader.put(source, "net1");
        rig.reader.lines = new CableLines();
        // 来源东面往外送、西面往里收；目标西面往外送、北面往里收：线从来源东面出来，接到目标北面，不走最近的目标西面。
        rig.type.portsAt = at -> at.equals(source)
                ? List.of(energy(Direction.EAST, ExchangePoint.Flow.OUTPUT), energy(Direction.WEST, ExchangePoint.Flow.INPUT))
                : List.of(energy(Direction.WEST, ExchangePoint.Flow.OUTPUT), energy(Direction.NORTH, ExchangePoint.Flow.INPUT));
        List<MachineBuildInput> laid = new ArrayList<>();
        rig.lineBuilding = line -> {
            laid.add(line);
            return new LaidAtOnce(() -> rig.reader.put(TARGET, "net1"));
        };
        TaskResult result = rig.run(input("kinetic", positionOf(TARGET), positionOf(source)));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertNull(laid.getFirst().name(), "目标无档案时只铺线不自动建匿名坐标档案");
        List<BlockPos> cells = laid.getFirst().blueprint().cells().stream().map(cell -> cell.pos()).toList();
        assertEquals(new BlockPos(0, 0, -1), cells.getLast(), "最后一格接在目标北面（往里收的面）：" + cells);
        assertEquals(new BlockPos(-3, 0, 0), cells.getFirst(), "从来源东面（往外送的面）那一格起：" + cells);
    }

    @Test
    void 挑不到对得上流向的面_退回介质对得上的全部面() {
        BlockPos cell = new BlockPos(1, 2, 3);
        List<LineRoutes.Face> onlyOut = List.of(new LineRoutes.Face(cell, Direction.EAST, ExchangePoint.Flow.OUTPUT));
        assertEquals(onlyOut, LineRoutes.facing(onlyOut, ExchangePoint.Flow.INPUT), "目标只有往外送的面：照样接它");
        List<LineRoutes.Face> mixed = List.of(new LineRoutes.Face(cell, Direction.EAST, ExchangePoint.Flow.OUTPUT),
                new LineRoutes.Face(cell, Direction.UP, ExchangePoint.Flow.BOTH),
                new LineRoutes.Face(cell, Direction.WEST, ExchangePoint.Flow.INPUT));
        assertEquals(List.of(mixed.get(1), mixed.get(2)), LineRoutes.facing(mixed, ExchangePoint.Flow.INPUT));
        assertEquals(List.of(mixed.get(0), mixed.get(1)), LineRoutes.facing(mixed, ExchangePoint.Flow.OUTPUT));
    }

    @Test
    void 铺完连接晚几刻才同步过来_等到了算接上() {
        Rig rig = new Rig(tempDir);
        BlockPos source = new BlockPos(2, 64, 6);
        openGround(rig, source);
        rig.reader.put(TARGET, "net2");
        rig.reader.put(source, "net1");
        rig.reader.lines = new CableLines();
        rig.type.ports = List.of(energy(Direction.EAST, ExchangePoint.Flow.BOTH), energy(Direction.WEST, ExchangePoint.Flow.BOTH));
        boolean[] laidDone = {false};
        rig.lineBuilding = line -> new LaidAtOnce(() -> laidDone[0] = true);
        MachineConnectTask task = rig.task(input("kinetic", positionOf(TARGET), positionOf(source)));
        task.start(rig.tick());
        TaskResult result = null;
        int afterLaid = 0;
        for (int i = 0; i < 2000 && result == null; i++) {
            // 线铺好后过 20 刻服务器才把连接同步过来：核对要等得到，不能铺完一看没连上就收场。
            if (laidDone[0] && ++afterLaid == 20) rig.reader.put(TARGET, "net1");
            if (task.tick(rig.tick()) instanceof TickResult.Finished finished) result = finished.result();
        }
        assertNotNull(result);
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertTrue(((MachineConnectDetails) result.details()).joined());
    }

    @Test
    void 接上后整网读数还在路上_等到回答再交结果() {
        Rig rig = new Rig(tempDir);
        rig.reader.put(TARGET, "net1");
        rig.reader.put(SOURCE, "net1");
        rig.machineRuns();
        rig.reader.unreadable("正在向服务端要这张网的读数，稍后再看");
        rig.reader.holdAnswer();
        MachineConnectTask task = rig.task(input("kinetic", positionOf(TARGET), positionOf(SOURCE)));
        task.start(rig.tick());
        TaskResult result = null;
        for (int i = 0; i < 200 && result == null; i++) {
            // 服务端过 10 刻才答：这之前接网络不该自己交结果，答了就带着这份读数收场。
            if (i == 10) {
                assertTrue(rig.reader.asked > 0, "接上后要先问一遍整网读数");
                rig.reader.answer(new NetworkSummary("net1", true, Map.of("energy_stored", 6400L), ""));
            }
            if (task.tick(rig.tick()) instanceof TickResult.Finished finished) {
                assertTrue(i >= 10, "回答到之前就交了结果");
                result = finished.result();
            }
        }
        assertNotNull(result);
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertTrue(result.summary().contains("energy_stored=6400"), result.summary());
        assertTrue(((MachineConnectDetails) result.details()).joined());
    }

    @Test
    void 整网读数一直不来_等满六十刻照实交正在要() {
        Rig rig = new Rig(tempDir);
        rig.reader.put(TARGET, "net1");
        rig.reader.put(SOURCE, "net1");
        rig.machineRuns();
        rig.reader.unreadable("正在向服务端要这张网的读数，稍后再看");
        rig.reader.holdAnswer();
        MachineConnectTask task = rig.task(input("kinetic", positionOf(TARGET), positionOf(SOURCE)));
        task.start(rig.tick());
        TaskResult result = null;
        int ticks = 0;
        while (result == null && ticks < 200) {
            ticks++;
            if (task.tick(rig.tick()) instanceof TickResult.Finished finished) result = finished.result();
        }
        assertNotNull(result);
        // 等够 60 刻就收场：接线的结论照交，读数写明还在要，不拖成卡住。
        assertTrue(ticks > MachineConnectTask.SUMMARY_WAIT_TICKS && ticks < MachineConnectTask.SUMMARY_WAIT_TICKS + 5,
                "等了 " + ticks + " 刻");
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertTrue(result.summary().contains("正在向服务端要"), result.summary());
    }

    @Test
    void 来源直接传动力网编号_识别并挑该网里最近的可接线构件铺通_找不到时说清原因() {
        Rig rig = new Rig(tempDir);
        DocumentStore documents = new DocumentStore(tempDir.resolve("module-state.sqlite"));
        MachineConnectModule module = new MachineConnectModule(rig.services,
                new MachineArchives(documents, "world1"), new WorldMemory(documents, "world1"),
                permissions -> null);

        // 模块解析：kinetic:-96207267254206 直接认成网络编号，不再误当地标报"没记住"。
        ParamValues validParams = module.spec().paramSpecs().parse(JsonParser.parseString(
                "{\"network\":\"kinetic\",\"source\":\"kinetic:-96207267254206\",\"radius\":16}").getAsJsonObject()).params();
        Goal validGoal = Goal.of("maicraft:machine_connect", positionOf(TARGET), validParams);
        StepDecision decision = module.decide(stepOf(validGoal, rig.tick()));
        assertTrue(decision instanceof StepDecision.Run);
        MachineConnectInput parsed = (MachineConnectInput) ((StepDecision.Run) decision).input();
        assertEquals(Optional.of("kinetic:-96207267254206"), parsed.sourceNetworkId());
        assertTrue(parsed.source().isEmpty());

        // 缺了冒号后标识的写法当场按参数错误拒绝。
        ParamValues incompleteParams = module.spec().paramSpecs().parse(JsonParser.parseString(
                "{\"network\":\"kinetic\",\"source\":\"kinetic:\"}").getAsJsonObject()).params();
        StepDecision incomplete = module.decide(stepOf(Goal.of("maicraft:machine_connect", positionOf(TARGET),
                incompleteParams), rig.tick()));
        assertTrue(incomplete instanceof StepDecision.Finish);
        assertEquals(Problem.Kind.INVALID_PARAMETER, ((StepDecision.Finish) incomplete).result().problem().kind());

        // 现场有另一张网的更近构件 (5,64,6)、目标网里无外露轴面的更近构件 (4,64,6)，以及目标网里有轴面的可接线构件 (2,64,6)：
        // 只选 kinetic:-96207267254206 这张网，并挑出有可接线端口的 (2,64,6) 铺线。
        BlockPos otherNetNear = new BlockPos(5, 64, 6);
        BlockPos sealedMember = new BlockPos(4, 64, 6);
        BlockPos attachableMember = new BlockPos(2, 64, 6);
        rig.world.blocks.put(otherNetNear, Blocks.FURNACE.defaultBlockState());
        rig.world.blocks.put(sealedMember, Blocks.FURNACE.defaultBlockState());
        rig.world.blocks.put(attachableMember, Blocks.FURNACE.defaultBlockState());
        for (int x = 2; x <= 6; x++) {
            BlockPos along = new BlockPos(x, 64, 6);
            if (!along.equals(attachableMember) && !along.equals(TARGET)
                    && !along.equals(otherNetNear) && !along.equals(sealedMember)) {
                rig.world.blocks.put(along, Blocks.AIR.defaultBlockState());
            }
        }
        // 给一条北侧绕开 (4,64,6) 与 (5,64,6) 的空路，验证能从 (2,64,6) 接到 (6,64,6)。
        for (int x = 2; x <= 6; x++) {
            rig.world.blocks.put(new BlockPos(x, 64, 5), Blocks.AIR.defaultBlockState());
        }
        rig.reader.put(otherNetNear, "kinetic:999");
        rig.reader.put(sealedMember, "kinetic:-96207267254206");
        rig.reader.put(attachableMember, "kinetic:-96207267254206");
        rig.reader.put(TARGET, "kinetic:111");
        rig.reader.lines = new ShaftLines();
        rig.type.portsAt = at -> at.equals(sealedMember) ? List.of()
                : List.of(new ExchangePoint(at, Direction.NORTH, ExchangePoint.Medium.ROTATION, ExchangePoint.Flow.BOTH, ""),
                        new ExchangePoint(at, Direction.SOUTH, ExchangePoint.Medium.ROTATION, ExchangePoint.Flow.BOTH, ""),
                        new ExchangePoint(at, Direction.EAST, ExchangePoint.Medium.ROTATION, ExchangePoint.Flow.BOTH, ""),
                        new ExchangePoint(at, Direction.WEST, ExchangePoint.Medium.ROTATION, ExchangePoint.Flow.BOTH, ""));
        rig.machineRuns();
        rig.area.offer(new ReadsMachineArea.Round(List.of(
                new ReadsMachineArea.Cell(otherNetNear, Blocks.FURNACE.defaultBlockState(), false),
                new ReadsMachineArea.Cell(sealedMember, Blocks.FURNACE.defaultBlockState(), false),
                new ReadsMachineArea.Cell(attachableMember, Blocks.FURNACE.defaultBlockState(), false)), 0, true, false));
        rig.lineBuilding = line -> new LaidAtOnce(() -> rig.reader.put(TARGET, "kinetic:-96207267254206"));

        TaskResult connected = rig.run(parsed);
        assertEquals(TaskResult.Status.DONE, connected.status(), connected.summary());
        MachineConnectDetails details = (MachineConnectDetails) connected.details();
        assertEquals(new WorldPosition(attachableMember.getX(), attachableMember.getY(), attachableMember.getZ(),
                "minecraft:overworld"), details.sourceCell(), "跳过别张网和封死没接口的构件，挑中最近的可接线构件");
        assertTrue(details.joined());

        // 现场没有这张动力网时，按 NOT_FOUND 明确说明找不到该网络编号的成员。
        Rig missingRig = new Rig(tempDir);
        missingRig.area.offer(new ReadsMachineArea.Round(List.of(), 0, true, false));
        TaskResult missing = missingRig.run(new MachineConnectInput("kinetic", positionOf(TARGET), Optional.empty(),
                Optional.of("kinetic:-96207267254206"), 16, null, Permissions.DEFAULT));
        assertEquals(TaskResult.Status.FAILED, missing.status());
        assertEquals(Problem.Kind.NOT_FOUND, missing.problem().kind());
        assertTrue(missing.problem().message().contains("kinetic:-96207267254206"), missing.problem().message());
    }

    private static StepContext stepOf(Goal goal, TickContext tick) {
        return new StepContext() {
            @Override public Goal goal() { return goal; }
            @Override public int stepIndex() { return 0; }
            @Override public TickContext tick() { return tick; }
        };
    }

    /** 一刻铺完的那段施工：铺完时跑一下给的效果（让网络读数跟着变）。 */
    private static final class LaidAtOnce implements Task {
        private final Runnable onLaid;

        LaidAtOnce(Runnable onLaid) {
            this.onLaid = onLaid;
        }

        @Override public TickResult tick(TickContext context) {
            onLaid.run();
            return TickResult.finished(TaskResult.done("线路铺好了"));
        }

        @Override public void pause() {
        }

        @Override public TaskResult close(CloseReason reason) {
            return TaskResult.done("线路铺好了");
        }

        @Override public String describe() {
            return "一刻铺完的线路";
        }
    }

    /** 测试用网络线材：按 NetworkKind 匹配，不依赖实物方块。 */
    private static final class MeCableLines implements LineMaterials {
        private final NetworkKind kind;

        MeCableLines(NetworkKind kind) { this.kind = kind; }

        @Override public ExchangePoint.Medium medium() { return ExchangePoint.Medium.ITEM; }
        @Override public NetworkKind network() { return kind; }
        @Override public BlockState straight(Direction.Axis axis) { return Blocks.GLASS.defaultBlockState(); }
        @Override public Optional<BlockState> turn(Direction.Axis in, Direction.Axis out) {
            return Optional.of(Blocks.GLASS.defaultBlockState());
        }
        @Override public boolean joins(BlockState neighbor) { return false; }
        @Override public Set<Direction> connectedFaces(BlockState piece) { return EnumSet.allOf(Direction.class); }
        @Override public Optional<Span> span() { return Optional.empty(); }
    }

    /** 测试用的线缆：不分方向、六面都接，接的是能量；不会把旁边的方块一起接上。 */
    private static final class CableLines implements LineMaterials {
        @Override public ExchangePoint.Medium medium() {
            return ExchangePoint.Medium.ENERGY;
        }

        @Override public BlockState straight(Direction.Axis axis) {
            return Blocks.STONE.defaultBlockState();
        }

        @Override public Optional<BlockState> turn(Direction.Axis in, Direction.Axis out) {
            return Optional.of(Blocks.STONE.defaultBlockState());
        }

        @Override public boolean joins(BlockState neighbor) {
            return false;
        }

        @Override public Set<Direction> connectedFaces(BlockState piece) {
            return EnumSet.allOf(Direction.class);
        }

        @Override public Optional<Span> span() {
            return Optional.empty();
        }
    }

    /** 测试线材：原木沿轴向接两面，拐弯用石头；不会把旁边的方块一起接上，也没有远距离跨越。 */
    private static final class ShaftLines implements LineMaterials {
        @Override public ExchangePoint.Medium medium() {
            return ExchangePoint.Medium.ROTATION;
        }

        @Override public BlockState straight(Direction.Axis axis) {
            return Blocks.OAK_LOG.defaultBlockState().setValue(BlockStateProperties.AXIS, axis);
        }

        @Override public Optional<BlockState> turn(Direction.Axis in, Direction.Axis out) {
            return Optional.of(Blocks.STONE.defaultBlockState());
        }

        @Override public boolean joins(BlockState neighbor) {
            return false;
        }

        @Override public Set<Direction> connectedFaces(BlockState piece) {
            if (!piece.hasProperty(BlockStateProperties.AXIS)) return EnumSet.allOf(Direction.class);
            Direction.Axis axis = piece.getValue(BlockStateProperties.AXIS);
            return Set.of(Direction.get(Direction.AxisDirection.POSITIVE, axis),
                    Direction.get(Direction.AxisDirection.NEGATIVE, axis));
        }

        @Override public Optional<Span> span() {
            return Optional.empty();
        }
    }

    /** 一直在铺、停不得的那段施工：记下被推进、叫停稳、暂停、收尾了几次，收尾时交代一条试过的办法。 */
    private static final class HeldBuild implements Task {
        int ticks;
        int stops;
        int pauses;
        int closes;

        @Override public TickResult tick(TickContext context) {
            ticks++;
            return TickResult.RUNNING;
        }

        @Override public void pause() {
            pauses++;
        }

        // 悬在半空铺轴：先到安全处再停要先落地，这几刻里一直没停稳。
        @Override public boolean stopSafely() {
            stops++;
            return true;
        }

        @Override public boolean stoppedSafely() {
            return false;
        }

        @Override public Interruptibility interruptibility(TickContext context) {
            return Interruptibility.UNSAFE_TO_STOP;
        }

        @Override public TaskResult close(CloseReason reason) {
            closes++;
            return TaskResult.builder(TaskResult.Status.CANCELLED, "铺到一半停下")
                    .attempts(List.of(new Attempt("铺线路", "铺了两格轴就被叫停"))).build();
        }

        @Override public String describe() {
            return "停不得的铺线路";
        }
    }

    private static Target positionOf(BlockPos cell) {
        return new Target.Position(cell.getX(), cell.getY(), cell.getZ(), null);
    }

    /** 一套离线替身：目标一格熔炉（有机器类型认领）、一张应力网、扫描按脚本给。 */
    private static final class Rig {
        final MachineTestDoubles.FakeMachineType type =
                new MachineTestDoubles.FakeMachineType("test:press", "测试压机", MachineRole.PROCESSING,
                        state -> state.is(Blocks.FURNACE));
        final MachineTestDoubles.FakeWorld world = new MachineTestDoubles.FakeWorld();
        final MachineTestDoubles.FakeNetworkReader reader =
                new MachineTestDoubles.FakeNetworkReader("kinetic", "应力网络：轴、齿轮连起来的一组");
        final MachineTestDoubles.FakeArea area = new MachineTestDoubles.FakeArea();
        final MachineServices services;
        final Path tempDir;
        /** 铺线路的施工任务怎么建；没给的场景不该走到施工。 */
        MachineConnectTask.BuildsLine lineBuilding = line -> {
            throw new AssertionError("这里的场景不该走到施工");
        };

        Rig(Path tempDir) {
            this.tempDir = tempDir;
            world.dimension = "minecraft:overworld";
            world.playerAt = TARGET.west();
            world.blocks.put(TARGET, Blocks.FURNACE.defaultBlockState());
            services = new MachineServices(() -> null, world, List.of(type), List.of(reader),
                    area, new RecipeLookup(List.of(), new GameRecipeTable(Optional::empty)),
                    new MachineTestDoubles.FakeNeeds(), new MachineTestDoubles.FakeClose(),
                    new MachineTestDoubles.FakeClicks(), new MachineTestDoubles.FakeSeen(),
                    new MachineTestDoubles.FakePlaces());
        }

        void machineRuns() {
            type.state = () -> new MachineState(MachineState.Activity.RUNNING, 120.0, null, List.of(), Map.of(), "");
        }

        MachineConnectTask task(MachineConnectInput input) {
            DocumentStore documents = new DocumentStore(tempDir.resolve("state.sqlite"));
            return new MachineConnectTask(input, services, new MachineArchives(documents, "world1"),
                    new WorldMemory(documents, "world1"), lineBuilding);
        }

        TaskResult run(MachineConnectInput input) {
            MachineConnectTask task = task(input);
            task.start(tick());
            for (long i = 0; i < 2000; i++) {
                if (task.tick(tick()) instanceof TickResult.Finished finished) {
                    return finished.result();
                }
            }
            throw new AssertionError("两千刻都没做完");
        }

        private TickContext tick() {
            long now = ++ticks;
            return new TickContext() {
                @Override public long gameTick() {
                    return now;
                }

                @Override public PlayerContext player() {
                    return null;
                }
            };
        }

        private long ticks;
    }
}
