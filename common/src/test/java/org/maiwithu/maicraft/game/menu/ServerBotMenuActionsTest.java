// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.menu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.game.interaction.InteractionSender;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.player.PlayerInput;

/**
 * 纯服务端菜单等待记录与菜单操作端的离线单测：
 * 验证 {@link PendingMenuAction} 脱离客户端玩家类仍按 {@code gameTick()} 记录期限与结算，
 * 以及 {@link ServerBotMenuActions#ensureVisible} 在服务端直接放行。
 */
class ServerBotMenuActionsTest {

    @Test
    void 待确认菜单动作在纯服务端上下文下记录期限并正常结算() {
        ServerOnlyContext context = new ServerOnlyContext(200L);
        PendingMenuAction pending = new PendingMenuAction(
                PendingMenuAction.Kind.CLICK,
                context,
                0,
                1,
                9,
                5,
                false,
                (ctx, action) -> MenuConfirmation.Verdict.APPLIED);

        assertEquals(200L, pending.submittedTick());
        assertEquals(205L, pending.deadlineTick());
        assertTrue(pending.fromSamePlayer(context));
        assertFalse(pending.terminal());

        pending.finish(PendingMenuAction.Status.CONFIRMED_APPLIED, "服务端背包点击已确认");
        assertTrue(pending.terminal());
        assertEquals(PendingMenuAction.Status.CONFIRMED_APPLIED, pending.status());
        assertEquals("服务端背包点击已确认", pending.detail());
    }

    @Test
    void 服务端菜单操作端无需客户端屏幕即可见并安全处理边界收尾() {
        ServerBotMenuActions actions = new ServerBotMenuActions();
        ServerOnlyContext context = new ServerOnlyContext(10L);

        assertTrue(actions.ensureVisible(context));
        assertFalse(actions.hasPendingTransaction());
        actions.revokeForBoundary("测试收尾");
        actions.closeForTaskBoundary(context, 10, "测试收尾");
    }

    /** 仅实现服务端接口的最小上下文替身，不触碰任何客户端类。 */
    private static final class ServerOnlyContext implements PlayerContext {
        private final long tick;
        private final Object token = new Object();

        private ServerOnlyContext(long tick) {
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
