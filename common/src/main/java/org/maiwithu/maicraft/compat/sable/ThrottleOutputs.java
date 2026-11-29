// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.sable;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import net.minecraft.core.BlockPos;

/**
 * 把飞控或驾驶输出的连续需求（0～1）换算成油门拉杆 0～15 档位并按拉杆节流（纯函数状态机）。
 * 同一根拉杆只在目标档位变化且满足节流间隔（至少 2 刻，对齐服务端邻格红石刷新延迟）时发出更新；
 * 目标回到 0 档时不受节流延迟，立刻收油刹停。多个角色误指同一根拉杆时取最大需求。
 */
final class ThrottleOutputs {

    /** 不超过这个死区一律回 0 档关闭。 */
    static final double DEADZONE = 1e-4;
    /** 油门拉杆满档红石强度。 */
    static final int MAX_SIGNAL = 15;
    /** 非零调档最小间隔（刻），对齐油门拉杆服务端邻格红石刷新刻数。 */
    static final int MIN_INTERVAL = 2;

    private final Map<String, BlockPos> throttles;
    private final Map<BlockPos, Integer> lastSent = new LinkedHashMap<>();
    private final Map<BlockPos, Long> lastTick = new LinkedHashMap<>();

    /** @param throttles 角色 → 油门拉杆地块坐标 */
    ThrottleOutputs(Map<String, BlockPos> throttles) {
        this.throttles = Map.copyOf(throttles);
    }

    /** 0～1 的连续需求换算成 0～15 的离散档位：死区内为 0，死区以上至少 1 档、最高 15 档。 */
    static int signalOf(double demand) {
        if (demand <= DEADZONE) return 0;
        return Math.max(1, Math.min(MAX_SIGNAL, (int) Math.round(demand * MAX_SIGNAL)));
    }

    boolean has(String role) {
        return throttles.containsKey(role);
    }

    boolean isEmpty() {
        return throttles.isEmpty();
    }

    Set<BlockPos> levers() {
        return Set.copyOf(throttles.values());
    }

    /**
     * 这一刻需要发包更新的油门拉杆（按飞艇或车船的通用指令）：车转向用 steer_*，其余用 yaw_*。
     */
    Map<BlockPos, Integer> tick(long tick, PilotCommand command, boolean car) {
        Map<String, Double> demands = new LinkedHashMap<>();
        demands.put("power", Math.max(0.0, command.power()));
        demands.put("reverse", Math.max(0.0, -command.power()));
        demands.put("lift", Math.max(0.0, command.lift()));
        demands.put("brake", command.brake() ? 1.0 : 0.0);
        demands.put(car ? "steer_right" : "yaw_right", Math.max(0.0, command.turn()));
        demands.put(car ? "steer_left" : "yaw_left", Math.max(0.0, -command.turn()));
        return tick(tick, demands);
    }

    /**
     * 这一刻需要发包更新的油门拉杆：返回 {@code 拉杆地块坐标 → 目标档位}，没变化或仍在节流窗口内的不发。
     */
    Map<BlockPos, Integer> tick(long tick, Map<String, Double> demands) {
        if (throttles.isEmpty()) return Map.of();
        // 多个角色若同时映射到同一台拉杆，取最大需求防止互相覆盖。
        Map<BlockPos, Double> peak = new LinkedHashMap<>();
        for (Map.Entry<String, BlockPos> entry : throttles.entrySet()) {
            double demand = Math.max(0.0, demands.getOrDefault(entry.getKey(), 0.0));
            peak.merge(entry.getValue(), demand, Math::max);
        }
        Map<BlockPos, Integer> updates = new LinkedHashMap<>();
        for (Map.Entry<BlockPos, Double> entry : peak.entrySet()) {
            BlockPos lever = entry.getKey();
            int target = signalOf(entry.getValue());
            int prev = lastSent.getOrDefault(lever, 0);
            if (target == prev) continue;
            // 目标归零立刻收油，不受节流窗口限制；非零换档至少隔 MIN_INTERVAL 刻发一次。
            Long previousTick = lastTick.get(lever);
            if (target != 0 && previousTick != null && tick - previousTick < MIN_INTERVAL) continue;
            lastSent.put(lever, target);
            lastTick.put(lever, tick);
            updates.put(lever, target);
        }
        return updates;
    }

    /** 全部拉杆已外部归零（停稳、暂停、收尾）后清掉节流记录，下次重新起步照常发包。 */
    void reset() {
        lastSent.clear();
        lastTick.clear();
    }
}
