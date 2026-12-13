// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap.serverbot;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

import net.minecraft.network.chat.ChatType;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import org.maiwithu.maicraft.ability.chat.ReadsChatEcho;
import org.maiwithu.maicraft.ability.chat.SendsChatMessage;
import org.maiwithu.maicraft.game.ChatLog;
import org.maiwithu.maicraft.game.ReceivedChat;
import org.maiwithu.maicraft.game.interaction.ChatDraftScreen;
import org.maiwithu.maicraft.game.interaction.OverlayMessages;
import org.maiwithu.maicraft.kernel.event.ChatEventLog;
import org.maiwithu.maicraft.server.bot.ServerBotPacketListener;
import org.maiwithu.maicraft.server.bot.ServerBotPlayer;

/**
 * 纯服务端角色的聊天收发与回显读取接口：
 * <ul>
 *   <li>普通聊天向同服全部玩家广播并写入本地 {@link ChatLog}（确认自己那条回显）；</li>
 *   <li>以 {@code /} 开头的命令按服务端角色自身权限交由服务端命令分发器执行，命令反馈经反馈监听回流；</li>
 *   <li>通过 {@link ServerBotPacketListener.FeedbackSink} 收集系统聊天、玩家聊天与动作栏提示并写入 {@link ChatEventLog}，
 *       同时按原版动作栏持续刻数维护带剩余刻数的 {@link OverlayMessages.Shown} 供拒睡等判断读取。</li>
 * </ul>
 */
final class ServerBotChat implements SendsChatMessage, ReadsChatEcho, ServerBotPacketListener.FeedbackSink {

    /** 原版动作栏提示默认显示刻数（3 秒），每过一刻减一，同一提示重发时重新回满。 */
    static final int ACTION_BAR_DURATION_TICKS = 60;

    private record ActionBarEntry(String text, long shownAtTick) {}

    private final MinecraftServer server;
    private final Supplier<ServerBotPlayer> botSupplier;
    private final ChatLog chatLog = new ChatLog();
    private final ChatEventLog chatEvents;
    private final LongSupplier tickClock;
    private volatile String lastActionBar = "";
    private volatile ActionBarEntry activeActionBar;
    private volatile long lastTick;

    ServerBotChat(MinecraftServer server, Supplier<ServerBotPlayer> botSupplier, ChatEventLog chatEvents) {
        this(Objects.requireNonNull(server, "server"), botSupplier, chatEvents, server::getTickCount);
    }

    ServerBotChat(MinecraftServer server, Supplier<ServerBotPlayer> botSupplier,
                  ChatEventLog chatEvents, LongSupplier tickClock) {
        this.server = server;
        this.botSupplier = Objects.requireNonNull(botSupplier, "botSupplier");
        this.chatEvents = Objects.requireNonNull(chatEvents, "chatEvents");
        this.tickClock = Objects.requireNonNull(tickClock, "tickClock");
        this.lastTick = this.tickClock.getAsLong();
    }

    /** 服务端无客户端聊天草稿框，提供安全空实现配合非逐字模式直接提交。 */
    static ChatDraftScreen noDraftScreen() {
        return new ChatDraftScreen() {
            @Override public boolean show(String draft) { return true; }
            @Override public boolean showing() { return false; }
            @Override public void close() {}
        };
    }

    /** 最近一次收到的动作栏提示语；尚未收到时为空串。 */
    String lastActionBar() {
        return lastActionBar;
    }

    /**
     * 每服务端刻推进动作栏计时：同步最新刻号并在显示期限耗尽时清空过期的动作栏提示，
     * 避免旧提示语跨多分钟被后续睡床或交互误当新拒绝。
     */
    void tick(long gameTick) {
        lastTick = gameTick;
        ActionBarEntry entry = activeActionBar;
        if (entry != null && remainingTicks(entry, gameTick) <= 0) {
            activeActionBar = null;
        }
    }

    /**
     * 返回此刻正在显示的动作栏提示及剩余显示刻数；未显示或已过期时返回 {@code null}。
     * 同文本再次收到时剩余刻数重新回满，使 {@link OverlayMessages.Shown#newerThan} 能识别重复拒绝。
     */
    OverlayMessages.Shown shownActionBar() {
        ActionBarEntry entry = activeActionBar;
        if (entry == null) {
            return null;
        }
        long now = currentTick();
        int remaining = remainingTicks(entry, now);
        if (remaining <= 0) {
            activeActionBar = null;
            return null;
        }
        return new OverlayMessages.Shown(entry.text(), remaining);
    }

    /** 动作栏提示提供器：供游戏拒绝读取接口与睡觉任务直接订阅。 */
    Supplier<OverlayMessages.Shown> actionBarSupplier() {
        return this::shownActionBar;
    }

    @Override
    public boolean send(String message) {
        if (message == null || message.isBlank()) return false;
        ServerBotPlayer bot = botSupplier.get();
        if (bot == null || bot.isRemoved()) return false;
        // 以 / 开头视为游戏命令：按角色自身权限交给服务端裁决，反馈会回流到 onSystemChat。
        if (message.startsWith("/")) {
            server.getCommands().performPrefixedCommand(bot.createCommandSourceStack(), message);
            return true;
        }
        // 普通公屏聊天：按原版聊天格式广播给同服在线玩家并记入服务端日志，同时登记本角色自己的回显确认。
        Component formatted = Component.translatable("chat.type.text",
                bot.getDisplayName(), Component.literal(message));
        server.sendSystemMessage(formatted);
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (!player.getUUID().equals(bot.getUUID())) {
                player.sendSystemMessage(formatted, false);
            }
        }
        chatLog.shown("<" + bot.getGameProfile().getName() + "> " + message);
        return true;
    }

    @Override
    public boolean appearsInChat(String message) {
        return chatLog.showedUp(message);
    }

    @Override
    public long mark() {
        return chatLog.mark();
    }

    @Override
    public List<String> shownSince(long mark) {
        return chatLog.shownSince(mark);
    }

    @Override
    public void onSystemChat(Component content, boolean overlay) {
        if (content == null) return;
        String text = content.getString();
        if (overlay) {
            recordActionBar(text);
            return;
        }
        if (text == null || text.isBlank()) return;
        chatLog.shown(text);
        ReceivedChat.fromServer(text, false).ifPresent(chatEvents::append);
    }

    @Override
    public void onPlayerChat(UUID sender, Component content, ChatType.Bound chatType) {
        if (content == null) return;
        String text = content.getString();
        if (text == null || text.isBlank()) return;
        ServerBotPlayer self = botSupplier.get();
        UUID selfId = self == null ? null : self.getUUID();
        chatLog.shown(text);
        ServerPlayer speaker = sender == null || server == null ? null : server.getPlayerList().getPlayer(sender);
        String senderName = speaker == null ? null : speaker.getGameProfile().getName();
        boolean online = speaker != null;
        Double distance = measureDistance(self, speaker);
        // 别人用 /msg 发给角色的私聊按"收到的私聊"这种消息类型下发，与客户端模式的判法同源；
        // 别人之间互发的私聊不会进角色的环回连接，角色自己发出的私聊回显由发言人 UUID 等于自己滤掉。
        boolean isPrivate = chatType != null
                && ChatType.MSG_COMMAND_INCOMING.equals(chatType.chatType().unwrapKey().orElse(null));
        Optional<ReceivedChat> recorded = ReceivedChat.fromPlayer(
                text, sender, senderName, online, distance, isPrivate, selfId);
        recorded.ifPresent(chatEvents::append);
    }

    @Override
    public void onActionBar(Component text) {
        if (text != null) {
            recordActionBar(text.getString());
        }
    }

    private void recordActionBar(String text) {
        String normalized = text == null ? "" : text;
        lastActionBar = normalized;
        if (normalized.isBlank()) {
            activeActionBar = null;
            return;
        }
        // 新收到动作栏提示时按当前游戏刻重新记满 60 刻，便于区分连续两次相同的拒睡提示。
        activeActionBar = new ActionBarEntry(normalized, currentTick());
    }

    private long currentTick() {
        long clocked = tickClock.getAsLong();
        return Math.max(clocked, lastTick);
    }

    private static int remainingTicks(ActionBarEntry entry, long nowTick) {
        long elapsed = Math.max(0L, nowTick - entry.shownAtTick());
        if (elapsed >= ACTION_BAR_DURATION_TICKS) {
            return 0;
        }
        return (int) (ACTION_BAR_DURATION_TICKS - elapsed);
    }

    private static Double measureDistance(ServerBotPlayer self, ServerPlayer speaker) {
        if (self == null || speaker == null || self.serverLevel() != speaker.serverLevel()) {
            return null;
        }
        return (double) self.distanceTo(speaker);
    }
}
