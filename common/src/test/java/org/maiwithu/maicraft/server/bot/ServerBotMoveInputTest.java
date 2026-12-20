// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.server.bot;

import net.minecraft.util.Mth;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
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

    @Test
    void keysEvaluateAtFinalYawAfterTurnStep() {
        ServerBotMoveInput input = new ServerBotMoveInput();
        // 身体从 0 度（面向 +z）转向 -90 度（面向 +x），每刻最多转 35 度；闭包把世界 +x 方向换算成按键。
        input.setLookTarget(-90.0F, 0.0F);
        input.setMovement(0.8F, 0.0F, false, false, false);
        input.setYawKeys(yaw -> keysToward(yaw, 1.0F, 0.0F));

        // 第 1 列转头到 -35 度：按键按 -35 度求值，而不是按转头前的 0 度算死。
        ServerBotMoveInput.Frame first = input.consumeTick(0.0F, 0.0F);
        assertEquals(-35.0F, first.yaw(), 1.0E-4F);
        assertMatchesProjection(first, 1.0F, 0.0F);
        assertNotEquals(0.0F, first.forward(), 1.0E-4F, "按键不应停留在转头前的旧朝向投影上");

        // 转到位后按键正是正前方全速：朝向与按键同源，实际移动方向与目标方向一致。
        ServerBotMoveInput.Frame frame = first;
        for (int i = 0; i < 3; i++) {
            input.setMovement(0.8F, 0.0F, false, false, false);
            input.setYawKeys(yaw -> keysToward(yaw, 1.0F, 0.0F));
            frame = input.consumeTick(frame.yaw(), frame.pitch());
        }
        assertEquals(-90.0F, frame.yaw(), 1.0E-4F);
        assertEquals(1.0F, frame.forward(), 1.0E-3F);
        assertEquals(0.0F, frame.strafe(), 1.0E-3F);
    }

    @Test
    void turningAroundKeepsKeysConsistentWithBodyYaw() {
        ServerBotMoveInput input = new ServerBotMoveInput();
        // 目标方向在正身后（yaw 0 转 180 度）：倒退分量只出现在身体还没转过 90 度的时刻，
        // 这是目标方向与该刻身体朝向的真实夹角，且身体转过 90 度后前进分量立即转正；
        // 旧写法按起始朝向算死按键，整个转弯过程前进恒为 -1，一路倒着走。
        input.setLookTarget(180.0F, 0.0F);
        ServerBotMoveInput.Frame frame = new ServerBotMoveInput.Frame(0.0F, 0.0F, false, false, false, 0.0F, 0.0F, false);
        float previousForward = 0.0F;
        while (Math.abs(Mth.wrapDegrees(180.0F - frame.yaw())) > 1.0E-3F) {
            input.setMovement(1.0F, 0.0F, false, false, false);
            input.setYawKeys(yaw -> keysToward(yaw, 0.0F, -1.0F));
            frame = input.consumeTick(frame.yaw(), frame.pitch());
            assertMatchesProjection(frame, 0.0F, -1.0F);
            assertTrue(Math.abs(frame.forward()) <= 1.0F && Math.abs(frame.strafe()) <= 1.0F);
            if (Mth.wrapDegrees(frame.yaw()) > 90.0F) {
                assertTrue(frame.forward() > 0.0F, "身体转过 90 度后应改为正走");
            }
            previousForward = frame.forward();
        }
        assertTrue(previousForward > 0.0F, "掉头完成后前进应为正");
    }

    @Test
    void laterRawMovementReplacesStoredYawKeys() {
        ServerBotMoveInput input = new ServerBotMoveInput();
        input.setMovement(1.0F, 0.0F, false, false, false);
        input.setYawKeys(yaw -> new ServerBotMoveInput.MovementKeys(0.5F, 0.5F, false, false, false));
        // 同一刻又来一路普通移动：最后一次写入生效，闭包作废。
        input.setMovement(0.3F, -0.2F, false, false, false);
        ServerBotMoveInput.Frame frame = input.consumeTick(0.0F, 0.0F);
        assertEquals(0.3F, frame.forward(), 1.0E-5F);
        assertEquals(-0.2F, frame.strafe(), 1.0E-5F);
    }

    @Test
    void yawKeysLastForSingleConsumption() {
        ServerBotMoveInput input = new ServerBotMoveInput();
        input.setMovement(1.0F, 0.0F, false, false, false, 2);
        input.setYawKeys(yaw -> new ServerBotMoveInput.MovementKeys(0.5F, 0.5F, false, false, false));
        input.consumeTick(0.0F, 0.0F);
        // 闭包一次有效：下一刻没人续发按键闭包时回落到普通按键，不会沿用旧闭包。
        ServerBotMoveInput.Frame second = input.consumeTick(0.0F, 0.0F);
        assertEquals(1.0F, second.forward(), 1.0E-5F);
        assertEquals(0.0F, second.strafe(), 1.0E-5F);
    }

    /** 把世界方向 (dirX, dirZ) 按身体朝向换算成按键，与寻路引擎使用的投影公式一致。 */
    private static ServerBotMoveInput.MovementKeys keysToward(float yaw, double dirX, double dirZ) {
        double length = Math.hypot(dirX, dirZ);
        double x = dirX / length;
        double z = dirZ / length;
        double rad = Math.toRadians(yaw);
        float forward = (float) Mth.clamp(-x * Math.sin(rad) + z * Math.cos(rad), -1.0F, 1.0F);
        float strafe = (float) Mth.clamp(x * Math.cos(rad) + z * Math.sin(rad), -1.0F, 1.0F);
        return new ServerBotMoveInput.MovementKeys(forward, strafe, false, false, false);
    }

    /** 断言按键正好等于该刻朝向下对世界方向的标准投影：转头与按键同源，物理推进方向不偏。 */
    private static void assertMatchesProjection(ServerBotMoveInput.Frame frame, double dirX, double dirZ) {
        ServerBotMoveInput.MovementKeys expected = keysToward(frame.yaw(), dirX, dirZ);
        assertEquals(expected.forward(), frame.forward(), 1.0E-3F);
        assertEquals(expected.strafe(), frame.strafe(), 1.0E-3F);
    }
}
