// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.machine;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;

import org.maiwithu.maicraft.ability.design.api.BuildingDesign;
import org.maiwithu.maicraft.ability.design.api.DesignCompiler;
import org.maiwithu.maicraft.ability.design.api.DesignStore;
import org.maiwithu.maicraft.ability.machine.spi.StructureWorksites;
import org.maiwithu.maicraft.behavior.construction.AnchorResolver;
import org.maiwithu.maicraft.behavior.construction.ConstructionServices;
import org.maiwithu.maicraft.behavior.construction.PlannedCell;
import org.maiwithu.maicraft.behavior.worldmemory.WorldMemory;
import org.maiwithu.maicraft.game.ModIdentity;
import org.maiwithu.maicraft.kernel.ability.AbilityDoc;
import org.maiwithu.maicraft.kernel.ability.AbilityModule;
import org.maiwithu.maicraft.kernel.ability.AbilitySpec;
import org.maiwithu.maicraft.kernel.ability.ExecutionMode;
import org.maiwithu.maicraft.kernel.ability.Listing;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.goal.StepContext;
import org.maiwithu.maicraft.kernel.goal.StepDecision;
import org.maiwithu.maicraft.kernel.goal.Target;
import org.maiwithu.maicraft.kernel.goal.TargetKind;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import net.minecraft.world.level.block.Rotation;
import org.maiwithu.maicraft.behavior.construction.Blueprint;
import org.maiwithu.maicraft.behavior.construction.SurveyRequest;
import org.maiwithu.maicraft.behavior.permission.StructureProtection;
import org.maiwithu.maicraft.kernel.param.ParamSpec;
import org.maiwithu.maicraft.kernel.param.ParamSpecs;
import org.maiwithu.maicraft.kernel.param.ParamType;
import org.maiwithu.maicraft.kernel.param.ParamValues;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.TaskFactories;

/**
 * 按机器蓝图施工的能力：把一份机器蓝图落到 target 处——锚点、逐格施工、装安装段与部件、改装后设置，
 * 建成后并入机器档案；目标是已有档案时就是修改（补丁合并进整机），operation=remove 拆档案里的整台。
 *
 * <p>自己只做参数核对、锚点解析与补丁合并；核对、备料、清障、砌筑、倒桶、验收是施工引擎的事，
 * 安装段、部件与设置是机器类型的事，这台机器能不能转不在这里判，留给 machine_run。
 *
 * <p>target 给物理结构 s#、或指已经跟到结构上的档案名，就是在组装好的船上施工：蓝图偏移按结构局部坐标
 * （原点是结构上跟过来的档案锚点，没有档案时是物理组装器，再没有是地块中心），结构上没有档案就按原点新建一份记在它上面。
 */
final class MachineBuildModule implements AbilityModule {

    private final MachineServices services;
    private final MachineArchives archives;
    private final AnchorResolver anchors;
    private final Optional<DesignStore> designs;
    private final WorldMemory memory;
    /** 观察编号 s# 换成结构身份、结构上的工地：在组装好的船上施工用。 */
    private final MachineVehicles vehicles;
    /** 按这次任务的许可拼一份施工服务，交给施工引擎。 */
    private final Function<Permissions, ConstructionServices> construction;
    private final AbilitySpec spec = new AbilitySpec(
            ModIdentity.MOD_ID + ":machine_build",
            "按机器蓝图在 target 处建一台机器：逐格施工、装安装段与部件、改装后设置，显式起名或指向记住的地标时才建成入档；"
                    + "target 指已有档案就是修改，operation=remove 拆档案里的整台",
            AbilityDoc.forAbility("machine_build"),
            ParamSpecs.of(
                    ParamSpec.of("survey_only", ParamType.BOOLEAN).doc("只勘查，不施工。看清理清单、通道、备选坐标和选址地图").build(),
                    ParamSpec.of("confirm_site", ParamType.TEXT).doc("同意本次具体影响时原样带回勘查的确认值，换位置或改图要重新勘查").build(),
                    ParamSpec.of("blueprint", ParamType.JSON_OBJECT)
                            .doc("机器蓝图的正文（JSON 对象）：cells 逐格、parts 部件、installations 安装段、"
                                    + "settings 装后设置；和 design_id 二选一，operation=remove 时不给；"
                                    + "target 是物理结构 s# 时偏移按结构局部坐标").build(),
                    ParamSpec.of("design_id", ParamType.TEXT)
                            .doc("已保存的设计编号：按它存的方块清单建（没有机器附加条目）").build(),
                    ParamSpec.of("name", ParamType.TEXT)
                            .doc("新机器的档案名；不给且 target 不是记过的地标时不建永久档案。修改已有档案时不用给").build(),
                    ParamSpec.of("operation", ParamType.TEXT).defaultValue("build")
                            .doc("build 建或改（默认）/ remove 拆档案里的整台（target 指档案名）").build()),
            Set.of(TargetKind.HERE, TargetKind.SEEN, TargetKind.LANDMARK, TargetKind.POSITION),
            ExecutionMode.CONTROLS_PLAYER,
            Set.of(),
            List.of(),
            Listing.LISTED);

    MachineBuildModule(MachineServices services, MachineArchives archives, AnchorResolver anchors,
            Optional<DesignStore> designs, WorldMemory memory,
            Function<Permissions, ConstructionServices> construction, MachineVehicles vehicles) {
        this.services = Objects.requireNonNull(services, "services");
        this.archives = Objects.requireNonNull(archives, "archives");
        this.anchors = Objects.requireNonNull(anchors, "anchors");
        this.designs = Objects.requireNonNull(designs, "designs");
        this.memory = Objects.requireNonNull(memory, "memory");
        this.construction = Objects.requireNonNull(construction, "construction");
        this.vehicles = Objects.requireNonNull(vehicles, "vehicles");
    }

    @Override public AbilitySpec spec() {
        return spec;
    }

    // 蓝图正文、锚点、档案名与拆建开关在这里一次核清；落到档案或锚点后交给施工任务。
    @Override public StepDecision decide(StepContext step) {
        StepDecision decision = resolve(step);
        if (!(decision instanceof StepDecision.Run run) || !(run.input() instanceof MachineBuildInput input)) return decision;
        SurveyRequest survey = SurveyRequest.from(step.goal().params());
        MachineArchive archive = input.archive();
        // 不按档案外框整片放行，穿过另一台机器的线路仍要逐格确认。
        if (archive != null && !archive.blueprint().cells().isEmpty()) {
            survey = survey.renovating(StructureProtection.machine(archive.name()),
                    Blueprint.at(archive.dimension(), archive.anchor(), Rotation.NONE, archive.blueprint().cells()));
        }
        return new StepDecision.Run(input.withSurvey(survey));
    }

    private StepDecision resolve(StepContext step) {
        ParamValues params = step.goal().params();
        String operation = params.has("operation") ? params.text("operation") : "build";
        if (!operation.equals("build") && !operation.equals("remove")) {
            return fail("operation 只能是 build 或 remove，现在是 " + operation, Problem.Kind.INVALID_PARAMETER, null);
        }
        if (operation.equals("remove")) {
            return decideRemove(step, params);
        }
        int given = (params.has("blueprint") ? 1 : 0) + (params.has("design_id") ? 1 : 0);
        if (given != 1) {
            return fail("blueprint 和 design_id 二选一，现在给了 " + given + " 个", Problem.Kind.INVALID_PARAMETER, null);
        }
        MachineBlueprint parsed;
        String what;
        try {
            if (params.has("design_id")) {
                BuildingDesign design = designs.get().load(params.text("design_id"));
                parsed = cellsOnly(design);
                what = "设计「" + design.name() + "」";
            } else {
                parsed = MachineBlueprints.parse(params.json("blueprint"));
                what = "机器蓝图";
            }
        } catch (IllegalArgumentException invalid) {
            return fail(invalid.getMessage(), Problem.Kind.INVALID_PARAMETER, "按错误里的定位改参数再试");
        }
        return decideBuild(step, params, parsed, what);
    }

    // 建：目标是已有档案（按 landmark 名字找到）就合并补丁照档案锚点改，否则解析新锚点按新机器建。
    private StepDecision decideBuild(StepContext step, ParamValues params, MachineBlueprint parsed, String what) {
        if (step.goal().target() instanceof Target.Seen seen && seen.id().startsWith("s")) {
            return onStructure(seen.id(), parsed, params, step.goal().permissions());
        }
        if (step.goal().target() instanceof Target.Landmark landmark) {
            Optional<MachineArchive> byName = archives.find(landmark.name());
            if (byName.isPresent()) {
                return patch(byName.get(), parsed, step.goal().permissions());
            }
        }
        AnchorResolver.Resolution anchor = anchors.resolve(step.goal().target());
        if (anchor instanceof AnchorResolver.Resolution.Failed failed) {
            return fail(failed.problem().message(), failed.problem().kind(), failed.problem().suggestion());
        }
        WorldPosition at = ((AnchorResolver.Resolution.Ready) anchor).anchor();
        Problem offWorld = worldCheck(at);
        if (offWorld != null) {
            return new StepDecision.Finish(TaskResult.failed(offWorld.headline(), offWorld));
        }
        String name = archiveName(params, step.goal().target());
        if (name != null && archives.find(name).isPresent()) {
            return fail("档案名「" + name + "」已经有一台机器在用", Problem.Kind.INVALID_PARAMETER,
                    "换一个 name，或把 target 指到那台机器上来修改它");
        }
        Optional<StepDecision> over = overLimit(parsed);
        if (over.isPresent()) return over.get();
        return new StepDecision.Run(new MachineBuildInput(false, parsed, at, name, null,
                step.goal().permissions(), "按" + what + "在 (" + at.x() + "," + at.y() + "," + at.z() + ") 建机器"));
    }

    // 改：补丁相对档案锚点合并，建成什么以合并结果为准；档案在别的维度照实说去不了。
    private StepDecision patch(MachineArchive archive, MachineBlueprint parsed, Permissions permissions) {
        if (archive.onStructure()) {
            return onStructure(archive, null, parsed, permissions);
        }
        if (services.world().playerSpot().isEmpty()) {
            return fail("角色现在不在世界里，动不了机器", Problem.Kind.UNREACHABLE, "先回到世界");
        }
        if (!services.world().playerSpot().get().dimension().equals(archive.dimension())) {
            return fail("档案「" + archive.name() + "」在另一个维度（" + archive.dimension() + "），跨维度还没有支持",
                    Problem.Kind.UNREACHABLE, "到 " + archive.dimension() + " 再下达");
        }
        MachineBlueprint merged = MachinePatch.merge(archive.blueprint(), parsed);
        Optional<StepDecision> over = overLimit(merged);
        if (over.isPresent()) return over.get();
        WorldPosition at = new WorldPosition(archive.anchor().getX(), archive.anchor().getY(),
                archive.anchor().getZ(), archive.dimension());
        return new StepDecision.Run(new MachineBuildInput(false, merged, at, archive.name(), archive,
                permissions, "把补丁并进档案「" + archive.name() + "」"));
    }

    // 拆：认档案名，或物理结构 s#（拆跟在它上面的档案）；拆过再拆按没得拆说，蓝图保留着可以随时再建。
    private StepDecision decideRemove(StepContext step, ParamValues params) {
        if (params.has("blueprint") || params.has("design_id")) {
            return fail("拆除按档案来，不用给蓝图", Problem.Kind.INVALID_PARAMETER, "target 指档案名即可");
        }
        Optional<MachineArchive> archive;
        String called;
        if (step.goal().target() instanceof Target.Seen seen && seen.id().startsWith("s")) {
            called = seen.id() + " 上的机器档案";
            archive = vehicles.structureOf().apply(seen.id()).flatMap(archives::on);
        } else if (step.goal().target() instanceof Target.Landmark landmark) {
            called = "「" + landmark.name() + "」";
            archive = archives.find(landmark.name());
        } else {
            return fail("拆除要指档案名（target 的 landmark 写法）或物理结构 s#", Problem.Kind.INVALID_PARAMETER,
                    "先查世界记忆或 machine_inspect 确认名字");
        }
        if (archive.isEmpty()) {
            return fail("没有" + called + "这份机器档案", Problem.Kind.NOT_FOUND, "名字对上再拆；机器建档后才有档案可拆");
        }
        if (archive.get().removed()) {
            return fail(called + "已经是拆除状态", Problem.Kind.NOT_POSSIBLE_HERE,
                    "要重建就照它的蓝图再下一次 machine_build");
        }
        MachineArchive target = archive.get();
        if (target.onStructure()) {
            return onStructure(target, null, null, step.goal().permissions());
        }
        WorldPosition at = new WorldPosition(target.anchor().getX(), target.anchor().getY(),
                target.anchor().getZ(), target.dimension());
        Problem offWorld = worldCheck(at);
        if (offWorld != null) {
            return new StepDecision.Finish(TaskResult.failed(offWorld.headline(), offWorld));
        }
        return new StepDecision.Run(new MachineBuildInput(true, null, at, target.name(), target,
                step.goal().permissions(), "拆掉机器「" + target.name() + "」"));
    }

    // 指物理结构 s#：结构上已经跟着一份档案就把补丁并进去；没有就按局部坐标的原点新建一份记在结构上。
    private StepDecision onStructure(String seenId, MachineBlueprint parsed, ParamValues params, Permissions permissions) {
        Optional<String> structure = vehicles.structureOf().apply(seenId);
        if (structure.isEmpty()) {
            return fail("观察编号 " + seenId + " 指的结构已经不在了", Problem.Kind.TARGET_GONE, "重新 observe 再指");
        }
        Optional<MachineArchive> onIt = archives.on(structure.get());
        if (onIt.isPresent()) {
            if (params.has("name")) {
                return fail(seenId + " 上已经跟着档案「" + onIt.get().name() + "」，不用给 name", Problem.Kind.INVALID_PARAMETER,
                        "去掉 name，补丁照这份档案的锚点并进去");
            }
            return onStructure(onIt.get(), seenId, parsed, permissions);
        }
        Optional<StructureWorksites.Worksite> worksite = worksite(structure.get());
        if (worksite.isEmpty()) return noWorksite(seenId);
        StructureOrigin origin = StructureOrigin.of(worksite.get(), Optional.empty());
        String name = params.has("name") ? params.text("name")
                : !worksite.get().name().isBlank() ? worksite.get().name() : "载具@" + seenId;
        if (archives.find(name).isPresent()) {
            return fail("档案名「" + name + "」已经有一台机器在用", Problem.Kind.INVALID_PARAMETER, "换一个 name");
        }
        Optional<StepDecision> over = overLimit(parsed);
        if (over.isPresent()) return over.get();
        String dimension = services.world().playerSpot().map(MachineWorldView.Spot::dimension).orElse("");
        return new StepDecision.Run(new MachineBuildInput(false, parsed, at(origin.plot(), dimension), name, null, permissions,
                "在结构 " + seenId + " 上按机器蓝图施工（原点：" + origin.describe() + "）",
                new OnStructure(structure.get(), seenId, worksite.get(), origin)));
    }

    // 跟在结构上的档案：补丁照档案锚点并进去（局部坐标的原点就是它），拆整台时 parsed 为 null。结构这会儿看不到照实说。
    private StepDecision onStructure(MachineArchive archive, String seenId, MachineBlueprint parsed, Permissions permissions) {
        Optional<StructureWorksites.Worksite> worksite = worksite(archive.structure());
        if (worksite.isEmpty()) {
            return vehicles.worksites().isEmpty() ? noWorksite("档案「" + archive.name() + "」")
                    : fail("档案「" + archive.name() + "」跟在一个物理结构上，这会儿看不到那个结构（不在附近或已经拆光了）",
                            Problem.Kind.TARGET_GONE, "走到船跟前再下达；拆回后档案会跟回世界");
        }
        boolean remove = parsed == null;
        MachineBlueprint merged = remove ? null : MachinePatch.merge(archive.blueprint(), parsed);
        if (!remove) {
            Optional<StepDecision> over = overLimit(merged);
            if (over.isPresent()) return over.get();
        }
        StructureOrigin origin = StructureOrigin.of(worksite.get(), Optional.of(archive));
        return new StepDecision.Run(new MachineBuildInput(remove, merged, at(archive.anchor(), archive.dimension()),
                archive.name(), archive, permissions,
                (remove ? "拆掉结构上的机器「" : "把补丁并进结构上的档案「") + archive.name() + "」",
                new OnStructure(archive.structure(), seenId, worksite.get(), origin)));
    }

    private Optional<StructureWorksites.Worksite> worksite(String structureId) {
        return vehicles.worksite(structureId);
    }

    // 认不出结构上的工地：没装能在物理结构上施工的联动，或那个结构不在附近。
    private StepDecision noWorksite(String what) {
        return vehicles.worksites().isEmpty()
                ? fail("没有接上能在物理结构上施工的联动（要 Sable）", Problem.Kind.UNSUPPORTED, null)
                : fail(what + " 指的结构不在附近，看不到", Problem.Kind.TARGET_GONE, "走近重新 observe 再指");
    }

    private static WorldPosition at(BlockPos cell, String dimension) {
        return new WorldPosition(cell.getX(), cell.getY(), cell.getZ(), dimension);
    }

    /**
     * 整台机器（合并后的蓝图，含档案里已有的）里某种方块超过实例配置的上限时，在计划阶段报出来：
     * 链条输送机默认每台一个，免得机器上到处都是链条；近处用传动杆接得上的就别用链条。拆除不受限。
     */
    private Optional<StepDecision> overLimit(MachineBlueprint merged) {
        List<String> over = new ArrayList<>();
        services.blockLimits().forEach((block, limit) -> {
            long count = merged.cells().stream()
                    .filter(cell -> BuiltInRegistries.BLOCK.getKey(cell.state().getBlock()).toString().equals(block))
                    .count();
            if (count > limit) over.add(block + " 有 " + count + " 个，上限 " + limit);
        });
        if (over.isEmpty()) return Optional.empty();
        return Optional.of(fail("整台机器里方块个数超过实例配置的上限：" + String.join("；", over),
                Problem.Kind.INVALID_PARAMETER,
                "近处用传动杆、齿轮箱接；上限在 config/maicraft.json 的 machineBlockLimits 里，由所有者改"));
    }

    /** 角色所在维度与目标维度对不上、或角色不在世界里时的问题；同维度给 null。 */
    private Problem worldCheck(WorldPosition at) {
        if (services.world().playerSpot().isEmpty()) {
            return Problem.of(Problem.Kind.UNREACHABLE, "角色现在不在世界里，动不了工地", "先回到世界");
        }
        String here = services.world().playerSpot().get().dimension();
        if (!here.equals(at.dimension())) {
            return Problem.of(Problem.Kind.UNREACHABLE,
                    "目标在另一个维度（" + at.dimension() + "），跨维度施工还没有支持", null);
        }
        return null;
    }

    /** 档案名：显式给 name 优先，其次 target 为记过的地标名；均无时返回 null（不自动起默认坐标名、不落永久档案）。 */
    private String archiveName(ParamValues params, Target target) {
        if (params.has("name")) {
            return params.text("name").trim();
        }
        if (target instanceof Target.Landmark landmark) {
            return landmark.name().trim();
        }
        return null;
    }

    /** 设计编号里的图只有逐格清单，没有机器附加条目；按它建出来的机器档案也照实记。 */
    private MachineBlueprint cellsOnly(BuildingDesign design) {
        List<PlannedCell> cells = DesignCompiler.compile(design.drawing()).cells();
        return new MachineBlueprint(cells, List.of(), List.of(), List.of(), List.of());
    }

    // 没开工就收场：一句话结论只带结论句，展开的原因（比如转述下一层的失败）只在问题里留一份。
    private static StepDecision fail(String message, Problem.Kind kind, String suggestion) {
        Problem problem = Problem.of(kind, message, suggestion);
        return new StepDecision.Finish(TaskResult.failed(problem.headline(), problem));
    }

    @Override public void registerTasks(TaskFactories factories) {
        // 每次运行按这次任务的许可拼一份施工服务；施工引擎在玩家行为层，能力只递输入。
        factories.register(MachineBuildInput.class,
                input -> new MachineBuildTask(input, services, archives, memory, construction));
    }
}
