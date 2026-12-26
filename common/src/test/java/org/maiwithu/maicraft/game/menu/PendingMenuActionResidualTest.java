// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.menu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.game.interaction.InteractionSender;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.player.PlayerInput;

/**
 * 残留等待给新操作让路的离线单测：上一项界面操作还没等到确认、新的提交已经到来时，
 * 残留按没能确认收场，不再抛"上一下还在等确认"的内部错误挡住后续操作；
 * 已经收场的等待原样不动，正常序列不受影响；新操作照常登记自己的等待与期限。
 */
class PendingMenuActionResidualTest {

    @BeforeAll
    static void 引导注册表() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void 还没等到确认的残留按没能确认收场并写清缘由() {
        OfflineContext context = new OfflineContext(300L);
        PendingMenuAction residual = TestPendingMenuActions.pendingClick(context, 9, 40);
        assertFalse(residual.terminal());

        assertTrue(residual.settleResidual());
        assertTrue(residual.terminal(), "残留收场后新操作的空闲检查才能通过");
        assertEquals(PendingMenuAction.Status.UNCERTAIN, residual.status());
        assertTrue(residual.detail().contains("没能确认收场"));
    }

    @Test
    void 已经收场的等待不再动() {
        OfflineContext context = new OfflineContext(300L);
        PendingMenuAction settled = TestPendingMenuActions.pendingClick(context, 9, 40);
        TestPendingMenuActions.finish(settled, PendingMenuAction.Status.CONFIRMED_APPLIED, "服务端确认生效");

        assertFalse(settled.settleResidual(), "已收场的记录不是残留，不能再改结论");
        assertEquals(PendingMenuAction.Status.CONFIRMED_APPLIED, settled.status());
        assertEquals("服务端确认生效", settled.detail());
    }

    @Test
    void 残留收场后新操作照常登记自己的等待与期限() {
        OfflineContext context = new OfflineContext(300L);
        PendingMenuAction residual = TestPendingMenuActions.pendingClick(context, 9, 40);
        assertTrue(residual.settleResidual());

        // 新操作从提交时刻起算自己的期限，到点由每刻推进按没能确认收场；两条等待记录互不干扰。
        PendingMenuAction next = TestPendingMenuActions.pendingClick(context, 12, 5);
        assertFalse(next.terminal());
        assertEquals(PendingMenuAction.Status.PENDING, next.status());
        assertEquals(305L, next.deadlineTick());
        assertFalse(residual.settleResidual(), "再次让路时残留已是终态，不重复收场");
    }

    /** 仅提供最小事实的上下文替身：等待记录只用角色对象与游戏刻。 */
    private static final class OfflineContext implements PlayerContext {
        private final long tick;
        private final Object token = new Object();

        private OfflineContext(long tick) {
            this.tick = tick;
        }

        @Override public Player player() { return null; }
        @Override public Level gameLevel() { return null; }
        @Override public Object sessionToken() { return token; }
        @Override public long gameTick() { return tick; }
        @Override public PlayerInput input() { return null; }
        @Override public InteractionSender interactionSender() { return null; }
        @Override public MenuActions menuActions() { return null; }
        @Override public boolean isCurrent() { return true; }
        @Override public boolean canInteractThisTick() { return true; }
        @Override public boolean tryClaimInteraction() { return true; }
    }
}
