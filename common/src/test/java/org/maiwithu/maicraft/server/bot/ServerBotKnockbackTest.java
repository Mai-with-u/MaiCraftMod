// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.server.bot;

import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 服务端角色击退速度与爆炸冲量合并逻辑的离线单元测试：
 * 核实速度包覆盖当前速度、爆炸冲量在基准上叠加，以及两者同时到来时按客户端物理顺序合成。
 */
class ServerBotKnockbackTest {

    @BeforeAll
    static void bootstrapRegistries() {
        // 加载 ServerBotPlayer 会触发 Entity 静态初始化，必须先引导原版内置注册表。
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void keepsCurrentVelocityWhenNoPendingMotionOrExplosion() {
        Vec3 current = new Vec3(0.15, -0.08, -0.10);
        assertEquals(current, ServerBotPlayer.resolvePendingVelocity(current, null, null));
    }

    @Test
    void replacesCurrentVelocityWithPendingClientboundMotion() {
        Vec3 current = new Vec3(0.20, -0.08, 0.05);
        Vec3 motion = new Vec3(-0.42, 0.36, 0.28);
        assertEquals(motion, ServerBotPlayer.resolvePendingVelocity(current, motion, null));
    }

    @Test
    void addsPendingExplosionImpulseToCurrentVelocity() {
        Vec3 current = new Vec3(0.10, -0.05, 0.00);
        Vec3 impulse = new Vec3(-0.30, 0.45, 0.25);
        Vec3 resolved = ServerBotPlayer.resolvePendingVelocity(current, null, impulse);
        assertEquals(-0.20, resolved.x, 1.0E-9);
        assertEquals(0.40, resolved.y, 1.0E-9);
        assertEquals(0.25, resolved.z, 1.0E-9);
    }

    @Test
    void overlaysExplosionImpulseOnTopOfPendingMotion() {
        Vec3 current = new Vec3(0.50, 0.00, 0.50);
        Vec3 motion = new Vec3(-0.20, 0.30, 0.10);
        Vec3 impulse = new Vec3(-0.10, 0.20, -0.30);
        Vec3 resolved = ServerBotPlayer.resolvePendingVelocity(current, motion, impulse);
        assertEquals(-0.30, resolved.x, 1.0E-9);
        assertEquals(0.50, resolved.y, 1.0E-9);
        assertEquals(-0.20, resolved.z, 1.0E-9);
    }
}
