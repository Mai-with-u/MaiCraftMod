// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.machine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.maiwithu.maicraft.ability.machine.MachineBuildTaskTestDoubles.ANCHOR;
import static org.maiwithu.maicraft.ability.machine.MachineBuildTaskTestDoubles.DIM;
import static org.maiwithu.maicraft.ability.machine.MachineBuildTaskTestDoubles.FURNACE;
import static org.maiwithu.maicraft.ability.machine.MachineBuildTaskTestDoubles.FailingInstall;
import static org.maiwithu.maicraft.ability.machine.MachineBuildTaskTestDoubles.FakeSite;
import static org.maiwithu.maicraft.ability.machine.MachineBuildTaskTestDoubles.Rig;
import static org.maiwithu.maicraft.ability.machine.MachineBuildTaskTestDoubles.ReportingInstall;
import static org.maiwithu.maicraft.ability.machine.MachineBuildTaskTestDoubles.blueprint;
import static org.maiwithu.maicraft.ability.machine.MachineBuildTaskTestDoubles.buildInput;
import static org.maiwithu.maicraft.ability.machine.MachineBuildTaskTestDoubles.immediate;

import com.google.gson.JsonParser;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.maiwithu.maicraft.ability.machine.spi.InstallReport;
import org.maiwithu.maicraft.ability.machine.spi.Installation;
import org.maiwithu.maicraft.ability.machine.spi.MachineRole;
import org.maiwithu.maicraft.ability.machine.spi.PartCell;
import org.maiwithu.maicraft.behavior.acquire.mining.DigsBlocks;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemNeeds;
import org.maiwithu.maicraft.behavior.approach.ApproachTarget;
import org.maiwithu.maicraft.behavior.approach.BringsPlayerClose;
import org.maiwithu.maicraft.ability.vehicle.api.VehicleControls;
import org.maiwithu.maicraft.behavior.construction.AnchorResolver;
import org.maiwithu.maicraft.behavior.construction.ConstructionDetails;
import org.maiwithu.maicraft.behavior.construction.ConstructionApi;
import org.maiwithu.maicraft.behavior.construction.ConstructionServices;
import org.maiwithu.maicraft.behavior.construction.PlacementConfirmation;
import org.maiwithu.maicraft.behavior.construction.PlacementPrediction;
import org.maiwithu.maicraft.behavior.construction.PlannedCell;
import org.maiwithu.maicraft.behavior.construction.ReadsBlocks;
import org.maiwithu.maicraft.behavior.construction.spi.PlacementRules;
import org.maiwithu.maicraft.behavior.interaction.InteractionResult;
import org.maiwithu.maicraft.behavior.permission.PermissionCheck;
import org.maiwithu.maicraft.behavior.recipe.GameRecipeTable;
import org.maiwithu.maicraft.behavior.recipe.RecipeLookup;
import org.maiwithu.maicraft.behavior.worldmemory.WorldMemory;
import org.maiwithu.maicraft.game.interaction.InteractionConfirmation;
import org.maiwithu.maicraft.kernel.goal.Goal;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.goal.StepContext;
import org.maiwithu.maicraft.kernel.goal.StepDecision;
import org.maiwithu.maicraft.kernel.goal.Target;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.param.ParamValues;
import org.maiwithu.maicraft.kernel.param.ParseResult;
import org.maiwithu.maicraft.kernel.result.Change;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.storage.DocumentStore;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.CloseReason;
import org.maiwithu.maicraft.kernel.task.Interruptibility;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.kernel.task.TickResult;
import java.time.Instant;
import org.maiwithu.maicraft.behavior.worldmemory.MemoryKind;
import org.maiwithu.maicraft.behavior.construction.Blueprint;
import org.maiwithu.maicraft.behavior.construction.SurveyRequest;
import org.maiwithu.maicraft.behavior.construction.SiteSurvey;
import org.maiwithu.maicraft.behavior.permission.StructureProtection;
import org.maiwithu.maicraft.game.player.PlayerContext;

/**
 * 按机器蓝图施工的任务：已满足一个动作不做、施工与安装段部件设置按顺序做、机器的格引擎不放、
 * 施工缺料不回滚已放的、拆整台逐格挖并标档案、补丁并进档案；施工与改设置跟着建机器暂停、收尾。
 */
class MachineBuildTaskTest {

    @TempDir
    Path tempDir;

    @BeforeAll
    static void bootMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void 新机器会拆箱子时返回整张地图_不继续安装也不记档案() {
        Rig rig = new Rig(tempDir);
        rig.world.blocks.put(ANCHOR, Blocks.CHEST.defaultBlockState());
        MachineBuildInput input = buildInput(blueprint(null, null, null), null, "压机");
        for (boolean only : List.of(true, false)) {
            TaskResult result = rig.run(input.withSurvey(new SurveyRequest(only, null, StructureProtection.NONE, null)));
            assertEquals(only ? TaskResult.Status.DONE : TaskResult.Status.FAILED, result.status(), result.toString());
            if (!only) assertEquals(Problem.Kind.NEED_APPROVAL, result.problem().kind());
            assertTrue(result.details() instanceof SiteSurvey.Report);
            assertTrue(rig.world.blocks.get(ANCHOR).is(Blocks.CHEST));
            assertTrue(rig.archives.find("压机").isEmpty());
        }
    }

    @Test
    void 开始时已和蓝图一致_一个动作都不做() {
        Rig rig = new Rig(tempDir);
        MachineBlueprint plan = blueprint(null, null, new MachineBlueprint.Setting(BlockPos.ZERO, "mode", "fast"));
        rig.type.settingValues.put("mode", "fast");
        rig.world.blocks.put(ANCHOR, FURNACE);
        MachineArchive archive = MachineArchive.fresh("压机", DIM, ANCHOR, plan, null);
        TaskResult result = rig.run(buildInput(plan, archive, "压机"));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertTrue(result.changes().isEmpty(), "没动手就不该有变化");
        assertTrue(rig.type.touched.isEmpty(), "一个动作都不做");
        assertEquals("压机", ((MachineBuildDetails) result.details()).archiveName());
    }

    @Test
    void 施工完了装段再装部件再改设置() {
        Rig rig = new Rig(tempDir);
        MachineBlueprint.Segment segment = new MachineBlueprint.Segment("test:belt",
                List.of(new BlockPos(0, 1, 0)));
        MachineBlueprint.Part part = new MachineBlueprint.Part(BlockPos.ZERO, Direction.NORTH, "test:part");
        MachineBlueprint.Setting setting = new MachineBlueprint.Setting(BlockPos.ZERO, "mode", "fast");
        MachineBlueprint plan = blueprint(part, segment, setting);
        rig.type.installationOk = installation -> true;
        rig.type.partOk = partCell -> true;
        rig.type.installActions.add(new MachineTestDoubles.Scripted(1,
                () -> rig.type.installedOk = installation -> true));
        rig.type.mountActions.add(new MachineTestDoubles.Scripted(1,
                () -> rig.type.mountedOk = partCell -> true));
        rig.type.settingValues.put("mode", "slow");
        rig.type.onChange.put("mode", () -> rig.type.settingValues.put("mode", "fast"));
        TaskResult result = rig.run(buildInput(plan, null, "压机"));
        assertEquals(TaskResult.Status.DONE, result.status(),
                result.summary() + " / 问题:" + result.problem() + " / 试过:" + result.attempts());
        MachineBuildDetails details = (MachineBuildDetails) result.details();
        assertTrue(details.installations().get(0).installed(), result.summary());
        assertTrue(details.parts().get(0).mounted(), result.summary());
        assertTrue(details.settings().get(0).applied(), result.summary());
        assertEquals("fast", details.settings().get(0).readback());
        assertEquals(List.of("install:test:belt", "mount:test:part", "change:mode"), rig.type.touched,
                "安装段 → 部件 → 设置，按顺序做");
        assertEquals(1, details.cells().getOrDefault("checked_by_machine", 0), "安装段的格由机器核对");
        assertEquals(1, details.cells().getOrDefault("placed", 0), "普通格由引擎放");
        assertEquals(FURNACE, rig.world.blocks.get(ANCHOR));
        // 建成入档：蓝图与位置对上，世界记忆里能看到这台机器。
        MachineArchive stored = rig.archives.find("压机").orElseThrow();
        assertEquals(plan, stored.blueprint());
        assertEquals(ANCHOR, stored.anchor());
        assertTrue(rig.memory.allRecords().stream().anyMatch(record ->
                record.kind() == MemoryKind.MACHINE
                        && "压机".equals(record.blockType())));
    }

    @Test
    void 未起名的机器施工正常完成但不建永久档案也不写世界记忆() throws Exception {
        Rig rig = new Rig(tempDir);
        MachineBlueprint plan = blueprint(null, null, null);
        TaskResult result = rig.run(buildInput(plan, null, null));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertEquals(FURNACE, rig.world.blocks.get(ANCHOR));
        MachineBuildDetails details = (MachineBuildDetails) result.details();
        assertEquals(null, details.archiveName(), "匿名施工不生成默认坐标档案名");
        assertTrue(rig.documents.keys(MachineArchives.SCOPE, "world1").isEmpty(), "匿名施工不落永久机器档案");
        assertTrue(rig.memory.allRecords().stream().noneMatch(record -> record.kind() == MemoryKind.MACHINE));
    }

    @Test
    void 计划阶段坐标无name施工不自动起默认档案名() {
        Rig rig = new Rig(tempDir);
        AnchorResolver anchors = new AnchorResolver(id -> Optional.empty(), name -> Optional.empty(),
                () -> new WorldPosition(ANCHOR.getX(), ANCHOR.getY(), ANCHOR.getZ(), DIM), (x, z) -> Optional.of(64));
        MachineVehicles noVehicles = new MachineVehicles(List.of(), new VehicleControls(rig.documents, "world1"),
                id -> Optional.empty(), List.of(), id -> Optional.empty(), List.of());
        MachineBuildModule module = new MachineBuildModule(rig.services, rig.archives, anchors, Optional.empty(),
                rig.memory, permissions -> rig.site.services(), noVehicles);
        ParseResult parsed = module.spec().paramSpecs().parse(JsonParser.parseString(
                "{\"blueprint\":{\"cells\":[{\"offset\":[0,0,0],\"block\":\"minecraft:furnace\"}]}}").getAsJsonObject());
        assertTrue(parsed.ok(), () -> parsed.errors().toString());
        ParamValues params = parsed.params();
        Goal goal = Goal.of("maicraft:machine_build",
                new Target.Position(ANCHOR.getX(), ANCHOR.getY(), ANCHOR.getZ(), null), params);
        StepDecision decision = module.decide(new StepContext() {
            @Override public Goal goal() { return goal; }
            @Override public int stepIndex() { return 0; }
            @Override public TickContext tick() { return null; }
        });
        MachineBuildInput input = assertInstanceOf(MachineBuildInput.class,
                assertInstanceOf(StepDecision.Run.class, decision).input());
        assertNull(input.name(), "坐标且未传 name 的机器施工应返回 name=null，不自动拼\"机器@x,y,z\"");
    }

    @Test
    void 施工缺料_已放的不回滚按缺料收场() {
Rig rig = new Rig(tempDir);
        rig.site.fail = true;
        MachineBlueprint plan = blueprint(null, null, null);
        TaskResult result = rig.run(buildInput(plan, null, "压机"));
        assertEquals(TaskResult.Status.PARTIAL, result.status(), result.summary());
        assertEquals(Problem.Kind.NEED_ITEM, result.problem().kind());
        assertTrue(rig.world.blocks.get(ANCHOR) == null || rig.world.blocks.get(ANCHOR).isAir(),
                "没放成就是没放成，不冒充");
    }

    @Test
    void 拆整台_逐格挖掉档案标拆除() {
        Rig rig = new Rig(tempDir);
        MachineBlueprint plan = blueprint(null, null, null);
        rig.world.blocks.put(ANCHOR, FURNACE);
        MachineArchive archive = MachineArchive.fresh("旧压机", DIM, ANCHOR, plan, null);
        rig.archives.save(archive);
        rig.memory.rememberMachine(new WorldPosition(ANCHOR.getX(), ANCHOR.getY(), ANCHOR.getZ(), DIM),
                "旧压机", Instant.now());
        TaskResult result = rig.run(new MachineBuildInput(true, null,
                new WorldPosition(ANCHOR.getX(), ANCHOR.getY(), ANCHOR.getZ(), DIM), "旧压机", archive,
                Permissions.DEFAULT, "拆掉机器"));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertTrue(rig.world.blocks.get(ANCHOR).isAir(), "机器格被挖掉");
        assertTrue(rig.archives.find("旧压机").orElseThrow().removed(), "档案标为已拆除，蓝图保留");
        assertTrue(rig.memory.allRecords().stream().noneMatch(record ->
                record.kind() == MemoryKind.MACHINE), "拆掉的机器从记忆抹掉");
    }

    @Test
    void 拆整台_安装段连到的另一头不拆_这一段自己放的跟着拆() {
        // 链条连到主城那台、机械臂的取放点：不是这台机器的，拆整台不能拆到；机械臂、线缆这类这一段自己放下的跟着拆。
        Rig rig = new Rig(tempDir);
        BlockPos far = new BlockPos(5, 0, 0);
        BlockPos arm = new BlockPos(0, 1, 0);
        MachineBlueprint plan = blueprint(null, new MachineBlueprint.Segment("test:chain", List.of(BlockPos.ZERO, far)), null);
        MachineBlueprint withArm = new MachineBlueprint(plan.cells(), plan.parts(), List.of(plan.installations().getFirst(),
                new MachineBlueprint.Segment("test:arm", List.of(arm, far))), plan.settings(), plan.processes());
        rig.world.blocks.put(ANCHOR, FURNACE);
        rig.world.blocks.put(ANCHOR.offset(far), Blocks.STONE.defaultBlockState());
        rig.world.blocks.put(ANCHOR.offset(arm), Blocks.STONE.defaultBlockState());
        rig.type.placed = installation -> installation.kind().equals("test:arm")
                ? Optional.of(List.of(installation.cells().getFirst())) : Optional.of(List.of());
        MachineArchive archive = MachineArchive.fresh("接线", DIM, ANCHOR, withArm, null);
        rig.archives.save(archive);
        TaskResult result = rig.run(new MachineBuildInput(true, null,
                new WorldPosition(ANCHOR.getX(), ANCHOR.getY(), ANCHOR.getZ(), DIM), "接线", archive,
                Permissions.DEFAULT, "拆掉接线"));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertTrue(rig.world.blocks.get(ANCHOR).isAir(), "cells 里的格被挖掉");
        assertTrue(rig.world.blocks.get(ANCHOR.offset(arm)).isAir(), "这一段自己放的机械臂跟着拆");
        assertEquals(Blocks.STONE.defaultBlockState(), rig.world.blocks.get(ANCHOR.offset(far)), "另一头不是这台的，留着");
    }

    @Test
    void 补丁并进已有档案_按档案锚点施工() {
        Rig rig = new Rig(tempDir);
        MachineBlueprint original = blueprint(null, null, null);
        rig.world.blocks.put(ANCHOR, FURNACE);
        MachineArchive archive = MachineArchive.fresh("压机", DIM, ANCHOR, original, null);
        MachineBlueprint added = new MachineBlueprint(
                List.of(PlannedCell.block(new BlockPos(1, 0, 0), Blocks.STONE.defaultBlockState(), Set.of())),
                List.of(), List.of(), List.of(), List.of());
        MachineBlueprint merged = MachinePatch.merge(original, added);
        TaskResult result = rig.run(buildInput(merged, archive, "压机"));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        assertNotNull(rig.world.blocks.get(ANCHOR.offset(new BlockPos(1, 0, 0))), "新增的格放出来了");
        assertEquals(2, rig.archives.find("压机").orElseThrow().blueprint().cells().size(), "档案并入了补丁");
    }

    @Test
    void 安装段两端写了方块的先由引擎放好_再交给机器装段() {
        Rig rig = new Rig(tempDir);
        BlockPos first = new BlockPos(0, 0, 0);
        BlockPos last = new BlockPos(2, 0, 0);
        BlockState shaft = Blocks.OAK_LOG.defaultBlockState();
        MachineBlueprint.Segment segment = new MachineBlueprint.Segment("test:belt",
                List.of(first, new BlockPos(1, 0, 0), last));
        MachineBlueprint plan = new MachineBlueprint(List.of(PlannedCell.block(first, shaft, Set.of()),
                PlannedCell.block(last, shaft, Set.of())), List.of(), List.of(segment), List.of(), List.of());
        rig.type.installationOk = installation -> true;
        // 装段的那一刻两端的"轴"要已经放好：传送带物品只认点在轴上。
        rig.type.installActions.add(new MachineTestDoubles.Scripted(1, () -> {
            assertEquals(shaft, rig.world.blocks.get(ANCHOR.offset(first)), "装段前左端已放好");
            assertEquals(shaft, rig.world.blocks.get(ANCHOR.offset(last)), "装段前右端已放好");
            rig.type.installedOk = installation -> true;
        }));
        TaskResult result = rig.run(buildInput(plan, null, "带子"));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary() + " / 问题:" + result.problem());
        assertTrue(((MachineBuildDetails) result.details()).installations().get(0).installed());
    }

    @Test
    void 已经装成的安装段整段交给机器_引擎不把带子拆回轴() {
        Rig rig = new Rig(tempDir);
        BlockPos first = new BlockPos(1, 0, 0);
        BlockPos last = new BlockPos(2, 0, 0);
        MachineBlueprint.Segment segment = new MachineBlueprint.Segment("test:belt", List.of(first, last));
        MachineBlueprint plan = new MachineBlueprint(List.of(PlannedCell.block(BlockPos.ZERO, FURNACE, Set.of()),
                PlannedCell.block(first, Blocks.OAK_LOG.defaultBlockState(), Set.of())), List.of(), List.of(segment),
                List.of(), List.of());
        // 现场：两端早就变成了"带子"（这里用石头代替），机器类型说这段已经装成。
        rig.world.blocks.put(ANCHOR.offset(first), Blocks.STONE.defaultBlockState());
        rig.world.blocks.put(ANCHOR.offset(last), Blocks.STONE.defaultBlockState());
        rig.type.installationOk = installation -> true;
        rig.type.installedOk = installation -> true;
        TaskResult result = rig.run(buildInput(plan, null, "带子"));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary() + " / 问题:" + result.problem());
        assertEquals(Blocks.STONE.defaultBlockState(), rig.world.blocks.get(ANCHOR.offset(first)), "带子没被拆回轴");
        assertTrue(rig.type.touched.isEmpty(), "装成的段不再装一遍");
    }

    @Test
    void 压在安装段上的格_装完段再放() {
        Rig rig = new Rig(tempDir);
        BlockPos first = new BlockPos(0, 0, 0);
        BlockPos middle = new BlockPos(1, 0, 0);
        BlockPos last = new BlockPos(2, 0, 0);
        BlockPos onBelt = new BlockPos(1, 1, 0);
        BlockState shaft = Blocks.OAK_LOG.defaultBlockState();
        // 带漏斗的替身：玻璃压在带子中间那格上，联动放置规则说它要等下面那格先好。
        rig.site.rules.add(new PlacementRules() {
            @Override public Optional<Placement> placementFor(BlockState state, BlockPos at, ReadsBlocks world) {
                return Optional.empty();
            }

            @Override public List<BlockPos> placeAfter(BlockState state) {
                return state.is(Blocks.GLASS) ? List.of(new BlockPos(0, -1, 0)) : List.of();
            }
        });
        MachineBlueprint.Segment segment = new MachineBlueprint.Segment("test:belt", List.of(first, middle, last));
        MachineBlueprint plan = new MachineBlueprint(List.of(PlannedCell.block(first, shaft, Set.of()),
                PlannedCell.block(last, shaft, Set.of()), PlannedCell.block(onBelt, Blocks.GLASS.defaultBlockState(), Set.of())),
                List.of(), List.of(segment), List.of(), List.of());
        // 漏斗位置上的箱子也必须在第一遍施工前报告，不能先放两端的轴。
        rig.world.blocks.put(ANCHOR.offset(onBelt), Blocks.CHEST.defaultBlockState());
        TaskResult conflict = rig.run(buildInput(plan, null, "带子")
                .withSurvey(new SurveyRequest(false, null, StructureProtection.NONE, null)));
        assertEquals(Problem.Kind.NEED_APPROVAL, conflict.problem().kind());
        assertTrue(((SiteSurvey.Report) conflict.details()).clear().containsKey("minecraft:chest"));
        assertTrue(rig.world.blocks.getOrDefault(ANCHOR, Blocks.AIR.defaultBlockState()).isAir());
        rig.world.blocks.remove(ANCHOR.offset(onBelt));
        rig.type.installationOk = installation -> true;
        rig.type.installActions.add(new MachineTestDoubles.Scripted(1, () -> {
            assertFalse(rig.world.blocks.containsKey(ANCHOR.offset(onBelt)), "装段前压在上面的格还没放");
            rig.world.blocks.put(ANCHOR.offset(middle), Blocks.STONE.defaultBlockState());
            rig.type.installedOk = installation -> true;
        }));
        TaskResult result = rig.run(buildInput(plan, null, "带子"));
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary() + " / 问题:" + result.problem());
        assertEquals(Blocks.GLASS.defaultBlockState(), rig.world.blocks.get(ANCHOR.offset(onBelt)), "装完段后放上了");
    }

    @Test
    void 压着的安装段没装成_上面的格不放照实记下() {
        Rig rig = new Rig(tempDir);
        BlockPos first = new BlockPos(0, 0, 0);
        BlockPos last = new BlockPos(2, 0, 0);
        BlockPos onBelt = new BlockPos(1, 1, 0);
        rig.site.rules.add(new PlacementRules() {
            @Override public Optional<Placement> placementFor(BlockState state, BlockPos at, ReadsBlocks world) {
                return Optional.empty();
            }

            @Override public List<BlockPos> placeAfter(BlockState state) {
                return state.is(Blocks.GLASS) ? List.of(new BlockPos(0, -1, 0)) : List.of();
            }
        });
        MachineBlueprint.Segment segment = new MachineBlueprint.Segment("test:belt",
                List.of(first, new BlockPos(1, 0, 0), last));
        MachineBlueprint plan = new MachineBlueprint(List.of(PlannedCell.block(first, Blocks.OAK_LOG.defaultBlockState(), Set.of()),
                PlannedCell.block(onBelt, Blocks.GLASS.defaultBlockState(), Set.of())),
                List.of(), List.of(segment), List.of(), List.of());
        rig.type.installationOk = installation -> true;
        rig.type.installActions.add(new MachineTestDoubles.Scripted(1, () -> { }));
        TaskResult result = rig.run(buildInput(plan, null, "带子"));
        assertEquals(TaskResult.Status.PARTIAL, result.status(), result.summary());
        assertFalse(rig.world.blocks.containsKey(ANCHOR.offset(onBelt)), "带子没装成，压在上面的格不放");
        assertTrue(result.attempts().stream().anyMatch(attempt -> attempt.result().contains("压着的安装段没装成")));
    }

    @Test
    void 没有联动认安装段_照实记下不冒充建成() {
        Rig rig = new Rig(tempDir);
        MachineBlueprint.Segment segment = new MachineBlueprint.Segment("test:belt", List.of(new BlockPos(0, 1, 0)));
        MachineBlueprint plan = blueprint(null, segment, null);
        rig.type.installationOk = installation -> true;
        TaskResult result = rig.run(buildInput(plan, null, "压机"));
        assertEquals(TaskResult.Status.PARTIAL, result.status(), result.summary());
        MachineBuildDetails details = (MachineBuildDetails) result.details();
        assertFalse(details.installations().get(0).installed());
        assertTrue(details.installations().get(0).note().contains("没有机器类型认"), result.summary());
        // 没有机器类型认这种安装段才是真不支持：问题里直接说原因，并提示装上联动再来。
        assertEquals(Problem.Kind.UNSUPPORTED, result.problem().kind());
        assertEquals("还有 1 段安装段没做成：没有机器类型认安装段 test:belt", result.problem().message());
        assertTrue(result.problem().suggestion().contains("联动"), result.problem().suggestion());
    }

    @Test
    void 几段安装段各有原因_合并计数_种类跟着件数多的() {
        // 两段装的时候够不着、一段没有机器类型认：问题里两种原因都说到并带件数，种类按够不着的那两段算到不了，
        // 不再一律报不支持。
        Rig rig = new Rig(tempDir);
        List<MachineBlueprint.Segment> segments = List.of(
                new MachineBlueprint.Segment("test:belt", List.of(new BlockPos(0, 1, 0))),
                new MachineBlueprint.Segment("test:belt", List.of(new BlockPos(1, 1, 0))),
                new MachineBlueprint.Segment("test:belt", List.of(new BlockPos(2, 1, 0))));
        MachineBlueprint plan = new MachineBlueprint(List.of(PlannedCell.block(new BlockPos(0, 0, 0), FURNACE, Set.of())),
                List.of(), segments, List.of(), List.of());
        rig.type.installationOk = installation -> true;
        rig.type.installActions.add(new FailingInstall(Problem.of(Problem.Kind.UNREACHABLE, "够不着带子的两端；试过 3 个站位")));
        rig.type.installActions.add(new FailingInstall(Problem.of(Problem.Kind.UNREACHABLE, "够不着带子的两端；试过 5 个站位")));
        TaskResult result = rig.run(buildInput(plan, null, "带子"));
        assertEquals(TaskResult.Status.PARTIAL, result.status(), result.summary());
        assertEquals(Problem.Kind.UNREACHABLE, result.problem().kind());
        assertEquals("还有 3 段安装段没做成：2 件够不着带子的两端、1 件没有机器类型认安装段 test:belt",
                result.problem().message());
        MachineBuildDetails details = (MachineBuildDetails) result.details();
        assertEquals("够不着带子的两端；试过 3 个站位", details.installations().get(0).note(), "细节里照旧给整句经过");
    }


    @Test
    void 装安装段顺手做成的事_没装成也照实记进变化() {
        // 连链条没连成，但清掉了手上锁链记着的接线起点：这笔变化随施工结果交出去。
        Rig rig = new Rig(tempDir);
        MachineBlueprint.Segment segment = new MachineBlueprint.Segment("test:belt", List.of(new BlockPos(0, 1, 0)));
        MachineBlueprint plan = blueprint(null, segment, null);
        rig.type.installationOk = installation -> true;
        Change cleared = new Change(Change.Kind.OTHER, "test:belt", 1, "清掉了手上记着的接线起点");
        rig.type.installActions.add(new ReportingInstall(cleared));
        TaskResult result = rig.run(buildInput(plan, null, "压机"));
        assertEquals(TaskResult.Status.PARTIAL, result.status(), result.summary());
        assertTrue(result.changes().contains(cleared), result.changes().toString());
        // 装的动作自己说卡住：照它的种类和结论句转述，不改成不支持。
        assertEquals(Problem.Kind.STUCK, result.problem().kind());
        assertEquals("还有 1 段安装段没做成：第二下没连上", result.problem().message());
    }


    @Test
    void 施工跟着建机器暂停与收尾_能不能停看施工手上的() {
        // 普通格交施工引擎按动作推进：施工正走向那一格时，建机器的暂停、先到安全处再停、收尾转到施工手上，能不能停也看它的。
        Rig rig = new Rig(tempDir);
        MachineTestDoubles.Held walking = new MachineTestDoubles.Held();
        rig.site.approach = walking;
        MachineBuildTask task = rig.runUntilBusy(buildInput(blueprint(null, null, null), null, "压机"), walking);
        assertTrue(task.describe().contains("施工"), task.describe());

        assertEquals(Interruptibility.UNSAFE_TO_STOP, task.interruptibility(rig.tick()),
                "施工手上那一下停不得，建机器就停不得");
        assertTrue(task.stopSafely(), "叫建机器先到安全处再停，转给施工手上那一下去落地");
        assertEquals(1, walking.stops, "走着的那一下收到先停稳");
        assertFalse(task.stoppedSafely(), "那一下还没停稳，建机器也没停稳");
        task.pause();
        assertEquals(1, walking.pauses, "建机器暂停，施工跟着停下松手");
        task.close(CloseReason.CANCELLED);
        assertEquals(1, walking.closes, "建机器收尾，施工跟着收尾");
    }

    @Test
    void 改设置跟着建机器暂停_先停稳与收尾() {
        // 熔炉已经在位，施工没什么要放；改设置按动作推进：正对着机器切换时，建机器的暂停、先到安全处再停、收尾都转过去。
        Rig rig = new Rig(tempDir);
        rig.world.blocks.put(ANCHOR, FURNACE);
        rig.type.settingValues.put("mode", "slow");
        MachineTestDoubles.Held switching = new MachineTestDoubles.Held();
        rig.type.changing = switching;
        MachineBuildTask task = rig.runUntilBusy(buildInput(blueprint(null, null,
                new MachineBlueprint.Setting(BlockPos.ZERO, "mode", "fast")), null, "压机"), switching);
        assertTrue(task.describe().contains("改装后设置"), task.describe());

        assertEquals(Interruptibility.UNSAFE_TO_STOP, task.interruptibility(rig.tick()),
                "切换那一下停不得，建机器就停不得");
        assertTrue(task.stopSafely(), "叫建机器先到安全处再停，转给改设置去收尾");
        assertEquals(1, switching.stops, "切换那一下收到先停稳");
        assertFalse(task.stoppedSafely(), "那一下还没停稳，建机器也没停稳");
        task.pause();
        assertEquals(1, switching.pauses, "建机器暂停，改设置跟着停下松手");
        task.close(CloseReason.CANCELLED);
        assertEquals(1, switching.closes, "建机器收尾，改设置跟着收尾");
    }

    @Test
    void 纯安装段无逐格方块且无档案_跳过逐格施工直接装段并核对完成() {
        // 对应 machine_connect(network="me") 且目标无档案时：蓝图 cells 为空、只有 ae2:me_cable 安装段。
        Rig rig = new Rig(tempDir);
        MachineBlueprint.Segment cable = new MachineBlueprint.Segment("ae2:me_cable",
                List.of(new BlockPos(1, 0, 0), new BlockPos(2, 0, 0)));
        MachineBlueprint pureCable = new MachineBlueprint(List.of(), List.of(), List.of(cable), List.of(), List.of());
        rig.type.installationOk = installation -> true;
        rig.type.installActions.add(new MachineTestDoubles.Scripted(1,
                () -> rig.type.installedOk = installation -> true));

        TaskResult result = rig.run(buildInput(pureCable, null, null));
        assertEquals(TaskResult.Status.DONE, result.status(),
                result.summary() + " / 问题:" + result.problem() + " / 试过:" + result.attempts());
        assertEquals(List.of("install:ae2:me_cable"), rig.type.touched, "跳过逐格施工直接装安装段");
        MachineBuildDetails details = (MachineBuildDetails) result.details();
        assertEquals(Boolean.TRUE, details.checkComplete());
        assertTrue(details.cells().isEmpty(), "没有逐格方块就不调用逐格施工引擎");
        assertTrue(details.checkCounts().isEmpty(), "没有逐格方块就不出逐格比对计数");
        assertEquals(1, details.installations().size());
        assertTrue(details.installations().getFirst().installed(), "AE2 线缆安装段核对通过");
        assertNull(details.archiveName(), "无档案施工不生成默认档案名");
        assertTrue(rig.archives.find("机器").isEmpty());
    }

    @Test
    void 纯安装段无逐格方块_装段失败按部分完成报清安装段原因() {
        Rig rig = new Rig(tempDir);
        MachineBlueprint.Segment cable = new MachineBlueprint.Segment("ae2:me_cable",
                List.of(new BlockPos(1, 0, 0), new BlockPos(2, 0, 0)));
        MachineBlueprint pureCable = new MachineBlueprint(List.of(), List.of(), List.of(cable), List.of(), List.of());
        rig.type.installationOk = installation -> true;
        rig.type.installActions.add(new FailingInstall(Problem.of(Problem.Kind.NEED_ITEM, "身上没有 AE2 线缆")));

        TaskResult result = rig.run(buildInput(pureCable, null, null));
        assertEquals(TaskResult.Status.PARTIAL, result.status(), result.summary());
        assertEquals(Problem.Kind.NEED_ITEM, result.problem().kind());
        assertTrue(result.problem().message().contains("身上没有 AE2 线缆"), result.problem().message());
        MachineBuildDetails details = (MachineBuildDetails) result.details();
        assertFalse(details.installations().getFirst().installed());
    }

    @Test
    void 纯安装段档案整机比对不构造空蓝图_按安装段核对结论收口() {
        Rig rig = new Rig(tempDir);
        MachineBlueprint.Segment cable = new MachineBlueprint.Segment("ae2:me_cable",
                List.of(new BlockPos(1, 0, 0), new BlockPos(2, 0, 0)));
        MachineBlueprint pureCable = new MachineBlueprint(List.of(), List.of(), List.of(cable), List.of(), List.of());
        MachineArchive archive = MachineArchive.fresh("纯线缆", DIM, ANCHOR, pureCable, null);
        rig.type.installedOk = installation -> true;

        ArchiveCheck.Result matched = ArchiveCheck.compare(archive, rig.services);
        assertTrue(matched.allMatch(), "无逐格方块且安装段已装成时整机比对通过");
        assertEquals(1, matched.installations().size());
        assertTrue(matched.installations().getFirst().done());

        rig.type.installedOk = installation -> false;
        ArchiveCheck.Result missing = ArchiveCheck.compare(archive, rig.services);
        assertFalse(missing.allMatch(), "安装段未装成时整机比对不通过");
    }

}
