// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.machine;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;

import org.maiwithu.maicraft.ability.vehicle.api.VehicleControls;
import org.maiwithu.maicraft.ability.vehicle.spi.VehicleReader;
import org.maiwithu.maicraft.kernel.goal.StepDecision;
import org.maiwithu.maicraft.kernel.progress.ProgressTracker;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.ResultDetails;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.Next;
import org.maiwithu.maicraft.kernel.task.PhasedTask;
import org.maiwithu.maicraft.kernel.task.TaskInput;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 改一辆载具的操纵表（machine_configure 指结构的 s#）：settings 的键是输入（{@code 打字机:W}）、值是角色，
 * 或者键 forward 给车头朝结构自己的哪根水平轴。LLM 定的以它为准，试按不会盖掉；只写表，不碰方块。
 * 写完合上推出来的与试过的，查开这一类载具必需的角色缺哪个。
 */
final class VehicleControlsTask extends PhasedTask<VehicleControlsTask.Phase> {

    enum Phase { WRITE }

    /**
     * 改哪辆、改成什么。
     *
     * @param structureId 结构身份
     * @param seenId      指它的观察编号（说的时候用）
     * @param roles       输入 → 角色
     * @param forward     车头；不改为空串
     */
    record Input(String structureId, String seenId, Map<String, String> roles, String forward) implements TaskInput {
        Input {
            Objects.requireNonNull(structureId, "structureId");
            Objects.requireNonNull(seenId, "seenId");
            roles = Map.copyOf(roles);
            forward = forward == null ? "" : forward;
        }

        @Override public String describe() {
            return "改载具 " + seenId + " 的操纵表";
        }
    }

    /** 结果细节：改完的操纵表。 */
    record Details(VehicleControls.ControlMap controlMap) implements ResultDetails {}

    private final Input input;
    private final MachineVehicles vehicles;
    private VehicleControls.ControlMap controlMap;

    VehicleControlsTask(Input input, MachineVehicles vehicles) {
        super("改操纵表", Phase.WRITE, new ProgressTracker(100, 400));
        this.input = input;
        this.vehicles = vehicles;
    }

    /**
     * machine_configure 指 s# 时的决定：查结构还在不在、每项写得对不对（输入的值是角色之一，forward 是四根水平轴之一），
     * 都对就跑一次写表。
     */
    static StepDecision decide(String seenId, Map<String, String> settings, MachineVehicles vehicles) {
        Optional<String> structure = vehicles.structureOf().apply(seenId);
        if (structure.isEmpty()) {
            return new StepDecision.Finish(TaskResult.failed("指的结构不在了", Problem.of(Problem.Kind.TARGET_GONE,
                    "观察编号 " + seenId + " 指的结构已经不在了", "重新 observe 再指")));
        }
        Map<String, String> roles = new LinkedHashMap<>();
        String forward = "";
        for (Map.Entry<String, String> entry : settings.entrySet()) {
            String rawKey = entry.getKey().trim();
            String value = entry.getValue().trim().toLowerCase(Locale.ROOT);
            if (rawKey.equals("forward")) {
                if (!VehicleControls.AXES.contains(value)) {
                    return invalid("forward 写车头朝结构自己的哪根水平轴：" + String.join(" / ", VehicleControls.AXES));
                }
                forward = value;
            } else if (isThrottleShorthand(rawKey)) {
                if (!VehicleControls.ROLES.contains(value)) {
                    return invalid("「" + rawKey + "」的角色写这些之一：" + String.join(" / ", VehicleControls.ROLES));
                }
                Optional<VehicleReader.View> view = vehicles.read(structure.get());
                if (view.isEmpty()) {
                    return invalid("读不到这辆载具（可能离得太远），没法按简写「" + rawKey + "」确定油门拉杆");
                }
                List<String> throttles = throttleControls(view);
                if (throttles.isEmpty()) {
                    return invalid("这辆载具上没有油门拉杆，不能把「" + rawKey + "」写进操纵表");
                }
                if (throttles.size() > 1) {
                    return invalid("这辆载具上有 " + throttles.size() + " 台油门拉杆，请用规范名写明哪一台："
                            + String.join("、", throttles));
                }
                roles.put(throttles.getFirst(), value);
            } else if (wheelShorthandSide(rawKey) != null) {
                if (!VehicleControls.ROLES.contains(value)) {
                    return invalid("「" + rawKey + "」的角色写这些之一：" + String.join(" / ", VehicleControls.ROLES));
                }
                String side = wheelShorthandSide(rawKey);
                Optional<VehicleReader.View> view = vehicles.read(structure.get());
                if (view.isEmpty()) {
                    return invalid("读不到这辆载具（可能离得太远），没法按简写「" + rawKey + "」确定舵轮");
                }
                List<String> matched = wheelControls(view, side);
                if (matched.isEmpty()) {
                    return invalid("这辆载具上没有舵轮，不能把「" + rawKey + "」写进操纵表");
                }
                if (matched.size() > 1) {
                    return invalid("这辆载具上有 " + matched.size() + " 台舵轮，请用规范名写明哪一台："
                            + String.join("、", matched));
                }
                roles.put(matched.getFirst(), value);
            } else if (rawKey.contains(":") || rawKey.contains("：")) {
                if (!VehicleControls.ROLES.contains(value)) {
                    return invalid("「" + rawKey + "」的角色写这些之一：" + String.join(" / ", VehicleControls.ROLES));
                }
                roles.put(normalizeControlKey(rawKey), value);
            } else {
                return invalid("改载具的操纵表时，键写输入（例如 打字机:W、油门:0,1,-2、舵轮:0,1,-2:左 或单台简写 油门/舵轮:左，取自 machine_inspect 的 controls）或 forward，"
                        + "收到「" + entry.getKey() + "」");
            }
        }
        return new StepDecision.Run(new Input(structure.get(), seenId, roles, forward));
    }

    /** 这一项是写操纵表的：键是输入（打字机:W、油门:0,1,-2、舵轮:0,1,-2:左、单台简写 油门/舵轮:左，冒号全角半角都行）或 forward。 */
    static boolean controlsKey(String key) {
        String trimmed = key.trim();
        return trimmed.equals("forward") || trimmed.contains(":") || trimmed.contains("：")
                || isThrottleShorthand(trimmed);
    }

    // 单台油门拉杆的简写形式。
    private static boolean isThrottleShorthand(String key) {
        String lower = key.trim().toLowerCase(Locale.ROOT);
        return lower.equals("油门") || lower.equals("油门拉杆") || lower.equals("throttle");
    }

    // 单台舵轮的简写形式（舵轮:左 / 舵轮:右 / wheel:left / steering_wheel:right）：命中返回 "左" 或 "右"，否则 null。
    private static String wheelShorthandSide(String key) {
        int first = firstColon(key);
        if (first < 0) return null;
        String prefix = key.substring(0, first).trim().toLowerCase(Locale.ROOT);
        if (!isWheelPrefix(prefix)) return null;
        String rest = key.substring(first + 1).trim();
        if (firstColon(rest) >= 0) return null;
        return normalizeWheelSide(rest);
    }

    // 读载具当前指定方向（左/右）的舵轮规范名列表（形如 舵轮:x,y,z:左）。
    private static List<String> wheelControls(Optional<VehicleReader.View> view, String side) {
        String suffix = ":" + side;
        return view.map(found -> found.controls().stream()
                .map(VehicleReader.Input::control)
                .filter(name -> name.startsWith("舵轮:") && name.endsWith(suffix))
                .toList()).orElse(List.of());
    }

    // 读载具当前的油门拉杆规范名列表（形如 油门:x,y,z）。
    private static List<String> throttleControls(Optional<VehicleReader.View> view) {
        return view.map(found -> found.controls().stream()
                .map(VehicleReader.Input::control)
                .filter(name -> name.startsWith("油门:"))
                .toList()).orElse(List.of());
    }

    // 油门拉杆与舵轮带坐标写法统一成规范名（去掉多余空格与全角冒号/逗号）；别的输入（如 打字机:W）原样保留。
    private static String normalizeControlKey(String rawKey) {
        int colon = firstColon(rawKey);
        if (colon < 0) return rawKey;
        String prefix = rawKey.substring(0, colon).trim().toLowerCase(Locale.ROOT);
        String rest = rawKey.substring(colon + 1).trim();
        if (prefix.equals("油门") || prefix.equals("油门拉杆") || prefix.equals("throttle")) {
            String[] parts = rest.split("[,，]");
            if (parts.length != 3) return rawKey;
            return "油门:" + parts[0].trim() + "," + parts[1].trim() + "," + parts[2].trim();
        }
        if (isWheelPrefix(prefix)) {
            int second = firstColon(rest);
            if (second < 0) return rawKey;
            String[] parts = rest.substring(0, second).trim().split("[,，]");
            String side = normalizeWheelSide(rest.substring(second + 1).trim());
            if (parts.length != 3 || side == null) return rawKey;
            return "舵轮:" + parts[0].trim() + "," + parts[1].trim() + "," + parts[2].trim() + ":" + side;
        }
        return rawKey;
    }

    private static boolean isWheelPrefix(String prefix) {
        return prefix.equals("舵轮") || prefix.equals("steering_wheel") || prefix.equals("wheel");
    }

    private static String normalizeWheelSide(String raw) {
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        return switch (lower) {
            case "左", "left" -> "左";
            case "右", "right" -> "右";
            default -> null;
        };
    }

    private static int firstColon(String text) {
        int half = text.indexOf(':');
        int full = text.indexOf('：');
        if (half < 0) return full;
        if (full < 0) return half;
        return Math.min(half, full);
    }

    private static StepDecision invalid(String why) {
        return new StepDecision.Finish(TaskResult.failed("操纵表写法不对", Problem.of(Problem.Kind.INVALID_PARAMETER, why,
                null)));
    }

    @Override protected Action enter(Phase phase) {
        return null;
    }

    // 写表 → 读回合并 → 交代改了什么、还缺什么；存不住照实说。
    @Override protected Next<Phase> tick(Phase phase, TickContext context) {
        if (!vehicles.controls().assign(input.structureId(), input.roles(), input.forward())) {
            return Next.fail(Problem.of(Problem.Kind.INTERNAL_ERROR, "操纵表没存住（这个世界的文档库写不进去）"));
        }
        Optional<VehicleReader.View> view = vehicles.read(input.structureId());
        controlMap = VehicleControls.merge(view.map(VehicleReader.View::kind).orElse("unknown"),
                view.map(VehicleReader.View::controls).orElse(List.of()), vehicles.controls().stored(input.structureId()));
        String changed = input.roles().entrySet().stream().map(entry -> entry.getKey() + " " + entry.getValue())
                .collect(Collectors.joining("、"));
        String head = input.forward().isEmpty() ? "" : (changed.isEmpty() ? "" : "，") + "车头 " + input.forward();
        return Next.done(TaskResult.done("操纵表改好了：" + changed + head
                + (controlMap.missing().isEmpty() ? "；开它要的角色都齐了" : "；还缺：" + String.join("、", controlMap.missing()))));
    }

    @Override protected ResultDetails details() {
        return controlMap == null ? ResultDetails.NONE : new Details(controlMap);
    }

    @Override protected String describePhase(Phase value) {
        return "写操纵表";
    }
}
