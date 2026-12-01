// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.server.bot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.network.SignEditSession;

/** 服务端角色告示牌编辑会话存活边界与不可变目标记录的离线单测。 */
class ServerBotSignEditTest {

    @Test
    void 角色离场死亡切维度或走出八格范围时告示牌编辑会话自动失效() {
        assertTrue(ServerBotPlayer.isSignEditWithinBounds(false, false, true, 0.0));
        assertTrue(ServerBotPlayer.isSignEditWithinBounds(false, false, true, 64.0));

        assertFalse(ServerBotPlayer.isSignEditWithinBounds(true, false, true, 1.0), "角色离场后应失效");
        assertFalse(ServerBotPlayer.isSignEditWithinBounds(false, true, true, 1.0), "角色死亡后应失效");
        assertFalse(ServerBotPlayer.isSignEditWithinBounds(false, false, false, 1.0), "角色切换维度后应失效");
        assertFalse(ServerBotPlayer.isSignEditWithinBounds(false, false, true, 64.01), "角色走出 8 格范围后应失效");
    }

    @Test
    void 告示牌编辑目标冻结可变坐标防止后续修改污染会话() {
        BlockPos.MutableBlockPos mutable = new BlockPos.MutableBlockPos(10, 65, -4);
        SignEditSession.Target target = new SignEditSession.Target(mutable, true);
        mutable.set(99, 100, 99);

        assertEquals(new BlockPos(10, 65, -4), target.pos());
        assertTrue(target.frontSide());
    }
}
