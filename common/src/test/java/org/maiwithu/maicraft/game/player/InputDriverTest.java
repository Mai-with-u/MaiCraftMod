// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.player;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 在水中 Shift 用于下潜，在陆地上则用于慢速潜行；两种姿态下疾跑的取舍不同。 */
class InputDriverTest {

    @Test
    void descentPreservesSwimmingSprint() {
        assertTrue(InputDriver.permitsSprint(true, true, true), "水中下潜时保留疾跑游泳");
    }

    @Test
    void groundedSneakingMustNotSprint() {
        assertFalse(InputDriver.permitsSprint(true, true, false), "地面潜行不能疾跑");
    }

    @Test
    void ordinaryRunning() {
        assertTrue(InputDriver.permitsSprint(true, false, false), "普通奔跑允许疾跑");
    }

    @Test
    void sprintCanBeExplicitlyStopped() {
        assertFalse(InputDriver.permitsSprint(false, true, true), "请求方可以显式停止疾跑");
    }

    @Test
    void dualSideHaltReleasesFallbackWithoutClientSingleton() {
        AtomicInteger releases = new AtomicInteger();
        boolean[] owns = {true};
        PlayerInput fallback = new PlayerInput() {
            @Override public boolean automationOwnsControls() { return owns[0]; }
            @Override public void applyMovement(Movement movement, long requestTick) {}
            @Override public void requestLook(float yaw, float pitch, long requestTick) {}
            @Override public void clearLook() {}
            @Override public void releaseAll() { releases.incrementAndGet(); }
            @Override public void lookAt(Player player, Vec3 point) {}
            @Override public void halt(Player player) {}
        };
        InputDriver driver = new InputDriver(Optional::empty, fallback);

        // 刻间没有活动上下文时，双端驱动直接经兜底输入松开按键，绝不触碰客户端 Minecraft 单例。
        driver.halt(null);
        assertEquals(1, releases.get());

        // 未接管控制权时不应强行松开外部玩家输入。
        owns[0] = false;
        driver.halt(null);
        assertEquals(1, releases.get());
    }
}
