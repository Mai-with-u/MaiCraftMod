// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.vehicle;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import org.maiwithu.maicraft.ability.vehicle.api.VehicleControls;
import org.maiwithu.maicraft.ability.vehicle.spi.FlightStabilizers;
import org.maiwithu.maicraft.ability.vehicle.spi.VehicleDriver;
import org.maiwithu.maicraft.ability.vehicle.spi.VehicleReader;
import org.maiwithu.maicraft.kernel.progress.ProgressTracker;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.ResultDetails;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.Next;
import org.maiwithu.maicraft.kernel.task.PhasedTask;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 驾驶一次：问各联动的驾驶办法谁开得了这辆 → 交给它坐下、接管、试按或开过去、松开 → 照它的经过结算。
 * 试按：按每条的效果认出角色记进操纵表（试过的；LLM 定过的那条不动），车头没定时按动力那一条定；
 * 按了、松开了就算做完，载具动成什么样写进结果由 LLM 看。
 * 开到某处：开到没有、停稳没有分开写——开到了没停稳照样算做完、写明"没停稳"，交给 LLM 看；
 * 飞控、开车自己做不下去（升力不够离不了地、卡住了）、中途断开、掉下座位、结构不见才失败。
 * 失败时已经发生的经过照样写进细节；试按失败时不记进操纵表。
 */
final class VehicleDriveTask extends PhasedTask<VehicleDriveTask.Phase> {

    enum Phase { FIND, RUN }

    private final VehicleDriveInput input;
    private final List<VehicleDriver> drivers;
    private final List<VehicleReader> readers;
    private final VehicleControls controls;
    private final List<FlightStabilizers> stabilizers;
    private VehicleDriver.Run run;
    private VehicleControls.ControlMap controlMap;

    VehicleDriveTask(VehicleDriveInput input, List<VehicleDriver> drivers, List<VehicleReader> readers,
            VehicleControls controls) {
        this(input, drivers, readers, controls, List.of());
    }

    VehicleDriveTask(VehicleDriveInput input, List<VehicleDriver> drivers, List<VehicleReader> readers,
            VehicleControls controls, List<FlightStabilizers> stabilizers) {
        super(input.test() != null ? "试按载具" : "开载具", Phase.FIND,
                new ProgressTracker(20L * 60, input.test() != null ? 20L * 60 * 5 : 20L * 60 * 12));
        this.input = input;
        this.drivers = List.copyOf(drivers);
        this.readers = List.copyOf(readers);
        this.controls = controls;
        this.stabilizers = List.copyOf(stabilizers);
    }

    @Override protected Action enter(Phase phase) {
        return phase == Phase.RUN ? run : null;
    }

    @Override protected Next<Phase> tick(Phase phase, TickContext context) {
        return switch (phase) {
            case FIND -> find();
            case RUN -> runActionThen(context, this::settle);
        };
    }

    // 问各联动谁开得了这辆：第一个答得上的来做；都答不上如实说上面没有认得的控制件。
    private Next<Phase> find() {
        for (VehicleDriver driver : drivers) {
            Optional<VehicleDriver.Run> started = input.test() != null ? driver.test(input.test()) : driver.drive(input.drive());
            if (started.isPresent()) {
                run = started.get();
                return Next.go(Phase.RUN, "去驾驶座接管控制件");
            }
        }
        return Next.fail(Problem.of(Problem.Kind.NOT_FOUND, "这辆载具上没有认得的控制件（无线红石打字机、油门拉杆、舵轮、讲台遥控器或遥控器）",
                "observe(detail) 看结构的 controls；控制件需装在结构上，或随身带着绑定本船频率的遥控器"));
    }

    // 结算：开到某处写开到没有、停稳没有；试按写按了几条、每条的反应，认出的角色记进操纵表。
    private Next<Phase> settle() {
        VehicleDriver.Report report = run.report();
        if (report == null) return Next.fail(Problem.of(Problem.Kind.INTERNAL_ERROR, "驾驶做完了却没有交代经过"));
        if (report.drove() != null) return Next.done(TaskResult.done(drove(report) + learn(report)));
        String recorded = record(report);
        long pressed = report.tried().stream().filter(VehicleDriver.Tried::pressed).count();
        String each = report.tried().stream()
                .map(tried -> tried.control() + (tried.pressed() ? " → " + tried.response() : "：没按，" + tried.note()))
                .collect(Collectors.joining("；"));
        String ending = (report.released() ? "键都松开了" : "有键没确认松开")
                + (report.disconnected() ? "，控制件已交还" : "，控制件还没交还");
        return Next.done(TaskResult.done("试按了 " + pressed + "/" + report.tried().size() + " 条：" + each + "。" + ending
                + recorded));
    }

    // 开到某处的一句话：开到没有、停稳没有、键松开没有、交还没有分开说。
    private static String drove(VehicleDriver.Report report) {
        VehicleDriver.Drove drove = report.drove();
        String where = drove.arrived() ? "开到了（离目的地 " + drove.distanceLeft() + " 格）"
                : "没开到，停在离目的地 " + drove.distanceLeft() + " 格的地方";
        String still = drove.parked() ? "停稳了" : "没停稳（停稳确认只连着满足了 " + drove.parkedSamples() + " 个样本）";
        String ending = (report.released() ? "键都松开了" : "有键没确认松开")
                + (report.disconnected() ? "，控制件已交还" : "，控制件还没交还");
        return where + "，" + still + "；一路挪了 " + drove.traveled() + " 格，最大倾斜 " + drove.maxTilt() + "°。" + ending
                + (report.note().isBlank() ? "" : "。" + report.note());
    }

    // 固定翼的舵飞着看出接反了：推出来、试过的那行改成试过（飞着看出来的），LLM 定的那行不改，照实说要不要改由 LLM 定。
    private String learn(VehicleDriver.Report report) {
        if (report.flown().isEmpty() || report.structureId().isEmpty()) return "";
        VehicleControls.Stored stored = controls.stored(report.structureId());
        List<VehicleControls.Entry> entries = new ArrayList<>();
        List<String> kept = new ArrayList<>();
        report.flown().forEach((control, role) -> {
            boolean assigned = stored.entries().stream().anyMatch(entry -> entry.control().equals(control)
                    && entry.source().equals(VehicleControls.ASSIGNED));
            if (assigned) kept.add(control + " 实际是 " + role);
            else entries.add(new VehicleControls.Entry(control, role, VehicleControls.TESTED, "飞着看出来的"));
        });
        boolean saved = entries.isEmpty() || controls.tested(report.structureId(), entries, "");
        String recorded = entries.isEmpty() ? "" : "。操纵表改记：" + entries.stream()
                .map(entry -> entry.control() + " " + entry.role()).collect(Collectors.joining("、")) + (saved ? "" : "（没存住）");
        return recorded + (kept.isEmpty() ? "" : "。LLM 定的没改：" + String.join("、", kept)
                + "，要改用 machine_configure");
    }

    // 每条按过的认出角色，记进操纵表（试过的）；车头没定时按认成动力的那一条定。读不到种类按飞艇的叫法记偏航。
    // 固定翼停在地上按舵键看不出动：没有气流舵面转了机身不动，不记成 none，留着推出来的那行，提示照接线定。
    private String record(VehicleDriver.Report report) {
        if (report.structureId().isEmpty()) return "";
        Set<String> extraFrequencies = DrivePlan.proxyFrequencies(stabilizers, report.structureId());
        Optional<VehicleReader.View> view = readers.stream()
                .map(reader -> reader.read(report.structureId(), extraFrequencies))
                .flatMap(Optional::stream).findFirst();
        String kind = view.map(VehicleReader.View::kind).orElse("unknown");
        String forward = controls.stored(report.structureId()).forward();
        String found = "";
        List<VehicleControls.Entry> entries = new ArrayList<>();
        List<String> rudders = new ArrayList<>();
        for (VehicleDriver.Tried tried : report.tried()) {
            if (!tried.pressed() || tried.effect() == null) continue;
            if (kind.equals("plane") && TestedRoles.motionless(tried.effect())) {
                rudders.add(tried.control());
                continue;
            }
            TestedRoles.Finding finding = TestedRoles.of(tried.effect(), kind, forward);
            if (!finding.forward().isEmpty()) {
                forward = finding.forward();
                found = finding.forward();
            }
            entries.add(new VehicleControls.Entry(tried.control(), finding.role(), VehicleControls.TESTED, finding.note()));
        }
        String still = rudders.isEmpty() ? "" : "。" + String.join("、", rudders)
                + " 没记：固定翼的舵要有速度才起作用，停在地上试不出，照接线用 machine_configure 定 pitch_up、pitch_down、yaw_*、roll_*";
        if (entries.isEmpty()) return still;
        boolean saved = controls.tested(report.structureId(), entries, found);
        controlMap = VehicleControls.merge(kind, view.map(VehicleReader.View::controls).orElse(List.of()),
                controls.stored(report.structureId()));
        String roles = entries.stream().map(entry -> entry.control() + " " + entry.role()).collect(Collectors.joining("、"));
        return "。操纵表记下：" + roles + (found.isEmpty() ? "" : "，车头 " + found) + (saved ? "" : "（没存住）")
                + (controlMap.missing().isEmpty() ? "" : "；还缺：" + String.join("、", controlMap.missing())) + still;
    }

    @Override protected ResultDetails details() {
        VehicleDriver.Report report = run == null ? null : run.report();
        return report == null ? ResultDetails.NONE : VehicleDriveDetails.of(report, controlMap);
    }

    @Override protected String describePhase(Phase value) {
        return value == Phase.FIND ? "找控制件" : input.test() != null ? "试按" : "开过去";
    }
}
