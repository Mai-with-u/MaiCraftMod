// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.machine;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import org.maiwithu.maicraft.ability.machine.spi.StructureWorksites;
import org.maiwithu.maicraft.game.ModIdentity;
import org.maiwithu.maicraft.kernel.ability.AbilityModule;
import org.maiwithu.maicraft.kernel.ability.AbilityDoc;
import org.maiwithu.maicraft.kernel.ability.AbilitySpec;
import org.maiwithu.maicraft.kernel.ability.ExecutionMode;
import org.maiwithu.maicraft.kernel.ability.Listing;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.goal.StepContext;
import org.maiwithu.maicraft.kernel.goal.StepDecision;
import org.maiwithu.maicraft.kernel.goal.Target;
import org.maiwithu.maicraft.kernel.goal.TargetKind;
import org.maiwithu.maicraft.kernel.param.ParamSpec;
import org.maiwithu.maicraft.kernel.param.ParamSpecs;
import org.maiwithu.maicraft.kernel.param.ParamType;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.TaskFactories;

/**
 * 改机器设置的能力：改一台机器的设置项——侧面配置、过滤规则、样板这一类。
 *
 * <p>设置项有哪些、值怎么写，由登记了的机器类型自报（lookup 里按已装的模组列出）；
 * 这里的参数只是把"要改成什么"带进游戏。认不出的机器以不支持结束，不猜它有什么设置。
 *
 * <p>target 给物理结构 s#：settings 写操纵表（打字机:W 的角色、forward）就改操纵表；写机器的设置项（key.W 这类）
 * 就改船上认这些设置项的机器（无线红石打字机），几台时改离角色最近的那台。两种不混在一次里。
 */
final class MachineConfigureModule implements AbilityModule {

    private final MachineServices services;
    private final MachineVehicles vehicles;
    private final MachineArchives archives;
    private final AbilitySpec spec = new AbilitySpec(
            ModIdentity.MOD_ID + ":machine_configure",
            "改一台机器的设置：侧面、过滤、模式、样板（按已装模组的机器类型）",
            AbilityDoc.forAbility("machine_configure"),
            ParamSpecs.of(
                    ParamSpec.of("settings", ParamType.JSON_OBJECT)
                            .doc("要改成什么：键是这台机器认的设置项，值写字符串，"
                                    + "例如 {\"side.north\": \"output:items\"}；能设哪些项先 lookup 查这台机器").build(),
                    ParamSpec.of("item", ParamType.ITEM_OR_TAG)
                            .doc("改身上物品自己的设置（过滤器写规则、剪贴板）时写物品 ID，这时不看 target").build(),
                    ParamSpec.of("inventory_slot", ParamType.INTEGER).range(0, 40)
                            .doc("配 item：身上有几件时改第几格那件（0~35，副手 40）；不给改第一件").build(),
                    ParamSpec.of("entries", ParamType.JSON_ARRAY)
                            .doc("配 item=create:clipboard：剪贴板的整份条目清单，每项 text 必填、checked / amount / icon 可选，"
                                    + "写成之后剪贴板内容就是这一份").build(),
                    ParamSpec.of("entry", ParamType.INTEGER).range(1, 999)
                            .doc("配 item=create:clipboard：第几条（从 1 起，全份顺序数，页与页连着数）；要配 checked").build(),
                    ParamSpec.of("checked", ParamType.BOOLEAN)
                            .doc("配 entry：true 勾上这条、false 取消").build(),
                    ParamSpec.of("operation", ParamType.CHOICE).choices("clear", "clear_checked")
                            .doc("配 item=create:clipboard 的清理：clear 清空整份回到空白，clear_checked 删掉所有已勾条目（没勾的留着）").build()),
            Set.of(TargetKind.HERE, TargetKind.SEEN, TargetKind.LANDMARK, TargetKind.POSITION),
            ExecutionMode.CONTROLS_PLAYER,
            Set.of(),
            List.of(),
            Listing.LISTED);

    MachineConfigureModule(MachineServices services, MachineVehicles vehicles, MachineArchives archives) {
        this.services = services;
        this.vehicles = vehicles;
        this.archives = archives;
    }

    @Override public AbilitySpec spec() {
        return spec;
    }

    // 设置正文的形状在这里一次核完：必须是对象、每项的值要能当成一个字符串；键认不认得到现场问机器。
    @Override public StepDecision decide(StepContext step) {
        JsonObject raw = step.goal().params().has("settings")
                ? step.goal().params().json("settings").getAsJsonObject()
                : new JsonObject();
        Map<String, String> settings = new LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> entry : raw.entrySet()) {
            JsonElement value = entry.getValue();
            if (!value.isJsonPrimitive()) {
                return new StepDecision.Finish(TaskResult.builder(TaskResult.Status.FAILED, "设置写法不对")
                        .problem(Problem.of(Problem.Kind.INVALID_PARAMETER,
                                "设置「" + entry.getKey() + "」的值要写字符串，现在给的是别的形状",
                                "值统一写成字符串；具体的写法在 lookup 的机器说明里")).build());
            }
            settings.put(entry.getKey(), value.getAsString());
        }
        // 条目类参数（剪贴板的 entries / entry+checked / operation）与 settings 一次只写一种，
        // 只对身上那只剪贴板有意义：指机器或载具时直接说明，不往机器设置里混。
        boolean entryParams = step.goal().params().has("entries") || step.goal().params().has("entry")
                || step.goal().params().has("checked") || step.goal().params().has("operation");
        if (!settings.isEmpty() && entryParams) {
            return invalid("settings 和剪贴板的条目参数（entries、entry+checked、operation）分两次下，一次只写一种");
        }
        if (entryParams) {
            if (!step.goal().params().has("item")) {
                return invalid("entries、entry+checked、operation 这些条目参数只对身上的物品（剪贴板）有用，要配 item");
            }
            Optional<String> bad = foldEntryParams(step, settings);
            if (bad.isPresent()) return invalid(bad.get());
        }
        if (settings.isEmpty()) {
            return new StepDecision.Finish(TaskResult.builder(TaskResult.Status.FAILED, "设置写法不对")
                    .problem(Problem.of(Problem.Kind.INVALID_PARAMETER,
                            "settings 要是至少一项的对象（例如 {\"side.north\": \"output:items\"}），"
                                    + "或对剪贴板给 entries / entry+checked / operation")).build());
        }
        // 指结构的观察编号 s#：写操纵表（每个输入的角色、车头朝哪）就只写表；写机器的设置项就改船上认它的那台机器。
        if (step.goal().target() instanceof Target.Seen seen && seen.id().startsWith("s")) {
            long controls = settings.keySet().stream().filter(VehicleControlsTask::controlsKey).count();
            if (controls == settings.size()) return VehicleControlsTask.decide(seen.id(), settings, vehicles);
            if (controls > 0) {
                return invalid("操纵表（打字机:W、油门:0,1,-2、舵轮:0,1,-2:左 这类输入、forward）和船上机器的设置（key.W、signal、angle、angle_limit 这类）分两次下");
            }
            return onStructure(seen.id(), settings, step.goal().permissions());
        }
        // 指列车的一节车厢 e#、写的是 schedule.*：给这趟车定时刻表，交给坐在操纵台座位上的列车长。
        if (step.goal().target() instanceof Target.Seen seen && seen.id().startsWith("e")
                && settings.keySet().stream().anyMatch(key -> key.startsWith("schedule."))) {
            return TrainScheduleTask.decide(seen.id(), settings, vehicles, step.goal().permissions());
        }
        // 给了 item：改身上那件物品自己的设置（过滤器写规则、剪贴板），不碰 target 指的方块。
        if (step.goal().params().has("item")) {
            Integer slot = step.goal().params().has("inventory_slot")
                    ? (int) step.goal().params().integer("inventory_slot") : null;
            return new StepDecision.Run(new ItemSettingsTask.Input(step.goal().params().text("item").toLowerCase(Locale.ROOT),
                    slot, settings, step.goal().permissions()));
        }
        return new StepDecision.Run(new MachineConfigureInput(step.goal().target(), settings,
                step.goal().permissions()));
    }

    /**
     * 条目类参数折成身上物品认的设置项（剪贴板）：entries 是整份条目清单、entry 配 checked 是勾第几条、
     * operation 是清理。折成设置项后读回核对与普通设置同一套；形状不对给出能看懂的原因。
     */
    private Optional<String> foldEntryParams(StepContext step, Map<String, String> into) {
        if (step.goal().params().has("entries")) {
            JsonElement entries = step.goal().params().json("entries");
            if (!entries.isJsonArray()) return Optional.of("entries 要是 JSON 数组，每项一个对象（带 text）");
            into.put("entries", entries.toString());
        }
        boolean hasEntry = step.goal().params().has("entry");
        boolean hasChecked = step.goal().params().has("checked");
        if (hasEntry != hasChecked) {
            return Optional.of(hasEntry ? "entry 要配 checked：勾上还是取消这条"
                    : "checked 要配 entry：要动的是第几条");
        }
        if (hasEntry) {
            long index = step.goal().params().integer("entry");
            boolean checked = step.goal().params().bool("checked");
            into.put("entry." + index, checked ? "checked" : "unchecked");
        }
        if (step.goal().params().has("operation")) {
            String operation = step.goal().params().text("operation");
            if (!operation.equals("clear") && !operation.equals("clear_checked")) {
                return Optional.of("operation 只认 clear（清空整份）或 clear_checked（清除已勾条目）");
            }
            into.put("operation", operation);
        }
        return Optional.empty();
    }

    // 改船上机器的设置：认得出结构上的工地才改得了；局部坐标原点和看载具时同一套，结果按它写是哪一台。
    private StepDecision onStructure(String seenId, Map<String, String> settings, Permissions permissions) {
        Optional<String> structure = vehicles.structureOf().apply(seenId);
        if (structure.isEmpty()) {
            return new StepDecision.Finish(TaskResult.failed("指的结构不在了", Problem.of(Problem.Kind.TARGET_GONE,
                    "观察编号 " + seenId + " 指的结构已经不在了", "重新 observe 再指")));
        }
        Optional<StructureWorksites.Worksite> worksite = vehicles.worksite(structure.get());
        if (worksite.isEmpty()) {
            Problem problem = vehicles.worksites().isEmpty()
                    ? Problem.of(Problem.Kind.UNSUPPORTED, "没有接上能在物理结构上动手的联动（要 Sable）")
                    : Problem.of(Problem.Kind.TARGET_GONE, seenId + " 指的结构不在附近，看不到", "走近重新 observe 再指");
            return new StepDecision.Finish(TaskResult.failed(problem.headline(), problem));
        }
        StructureOrigin origin = StructureOrigin.of(worksite.get(), archives.on(structure.get()));
        return new StepDecision.Run(new MachineConfigureInput(new Target.Seen(seenId), settings, permissions,
                new OnStructure(structure.get(), seenId, worksite.get(), origin)));
    }

    private static StepDecision invalid(String why) {
        return new StepDecision.Finish(TaskResult.builder(TaskResult.Status.FAILED, "设置写法不对")
                .problem(Problem.of(Problem.Kind.INVALID_PARAMETER, why)).build());
    }

    @Override public void registerTasks(TaskFactories factories) {
        factories.register(MachineConfigureInput.class, input -> new MachineConfigureTask(input, services));
        // 身上物品的设置：看（machine_inspect 给 item）与改共用一个任务。
        factories.register(ItemSettingsTask.Input.class, input -> new ItemSettingsTask(input, services));
        factories.register(VehicleControlsTask.Input.class, input -> new VehicleControlsTask(input, vehicles));
        factories.register(TrainScheduleTask.Input.class, input -> new TrainScheduleTask(input, vehicles.schedulers()));
    }
}
