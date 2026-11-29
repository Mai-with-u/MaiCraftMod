// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.sable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;

import org.junit.jupiter.api.Test;

/** 舵轮连续输出状态机：左右双路合成、朝东/南符号反转、节流与归零立即回正、试推反绑纠偏。 */
class SteeringWheelOutputsTest {

    private static final BlockPos WHEEL = new BlockPos(10, 64, 10);

    @Test
    void 连续转向需求按朝向与上限换算角度_归零不受节流限制() {
        SteeringWheelOutputs outputs = new SteeringWheelOutputs(Map.of(
                "steer_left", new SteeringWheelOutputs.Binding(WHEEL, SteeringWheelControls.Side.LEFT),
                "steer_right", new SteeringWheelOutputs.Binding(WHEEL, SteeringWheelControls.Side.RIGHT)));
        SteeringWheelOutputs.WheelSpec north = new SteeringWheelOutputs.WheelSpec(Direction.NORTH, 180);

        // 右转 50% -> +90°。
        Map<BlockPos, Float> t0 = outputs.tick(0, new PilotCommand(0.5, 0, 0.5, false), true, pos -> north);
        assertEquals(Map.of(WHEEL, 90f), t0);

        // 间隔不足 2 刻的非零微调被节流跳过。
        assertTrue(outputs.tick(1, new PilotCommand(0.5, 0, 0.8, false), true, pos -> north).isEmpty());

        // 满 2 刻后更新到 144°。
        assertEquals(Map.of(WHEEL, 144f), outputs.tick(2, new PilotCommand(0.5, 0, 0.8, false), true, pos -> north));

        // 下一刻（间隔仅 1 刻）转向归零：立即回正 0°，不受节流延迟。
        assertEquals(Map.of(WHEEL, 0f), outputs.tick(3, new PilotCommand(0.5, 0, 0.0, false), true, pos -> north));
        assertTrue(outputs.tick(4, new PilotCommand(0.5, 0, 0.0, false), true, pos -> north).isEmpty(), "已归零不重复发包");
    }

    @Test
    void 朝东朝南符号反转与接线反绑后照样输出正确方向() {
        // 舵轮朝东：原生右打舵为负角；假设试推发现左右接反，把 yaw_right 绑到 LEFT、yaw_left 绑到 RIGHT。
        SteeringWheelOutputs swapped = new SteeringWheelOutputs(Map.of(
                "yaw_right", new SteeringWheelOutputs.Binding(WHEEL, SteeringWheelControls.Side.LEFT),
                "yaw_left", new SteeringWheelOutputs.Binding(WHEEL, SteeringWheelControls.Side.RIGHT)));
        SteeringWheelOutputs.WheelSpec east = new SteeringWheelOutputs.WheelSpec(Direction.EAST, 90);

        // 请求向右转 1.0：因为 yaw_right 绑在 LEFT，在朝东舵轮上 LEFT 对应 +90°。
        assertEquals(Map.of(WHEEL, 90f), swapped.tick(0, new PilotCommand(0, 0, 1.0, false), false, pos -> east));
        // reset 清掉节流记录后，相同角度再次发包。
        swapped.reset();
        assertEquals(Map.of(WHEEL, 90f), swapped.tick(1, new PilotCommand(0, 0, 1.0, false), false, pos -> east));
    }
}
