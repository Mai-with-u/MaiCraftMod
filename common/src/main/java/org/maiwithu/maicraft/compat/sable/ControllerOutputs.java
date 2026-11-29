// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.sable;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import net.minecraft.core.BlockPos;

/**
 * 把连续驾驶需求调成机械动力讲台遥控器与手持遥控器的开关按键集合（纯状态累加器）。
 * 采用与无线红石打字机相同的 4 刻一组调法：满量按住、零松开、中间按组累计，避免每刻抖动切换。
 * 同一辆载具可同时使用讲台遥控器、手持遥控器、无线红石打字机、油门拉杆与舵轮。
 */
final class ControllerOutputs {

    /** 一组几刻（与无线红石打字机保持一致）。 */
    static final int GROUP = KeyMixer.GROUP;

    /**
     * 某一刻应当保持按下的讲台按键与手持遥控器按键快照。
     *
     * @param lecterns 讲台地块坐标 → 本刻应按住的按钮序号集合（0..5）
     * @param remote   手持遥控器本刻应按住的按钮序号集合（0..5）
     */
    record Frame(Map<BlockPos, Set<Integer>> lecterns, Set<Integer> remote) {

        static final Frame EMPTY = new Frame(Map.of(), Set.of());

        Frame {
            Map<BlockPos, Set<Integer>> copy = new LinkedHashMap<>();
            lecterns.forEach((pos, buttons) -> copy.put(pos, Set.copyOf(buttons)));
            lecterns = Map.copyOf(copy);
            remote = Set.copyOf(remote);
        }

        boolean isEmpty() {
            return lecterns.isEmpty() && remote.isEmpty();
        }
    }

    /**
     * 从操纵表或稳定器方向表中解析出的讲台与手持遥控器角色映射。
     *
     * @param bindings   角色（或机体方向） → 讲台/手持遥控器按键绑定
     * @param lecterns   本轮涉及到的讲台地块坐标集合（保序去重）
     * @param usesRemote 本轮是否涉及手持遥控器
     * @param problem    解析失败时的首个错误原因；全部有效为 null
     */
    record Parsed(Map<String, ControllerControls.Binding> bindings, Set<BlockPos> lecterns,
                  boolean usesRemote, String problem) {

        Parsed {
            bindings = Map.copyOf(bindings);
            lecterns = Set.copyOf(lecterns);
        }
    }

    private final Map<String, ControllerControls.Binding> bindings;
    private final Map<String, Double> owed = new HashMap<>();
    private final Map<String, Long> group = new HashMap<>();
    private final Map<String, Boolean> down = new HashMap<>();

    ControllerOutputs(Map<String, ControllerControls.Binding> bindings) {
        this.bindings = Map.copyOf(bindings);
    }

    /** 从角色/方向映射中抽出讲台与手持遥控器绑定，并对指向多台不同讲台的情况提前拦下（Create 服务端同刻限接管一台）。 */
    static Parsed parse(Map<String, String> roles, BlockPos origin, List<BlockPos> allLecterns) {
        Map<String, ControllerControls.Binding> found = new LinkedHashMap<>();
        Set<BlockPos> lecterns = new LinkedHashSet<>();
        boolean remote = false;
        String problem = null;
        for (Map.Entry<String, String> entry : roles.entrySet()) {
            if (!ControllerControls.addressed(entry.getValue())) continue;
            ControllerControls.Resolution resolved = ControllerControls.resolve(entry.getValue(), origin, allLecterns);
            if (!resolved.matched()) {
                if (problem == null) problem = entry.getKey() + "（" + entry.getValue() + "）：" + resolved.problem();
                continue;
            }
            ControllerControls.Binding binding = resolved.toBinding();
            found.put(entry.getKey(), binding);
            if (binding.isLectern()) lecterns.add(binding.lectern());
            else remote = true;
        }
        if (problem == null && lecterns.size() > 1) {
            problem = "同一时刻只能接管一台讲台遥控器，但当前映射同时指向了 " + lecterns.size() + " 台讲台";
        }
        return new Parsed(found, lecterns, remote, problem);
    }

    boolean isEmpty() {
        return bindings.isEmpty();
    }

    boolean has(String role) {
        return bindings.containsKey(role);
    }

    /** 飞艇/车/船连续驾驶命令转本刻按住的讲台与手持遥控器按键。 */
    Frame tick(long tick, PilotCommand command, boolean car) {
        if (bindings.isEmpty()) return Frame.EMPTY;
        Map<String, Double> demands = new LinkedHashMap<>();
        demands.put("power", Math.max(0, command.power()));
        demands.put("reverse", Math.max(0, -command.power()));
        demands.put("lift", command.lift());
        demands.put("brake", command.brake() ? 1.0 : 0.0);
        demands.put(car ? "steer_right" : "yaw_right", Math.max(0, command.turn()));
        demands.put(car ? "steer_left" : "yaw_left", Math.max(0, -command.turn()));
        return tick(tick, demands);
    }

    /** 按角色或机体方向（+x/-x/+z/-z）的需求占比（0～1）算出本刻应当按住的讲台与手持遥控器按键。 */
    Frame tick(long tick, Map<String, Double> demands) {
        if (bindings.isEmpty()) return Frame.EMPTY;
        Map<BlockPos, Set<Integer>> lecterns = new LinkedHashMap<>();
        Set<Integer> remote = new LinkedHashSet<>();
        for (Map.Entry<String, ControllerControls.Binding> entry : bindings.entrySet()) {
            if (!shouldPress(tick, entry.getKey(), demands.getOrDefault(entry.getKey(), 0.0))) continue;
            ControllerControls.Binding binding = entry.getValue();
            if (binding.isLectern()) {
                lecterns.computeIfAbsent(binding.lectern(), ignored -> new LinkedHashSet<>()).add(binding.button());
            } else {
                remote.add(binding.button());
            }
        }
        return new Frame(lecterns, remote);
    }

    /** 清空 4 刻累加器（收尾、暂停或重启阶段时调用，避免残留半拍脉冲）。 */
    void reset() {
        owed.clear();
        group.clear();
        down.clear();
    }

    // 4 刻一组调法：与 KeyMixer 完全一致——零清累计、满量按住、中间按组攒满按下一组。
    private boolean shouldPress(long tick, String role, double demand) {
        if (demand <= 0) {
            owed.remove(role);
            group.remove(role);
            down.remove(role);
            return false;
        }
        if (demand >= 1) {
            owed.put(role, 0.5);
            group.put(role, tick / GROUP);
            down.put(role, true);
            return true;
        }
        long now = tick / GROUP;
        if (group.containsKey(role) && group.get(role) == now) {
            return down.getOrDefault(role, false);
        }
        group.put(role, now);
        double sum = owed.getOrDefault(role, 0.0) + demand;
        boolean press = sum >= 1 - 1e-9;
        down.put(role, press);
        if (press) sum -= 1;
        owed.put(role, sum);
        return press;
    }
}
