// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.server.bot;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 服务端角色移动与平滑视角输入缓冲的离线测试：验证输入保持刻数衰减、潜行减速、
 * 禁止潜行疾跑与跨 180 度最短角平滑转头。
 */
class ServerBotMoveInputTest {

    @Test
    void movementDecaysAfterHoldTicksExpire() {
        ServerBotMoveInput input = new ServerBotMoveInput();
        input.setMovement(1.0F, -0.5F, true, false, true, 2);

        ServerBotMoveInput.Frame first = input.consumeTick(0.0F, 0.0F);
        assertEquals(1.0F, first.forward(), 1.0E-5F);
        assertEquals(-0.5F, first.strafe(), 1.0E-5F);
        assertTrue(first.jumping());
        assertFalse(first.sneaking());
        assertTrue(first.sprinting());
        assertEquals(1, input.remainingHoldTicks());

        ServerBotMoveInput.Frame second = input.consumeTick(0.0F, 0.0F);
        assertEquals(1.0F, second.forward(), 1.0E-5F);
        assertEquals(0, input.remainingHoldTicks());

        ServerBotMoveInput.Frame expired = input.consumeTick(0.0F, 0.0F);
        assertEquals(0.0F, expired.forward(), 1.0E-5F);
        assertEquals(0.0F, expired.strafe(), 1.0E-5F);
        assertFalse(expired.jumping());
        assertFalse(expired.sprinting());
    }

    @Test
    void sneakingScalesImpulseAndSuppressesSprint() {
        ServerBotMoveInput input = new ServerBotMoveInput();
        input.setMovement(1.0F, 1.0F, false, true, true, 1);

        ServerBotMoveInput.Frame frame = input.consumeTick(0.0F, 0.0F);
        assertEquals(ServerBotMoveInput.SNEAK_IMPULSE_SCALE, frame.forward(), 1.0E-5F);
        assertEquals(ServerBotMoveInput.SNEAK_IMPULSE_SCALE, frame.strafe(), 1.0E-5F);
        assertTrue(frame.sneaking());
        assertFalse(frame.sprinting());
    }

    @Test
    void rotationStepsSmoothlyAcrossWrapBoundary() {
        ServerBotMoveInput input = new ServerBotMoveInput();
        input.setLookTarget(-170.0F, 120.0F, 15.0F, 20.0F);

        // 从 +170 度转向 -170 度最短路径是顺时针 +20 度，每刻限幅 15 度：第 1 刻到 -175，第 2 刻到 -170。
        ServerBotMoveInput.Frame step1 = input.consumeTick(170.0F, 0.0F);
        assertEquals(-175.0F, step1.yaw(), 1.0E-4F);
        assertEquals(20.0F, step1.pitch(), 1.0E-4F);
        assertTrue(step1.hasRotationTarget());

        ServerBotMoveInput.Frame step2 = input.consumeTick(step1.yaw(), step1.pitch());
        assertEquals(-170.0F, step2.yaw(), 1.0E-4F);
        assertEquals(40.0F, step2.pitch(), 1.0E-4F);

        // 目标俯仰 120 度被限制在 90 度以内，经过足够刻数应停在 90 度。
        float pitch = step2.pitch();
        for (int i = 0; i < 5; i++) {
            pitch = input.consumeTick(-170.0F, pitch).pitch();
        }
        assertEquals(90.0F, pitch, 1.0E-4F);
    }

    @Test
    void clearAllStopsMovementAndRotationTarget() {
        ServerBotMoveInput input = new ServerBotMoveInput();
        input.setMovement(0.8F, 0.2F, true, false, false, 5);
        input.setLookTarget(90.0F, -30.0F);

        input.clearAll();

        assertEquals(0, input.remainingHoldTicks());
        assertFalse(input.hasLookTarget());
        ServerBotMoveInput.Frame frame = input.consumeTick(12.0F, 5.0F);
        assertEquals(0.0F, frame.forward(), 1.0E-5F);
        assertEquals(12.0F, frame.yaw(), 1.0E-4F);
        assertEquals(5.0F, frame.pitch(), 1.0E-4F);
    }

    @Test
    void rejectsNonPositiveRotationSpeed() {
        ServerBotMoveInput input = new ServerBotMoveInput();
        assertThrows(IllegalArgumentException.class, () -> input.setRotationSpeed(0.0F, 10.0F));
        assertThrows(IllegalArgumentException.class, () -> input.setRotationSpeed(10.0F, -1.0F));
    }
}
