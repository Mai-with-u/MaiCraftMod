// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.SharedConstants;
import net.minecraft.network.chat.Component;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.interaction.ClientGameRefusals;
import org.maiwithu.maicraft.game.interaction.OverlayMessages;
import org.maiwithu.maicraft.kernel.event.ChatEventLog;

/**
 * 纯服务端聊天与动作栏缓冲离线测试：验证 {@link ServerBotChat} 对 {@code onActionBar} 与
 * {@code onSystemChat(..., overlay=true)} 的剩余刻数递减、过期清空与重复提示回满行为，
 * 以及接入 {@link ClientGameRefusals} 后的完整读取语义。
 */
class ServerBotChatTest {

    @BeforeAll
    static void bootRegistries() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void 动作栏拒睡提示按刻递减并支持重复触发识别与自动过期() {
        AtomicLong tick = new AtomicLong(100L);
        ChatEventLog chatEvents = new ChatEventLog();
        ServerBotChat chat = new ServerBotChat(null, () -> null, chatEvents, tick::get);
        ClientGameRefusals refusals = new ClientGameRefusals(
                chat.actionBarSupplier(), List::of, tick::get, chatEvents);

        assertNull(refusals.shownMessage());

        // 原版睡床拒绝通过系统消息 overlay=true 下发动作栏。
        chat.onSystemChat(Component.literal("你只能在夜间或雷暴中入眠"), true);
        OverlayMessages.Shown first = refusals.shownMessage();
        assertNotNull(first);
        assertEquals("你只能在夜间或雷暴中入眠", first.text());
        assertEquals(ServerBotChat.ACTION_BAR_DURATION_TICKS, first.ticksLeft());
        assertEquals("你只能在夜间或雷暴中入眠", chat.lastActionBar());

        // 经过 15 刻后剩余显示刻数随之递减，不是新提示。
        tick.set(115L);
        chat.tick(115L);
        OverlayMessages.Shown later = refusals.shownMessage();
        assertNotNull(later);
        assertEquals(ServerBotChat.ACTION_BAR_DURATION_TICKS - 15, later.ticksLeft());
        assertFalse(later.newerThan(first));

        // 同一句拒绝再次由独立动作栏包下发时，剩余刻数跳回满格，newerThan 判为新提示。
        chat.onActionBar(Component.literal("你只能在夜间或雷暴中入眠"));
        OverlayMessages.Shown repeated = refusals.shownMessage();
        assertNotNull(repeated);
        assertEquals(ServerBotChat.ACTION_BAR_DURATION_TICKS, repeated.ticksLeft());
        assertTrue(repeated.newerThan(later));

        // 经过完整 60 刻后动作栏提示自动过期清空，不再误伤后续判断。
        long expiredTick = 115L + ServerBotChat.ACTION_BAR_DURATION_TICKS;
        tick.set(expiredTick);
        chat.tick(expiredTick);
        assertNull(refusals.shownMessage());
        assertTrue(refusals.latestMessage().isEmpty());
    }
}
