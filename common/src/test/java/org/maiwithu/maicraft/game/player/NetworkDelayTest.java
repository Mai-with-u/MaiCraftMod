// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.player;

import static org.junit.jupiter.api.Assertions.assertEquals;

import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.game.interaction.InteractionSender;
import org.maiwithu.maicraft.game.menu.MenuActions;

/** 网络往返延迟换算与空上下文安全降级的离线单测。 */
class NetworkDelayTest {

    @Test
    void 毫秒延迟向上取整换算成游戏刻且负值按零处理() {
        assertEquals(0, NetworkDelay.latencyToTicks(-20));
        assertEquals(0, NetworkDelay.latencyToTicks(0));
        assertEquals(1, NetworkDelay.latencyToTicks(1));
        assertEquals(1, NetworkDelay.latencyToTicks(50));
        assertEquals(2, NetworkDelay.latencyToTicks(51));
        assertEquals(3, NetworkDelay.latencyToTicks(120));
    }

    @Test
    void 空上下文或无连接时返回负一不抛异常() {
        assertEquals(-1, NetworkDelay.roundTripTicks(null));
        PlayerContext empty = new PlayerContext() {
            @Override public Player player() { return null; }
            @Override public Level gameLevel() { return null; }
            @Override public PlayerInput input() { return null; }
            @Override public InteractionSender interactionSender() { return null; }
            @Override public MenuActions menuActions() { return null; }
            @Override public boolean isCurrent() { return true; }
            @Override public boolean canInteractThisTick() { return true; }
            @Override public boolean tryClaimInteraction() { return true; }
        };
        assertEquals(-1, NetworkDelay.roundTripTicks(empty));
    }
}
