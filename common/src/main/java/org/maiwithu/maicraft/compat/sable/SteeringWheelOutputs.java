// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.sable;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;

/**
 * 把飞控或驾驶输出的连续转向需求（0～1）合成舵轮的目标角度并按台节流（纯函数状态机）。
 * 同一台舵轮的左、右两路需求分别向负、正打舵方向叠加，再结合该舵轮的朝向（朝东/朝南符号反转）与最大角度上限
 * 换算成原生目标角度；角度变化满足死区与节流间隔（至少 2 刻、变化至少 1°）时才发包更新，
 * 目标回到中立 0° 时不受节流限制、立即回正。
 */
final class SteeringWheelOutputs {

    /** 不超过这个死区一律回正到 0°。 */
    static final double DEADZONE = 1e-3;
    /** 非零调角最小间隔（刻），避免每刻微抖刷包。 */
    static final int MIN_INTERVAL = 2;
    /** 非零调角最小角度变化（度），不到 1° 不重发。 */
    static final float MIN_DELTA_DEGREES = 1.0f;

    /** 一个角色绑到哪台舵轮的哪一侧（左打舵或右打舵）。 */
    record Binding(BlockPos wheel, SteeringWheelControls.Side side) {}

    /** 一台舵轮算目标角需要的几何与上限参数。 */
    record WheelSpec(Direction facing, int angleLimit) {}

    private final Map<String, Binding> bindings;
    private final Map<BlockPos, Float> lastSent = new LinkedHashMap<>();
    private final Map<BlockPos, Long> lastTick = new LinkedHashMap<>();

    /** @param bindings 角色 → 舵轮地块坐标与打舵侧 */
    SteeringWheelOutputs(Map<String, Binding> bindings) {
        this.bindings = Map.copyOf(bindings);
    }

    boolean has(String role) {
        return bindings.containsKey(role);
    }

    boolean isEmpty() {
        return bindings.isEmpty();
    }

    Set<BlockPos> wheels() {
        Set<BlockPos> all = new LinkedHashSet<>();
        for (Binding binding : bindings.values()) all.add(binding.wheel());
        return Set.copyOf(all);
    }

    /**
     * 这一刻需要发包更新的舵轮（按飞艇或车船的通用指令）：车转向用 steer_*，其余用 yaw_*。
     */
    Map<BlockPos, Float> tick(long tick, PilotCommand command, boolean car, Function<BlockPos, WheelSpec> specs) {
        Map<String, Double> demands = new LinkedHashMap<>();
        demands.put("power", Math.max(0.0, command.power()));
        demands.put("reverse", Math.max(0.0, -command.power()));
        demands.put("lift", Math.max(0.0, command.lift()));
        demands.put("brake", command.brake() ? 1.0 : 0.0);
        demands.put(car ? "steer_right" : "yaw_right", Math.max(0.0, command.turn()));
        demands.put(car ? "steer_left" : "yaw_left", Math.max(0.0, -command.turn()));
        return tick(tick, demands, specs);
    }

    /**
     * 这一刻需要发包更新的舵轮：返回 {@code 舵轮地块坐标 → 原生目标角度}，没变化或仍在节流窗口内的不发。
     */
    Map<BlockPos, Float> tick(long tick, Map<String, Double> demands, Function<BlockPos, WheelSpec> specs) {
        if (bindings.isEmpty()) return Map.of();
        // 同一台舵轮可能有多个角色分别驱动左侧和右侧：分别取右打舵峰值与左打舵峰值，再相减得到净转向 [-1, 1]。
        Map<BlockPos, Double> rightPeak = new LinkedHashMap<>();
        Map<BlockPos, Double> leftPeak = new LinkedHashMap<>();
        for (Map.Entry<String, Binding> entry : bindings.entrySet()) {
            double demand = Math.max(0.0, Math.min(1.0, demands.getOrDefault(entry.getKey(), 0.0)));
            Binding binding = entry.getValue();
            if (binding.side() == SteeringWheelControls.Side.RIGHT) {
                rightPeak.merge(binding.wheel(), demand, Math::max);
                leftPeak.putIfAbsent(binding.wheel(), 0.0);
            } else {
                leftPeak.merge(binding.wheel(), demand, Math::max);
                rightPeak.putIfAbsent(binding.wheel(), 0.0);
            }
        }
        Map<BlockPos, Float> updates = new LinkedHashMap<>();
        for (BlockPos wheel : rightPeak.keySet()) {
            WheelSpec spec = specs.apply(wheel);
            if (spec == null || spec.angleLimit() <= 0) continue;
            double net = rightPeak.getOrDefault(wheel, 0.0) - leftPeak.getOrDefault(wheel, 0.0);
            float target = Math.abs(net) <= DEADZONE ? 0f
                    : Math.round(SteeringWheelControls.targetAngleForTurn(spec.facing(), spec.angleLimit(), net));
            float prev = lastSent.getOrDefault(wheel, 0f);
            if (target == 0f) {
                // 回正到 0° 不受节流窗口与角度门限约束，立刻回正。
                if (prev == 0f) continue;
            } else {
                if (Math.abs(target - prev) < MIN_DELTA_DEGREES) continue;
                Long previousTick = lastTick.get(wheel);
                if (previousTick != null && tick - previousTick < MIN_INTERVAL) continue;
            }
            lastSent.put(wheel, target);
            lastTick.put(wheel, tick);
            updates.put(wheel, target);
        }
        return updates;
    }

    /** 全部舵轮已外部归零（停稳、暂停、收尾）后清掉节流记录，下次重新起步照常发包。 */
    void reset() {
        lastSent.clear();
        lastTick.clear();
    }
}
