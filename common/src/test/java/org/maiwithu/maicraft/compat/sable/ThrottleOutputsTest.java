// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.sable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;

import net.minecraft.core.BlockPos;

import org.junit.jupiter.api.Test;

/** 油门拉杆的连续档位映射、两刻节流、归零立即刹停与多角色取大。 */
class ThrottleOutputsTest {

    private static final BlockPos POWER_LEVER = new BlockPos(0, 1, 0);
    private static final BlockPos TURN_LEVER = new BlockPos(1, 1, 0);

    @Test
    void 连续需求按死区与四舍五入映射为0到15档() {
        assertEquals(0, ThrottleOutputs.signalOf(0.0));
        assertEquals(0, ThrottleOutputs.signalOf(1e-4));
        assertEquals(0, ThrottleOutputs.signalOf(-0.5));
        assertEquals(1, ThrottleOutputs.signalOf(2e-4), "超过死区的极小正需求至少给 1 档");
        assertEquals(8, ThrottleOutputs.signalOf(0.5));
        assertEquals(15, ThrottleOutputs.signalOf(1.0));
        assertEquals(15, ThrottleOutputs.signalOf(1.8));
    }

    @Test
    void 非零换档受两刻节流限制_归零刹停立刻发出不等待() {
        ThrottleOutputs outputs = new ThrottleOutputs(Map.of("power", POWER_LEVER));
        assertTrue(outputs.tick(0, Map.of("power", 0.0)).isEmpty(), "本来是 0 档时不重复发 0");
        assertEquals(Map.of(POWER_LEVER, 8), outputs.tick(10, Map.of("power", 0.5)));
        assertTrue(outputs.tick(11, Map.of("power", 0.8)).isEmpty(), "距上次发包只有 1 刻，非零换档被节流");
        assertEquals(Map.of(POWER_LEVER, 12), outputs.tick(12, Map.of("power", 0.8)), "间隔满 2 刻发出新档位");
        assertTrue(outputs.tick(14, Map.of("power", 0.8)).isEmpty(), "档位未变不重复发包");
        assertEquals(Map.of(POWER_LEVER, 0), outputs.tick(13, Map.of("power", 0.0)), "归零立即刹停，不受 2 刻节流限制");
    }

    @Test
    void 多角色指向同一拉杆取最大需求_通用指令按车船和飞艇分流() {
        ThrottleOutputs shared = new ThrottleOutputs(Map.of("power", POWER_LEVER, "lift", POWER_LEVER));
        assertEquals(Map.of(POWER_LEVER, 12), shared.tick(0, Map.of("power", 0.2, "lift", 0.8)));

        ThrottleOutputs car = new ThrottleOutputs(Map.of("power", POWER_LEVER, "steer_right", TURN_LEVER));
        Map<BlockPos, Integer> first = car.tick(0, new PilotCommand(0.5, 0.0, 1.0, false), true);
        assertEquals(Map.of(POWER_LEVER, 8, TURN_LEVER, 15), first);

        car.reset();
        assertEquals(Map.of(POWER_LEVER, 8), car.tick(1, new PilotCommand(0.5, 0.0, 0.0, false), true),
                "reset 后可立刻重新发包");
    }
}
