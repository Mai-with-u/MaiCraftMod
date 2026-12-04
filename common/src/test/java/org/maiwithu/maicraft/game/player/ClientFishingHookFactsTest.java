// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.player;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.game.interaction.InteractionSender;
import org.maiwithu.maicraft.game.menu.MenuActions;

/** 鱼钩事实双端读取与咬钩判断的离线单测：验证客户端与服务端各自按对应权威字段判咬钩且不碰 localPlayer()。 */
class ClientFishingHookFactsTest {

    @Test
    void 客户端按同步标志判断咬钩而服务端按咬钩倒计时或标志判断() {
        // 客户端路径：只认 DATA_BITING 同步来的 biting，不依赖服务端专用的 nibble 倒计时。
        assertFalse(ClientFishingHookFacts.isHookBiting(true, false, 15));
        assertTrue(ClientFishingHookFacts.isHookBiting(true, true, 0));

        // 服务端路径：原版服务端在咬钩期间只推进 nibble > 0，biting 可能保持 false，任一成立即识别为咬钩。
        assertTrue(ClientFishingHookFacts.isHookBiting(false, false, 1));
        assertTrue(ClientFishingHookFacts.isHookBiting(false, true, 0));
        assertFalse(ClientFishingHookFacts.isHookBiting(false, false, 0));
    }

    @Test
    void 纯服务端上下文读取鱼钩事实不触发本地玩家访问() {
        PlayerContext serverStyle = new PlayerContext() {
            @Override public LocalPlayer localPlayer() {
                throw new AssertionError("双端鱼钩读取实现不应回落调用 localPlayer()");
            }

            @Override public Player player() { return null; }
            @Override public Level gameLevel() { return null; }
            @Override public PlayerInput input() { return null; }
            @Override public InteractionSender interactionSender() { return null; }
            @Override public MenuActions menuActions() { return null; }
            @Override public boolean isCurrent() { return true; }
            @Override public boolean canInteractThisTick() { return true; }
            @Override public boolean tryClaimInteraction() { return true; }
        };

        ClientFishingHookFacts facts = new ClientFishingHookFacts(() -> serverStyle);
        assertFalse(facts.hasHook());
        assertFalse(facts.isBiting());
        assertFalse(facts.hookedEntity());
        assertFalse(facts.hookInWater());
    }
}
