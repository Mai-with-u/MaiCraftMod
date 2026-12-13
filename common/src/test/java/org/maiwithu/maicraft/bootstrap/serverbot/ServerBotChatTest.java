// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap.serverbot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderOwner;
import net.minecraft.network.chat.ChatType;
import net.minecraft.network.chat.ChatTypeDecoration;
import net.minecraft.network.chat.Component;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.interaction.ClientGameRefusals;
import org.maiwithu.maicraft.game.ReceivedChat;
import org.maiwithu.maicraft.game.interaction.OverlayMessages;
import org.maiwithu.maicraft.kernel.event.ChatEvent;
import org.maiwithu.maicraft.kernel.event.ChatEventLog;
import org.maiwithu.maicraft.kernel.event.CursorLog;

/**
 * 纯服务端聊天与动作栏缓冲离线测试：验证 {@link ServerBotChat} 对 {@code onActionBar} 与
 * {@code onSystemChat(..., overlay=true)} 的剩余刻数递减、过期清空与重复提示回满行为，
 * 别人发给角色的 /msg 私聊按私聊带发言人记入事件流、公屏与系统消息不受影响，
 * 以及接入 {@link ClientGameRefusals} 后的完整读取语义。
 */
class ServerBotChatTest {

    private static final UUID ALEX = UUID.fromString("8667ba71-b85a-4004-af54-457a9734eed7");

    @BeforeAll
    static void bootRegistries() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    /**
     * 消息类型键挂着"收到的私聊"这个原版编号的绑定类型：聊天类型在离线测试里拿不到真注册表，
     * 用独立 Holder 挂上同一个键，生产代码按键认私聊。
     */
    private static ChatType.Bound msgCommandIncoming() {
        Holder.Reference<ChatType> holder = Holder.Reference.createStandAlone(
                new HolderOwner<ChatType>() {}, ChatType.MSG_COMMAND_INCOMING);
        return new ChatType.Bound(holder, Component.literal("Alex"), Optional.empty());
    }

    /** 公屏聊天这种消息类型（"&lt;名字&gt; 原话"）。 */
    private static ChatType.Bound publicChatType() {
        ChatType chat = new ChatType(ChatTypeDecoration.withSender("chat.type.text"),
                ChatTypeDecoration.withSender("chat.type.text.narrate"));
        return new ChatType.Bound(Holder.direct(chat), Component.literal("Alex"), Optional.empty());
    }

    /** 最近记到的事件流里的一条收到的聊天；没有时测试直接失败。 */
    private static ReceivedChat lastChat(ChatEventLog chatEvents) {
        CursorLog.Page<ChatEvent> page;
        try {
            page = chatEvents.read(null, 0, 8, 0);
        } catch (InterruptedException interrupted) {
            throw new IllegalStateException(interrupted);
        }
        return page.events().getLast().chat();
    }

    @Test
    void 别人发给角色的私聊按私聊带发言人记入事件流() {
        ChatEventLog chatEvents = new ChatEventLog();
        ServerBotChat chat = new ServerBotChat(null, () -> null, chatEvents, () -> 0L);

        chat.onPlayerChat(ALEX, Component.literal("在吗"), msgCommandIncoming());

        ReceivedChat recorded = lastChat(chatEvents);
        assertEquals(ReceivedChat.Kind.PLAYER, recorded.kind());
        assertTrue(recorded.isPrivate(), "按消息类型认出的私聊要带 private 标志");
        assertEquals(ALEX, recorded.senderId(), "发言人 UUID 原样带给宿主");
        assertNull(recorded.sender(), "发言人不在服务端在线名单里时不编一个名字");
        assertFalse(recorded.senderOnline());
    }

    @Test
    void 公屏聊天不带私聊标志_没有消息类型时也不当私聊() {
        ChatEventLog chatEvents = new ChatEventLog();
        ServerBotChat chat = new ServerBotChat(null, () -> null, chatEvents, () -> 0L);

        chat.onPlayerChat(ALEX, Component.literal("大家好在"), publicChatType());
        // 包没带消息类型（测试替身或异常路径）时按公屏处理，不误标私聊。
        chat.onPlayerChat(ALEX, Component.literal("再来一句"), null);

        List<ChatEvent> events;
        try {
            events = chatEvents.read(null, 0, 8, 0).events();
        } catch (InterruptedException interrupted) {
            throw new IllegalStateException(interrupted);
        }
        assertEquals(2, events.size());
        assertFalse(events.get(0).chat().isPrivate());
        assertFalse(events.get(1).chat().isPrivate());
        assertEquals(ALEX, events.get(0).chat().senderId());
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
