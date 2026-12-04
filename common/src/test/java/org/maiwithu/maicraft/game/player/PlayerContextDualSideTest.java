// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.player;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.game.interaction.InteractionSender;
import org.maiwithu.maicraft.game.menu.MenuActions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 双端角色上下文默认委托与宽化输入签名测试：确保新增双端接口零破坏且可独立覆写。 */
class PlayerContextDualSideTest {

    /** 只实现旧客户端方法的替身：用于验证新增双端默认方法完整委托回原入口。 */
    private static final class ClientStyleContext implements PlayerContext {
        long tick;
        int localPlayerCalls;
        int levelCalls;
        int connectionCalls;
        int clientTickCalls;

        @Override public LocalPlayer localPlayer() {
            localPlayerCalls++;
            return null;
        }

        @Override public ClientLevel level() {
            levelCalls++;
            return null;
        }

        @Override public ClientPacketListener connection() {
            connectionCalls++;
            return null;
        }

        @Override public PlayerInput input() {
            return null;
        }

        @Override public InteractionSender interactionSender() {
            return null;
        }

        @Override public MenuActions menuActions() {
            return null;
        }

        @Override public long clientTick() {
            clientTickCalls++;
            return tick;
        }

        @Override public boolean isCurrent() {
            return true;
        }

        @Override public boolean canInteractThisTick() {
            return true;
        }

        @Override public boolean tryClaimInteraction() {
            return true;
        }
    }

    /** 服务端风格上下文替身：仅覆写双端通用入口，不提供客户端专属对象。 */
    private static final class ServerStyleContext implements PlayerContext {
        private final Object token;
        private final long tick;

        ServerStyleContext(Object token, long tick) {
            this.token = token;
            this.tick = tick;
        }

        @Override public LocalPlayer localPlayer() {
            throw new AssertionError("服务端实现覆写双端入口后不应再回落到 localPlayer()");
        }

        @Override public Player player() {
            return null;
        }

        @Override public ClientLevel level() {
            throw new AssertionError("服务端实现覆写双端入口后不应再回落到 level()");
        }

        @Override public Level gameLevel() {
            return null;
        }

        @Override public ClientPacketListener connection() {
            throw new AssertionError("服务端实现覆写双端入口后不应再回落到 connection()");
        }

        @Override public Object sessionToken() {
            return token;
        }

        @Override public PlayerInput input() {
            return null;
        }

        @Override public InteractionSender interactionSender() {
            return null;
        }

        @Override public MenuActions menuActions() {
            return null;
        }

        @Override public long clientTick() {
            throw new AssertionError("服务端实现覆写双端入口后不应再回落到 clientTick()");
        }

        @Override public long gameTick() {
            return tick;
        }

        @Override public boolean isCurrent() {
            return true;
        }

        @Override public boolean canInteractThisTick() {
            return true;
        }

        @Override public boolean tryClaimInteraction() {
            return true;
        }
    }

    /** 仅记录宽化后调用次数的输入替身，验证 releaseAll(Player) 默认委托给 releaseAll()。 */
    private static final class RecordingInput implements PlayerInput {
        int releaseCalls;
        int haltCalls;
        Vec3 lastLookTarget;

        @Override public boolean automationOwnsControls() {
            return true;
        }

        @Override public void applyMovement(Movement movement, long requestTick) {}

        @Override public void requestLook(float yaw, float pitch, long requestTick) {}

        @Override public void clearLook() {}

        @Override public void releaseAll() {
            releaseCalls++;
        }

        @Override public void lookAt(Player player, Vec3 point) {
            lastLookTarget = point;
        }

        @Override public void halt(Player player) {
            haltCalls++;
        }
    }

    @Test
    void defaultDualSideMethodsDelegateToClientAccessors() {
        ClientStyleContext context = new ClientStyleContext();
        context.tick = 42L;

        // 默认双端方法按原客户端实现零破坏委托，不改变既有客户端行为。
        assertNull(context.player());
        assertNull(context.gameLevel());
        assertNull(context.sessionToken());
        assertEquals(42L, context.gameTick());
        assertEquals(1, context.localPlayerCalls);
        assertEquals(1, context.levelCalls);
        assertEquals(1, context.connectionCalls);
        assertEquals(1, context.clientTickCalls);
    }

    @Test
    void serverStyleContextOverridesDualSideEntriesWithoutTouchingClientAccessors() {
        Object serverSession = new Object();
        ServerStyleContext context = new ServerStyleContext(serverSession, 128L);

        // 服务端实现只覆写双端入口时，使用状态与死亡判断也经 player() 正常求值，不触发客户端方法。
        assertNull(context.player());
        assertNull(context.gameLevel());
        assertSame(serverSession, context.sessionToken());
        assertEquals(128L, context.gameTick());
        assertFalse(context.usingItem());
        assertFalse(context.isDeadOrDying());
    }

    @Test
    void playerInputWidenedMethodsAcceptGeneralPlayerAndDelegateReleaseAll() {
        RecordingInput input = new RecordingInput();
        Player generalPlayer = null;
        Vec3 target = new Vec3(1.5, 64.0, -2.5);

        input.lookAt(generalPlayer, target);
        input.halt(generalPlayer);
        input.releaseAll(generalPlayer);

        assertEquals(target, input.lastLookTarget);
        assertEquals(1, input.haltCalls);
        assertEquals(1, input.releaseCalls, "releaseAll(Player) 默认必须委托给 releaseAll()");
    }

    @Test
    void localPlayerInputIgnoresWidenedCallsWhenAutomationDoesNotOwnControls() {
        LocalPlayerInput input = new LocalPlayerInput();
        Player generalPlayer = null;

        // 自动化未接管控制权时，宽化后的定身与瞄准调用应安静返回，不抛空指针异常。
        input.halt(generalPlayer);
        input.lookAt(generalPlayer, new Vec3(0.0, 64.0, 0.0));
        input.releaseAll(generalPlayer);
        assertFalse(input.automationOwnsControls());
        assertTrue(PlayerInput.turnBudgetTicks(10.0) == PlayerInput.TURN_MIN_TICKS);
    }
}
