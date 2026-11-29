// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.interaction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.game.menu.MenuActions;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.player.PlayerInput;
import org.maiwithu.maicraft.game.player.StandingFacing;
import org.maiwithu.maicraft.game.world.KeepInventoryRule;

/**
 * 纯服务端游戏执行端离线单测：
 * 验证 {@link PlayerContext} 客户端默认方法回退、{@link PendingInteraction} 脱离客户端玩家类仍按
 * {@code gameTick()} 与双端玩家引用登记与结算，以及 {@link KeepInventoryRule#forServer} 实时读取规则。
 */
class ServerBotExecutionTest {

    @Test
    void 玩家上下文客户端方法默认安全返回空值与零刻() {
        MinimalServerContext context = new MinimalServerContext(42L);

        assertNull(context.localPlayer());
        assertNull(context.level());
        assertNull(context.connection());
        assertEquals(0L, context.clientTick());
        assertEquals(42L, context.gameTick());
        assertNull(context.player());
        assertNull(context.gameLevel());
        assertNull(context.deathFacts());
    }

    @Test
    void 待确认交互在纯服务端上下文下按逻辑刻记录期限与同玩家校验() {
        AtomicLong tick = new AtomicLong(100L);
        MinimalServerContext context = new MinimalServerContext(tick);
        PendingInteraction pending = new PendingInteraction(
                PendingInteraction.Kind.USE_ITEM,
                context,
                10,
                1,
                ctx -> InteractionConfirmation.Verdict.APPLIED,
                null,
                null);

        assertEquals(100L, pending.submittedTick());
        assertEquals(110L, pending.deadlineTick());
        assertTrue(pending.fromSamePlayer(context));
        assertFalse(pending.terminal());
        assertEquals(PendingInteraction.Status.PENDING, pending.status());

        pending.finish(PendingInteraction.Status.CONFIRMED_APPLIED, "服务端已确认");
        assertTrue(pending.terminal());
        assertEquals(PendingInteraction.Status.CONFIRMED_APPLIED, pending.status());
        assertEquals("服务端已确认", pending.detail());
    }

    @Test
    void 服务端死亡不掉落读端实时反映世界规则开关() {
        AtomicBoolean keepInventoryEnabled = new AtomicBoolean(false);
        KeepInventoryRule rule = KeepInventoryRule.forServer(keepInventoryEnabled::get);

        assertEquals(KeepInventoryRule.Reading.OFF, rule.read());

        keepInventoryEnabled.set(true);
        assertEquals(KeepInventoryRule.Reading.ON, rule.read());
    }

    /** 仅实现服务端公共接口的最小玩家上下文替身，不引用任何客户端类。 */
    private static final class MinimalServerContext implements PlayerContext {
        private final AtomicLong tick;
        private final Object token = new Object();

        private MinimalServerContext(long fixedTick) {
            this(new AtomicLong(fixedTick));
        }

        private MinimalServerContext(AtomicLong tick) {
            this.tick = tick;
        }

        @Override public Player player() { return null; }
        @Override public Level gameLevel() { return null; }
        @Override public Object sessionToken() { return token; }
        @Override public long gameTick() { return tick.get(); }
        @Override public PlayerInput input() { return null; }
        @Override public InteractionSender interactionSender() { return null; }
        @Override public MenuActions menuActions() { return null; }
        @Override public boolean isCurrent() { return true; }
        @Override public boolean canInteractThisTick() { return true; }
        @Override public boolean tryClaimInteraction() { return true; }
        @Override public StandingFacing standingFacing() { return new StandingFacing(); }
        @Override public long mainHandHeldSince() { return 0L; }
        @Override public long respawns() { return 0L; }
    }
}
