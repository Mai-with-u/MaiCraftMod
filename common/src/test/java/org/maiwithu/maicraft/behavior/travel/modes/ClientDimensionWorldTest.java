// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.travel.modes;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;

import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.game.interaction.InteractionSender;
import org.maiwithu.maicraft.game.menu.MenuActions;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.player.PlayerInput;
import org.maiwithu.maicraft.game.world.BlockScanService;

/**
 * 跨维度世界读取接口在纯服务端环境下的安全性测试：
 * 验证无客户端世界上下文时，检查与关闭终末之诗不触发客户端界面类加载。
 */
class ClientDimensionWorldTest {

    @Test
    void 无客户端世界时终末之诗检查与关闭安全跳过() {
        PlayerContext serverContext = new PlayerContext() {
            @Override public Player player() { return null; }
            @Override public Level gameLevel() { return null; }
            @Override public PlayerInput input() { return null; }
            @Override public InteractionSender interactionSender() { return null; }
            @Override public MenuActions menuActions() { return null; }
            @Override public boolean isCurrent() { return true; }
            @Override public boolean canInteractThisTick() { return false; }
            @Override public boolean tryClaimInteraction() { return false; }
        };
        ClientDimensionWorld world = new ClientDimensionWorld(
                () -> serverContext, null, new BlockScanService());

        assertFalse(world.endPoemShowing());
        assertDoesNotThrow(world::closeEndPoem);
    }
}
