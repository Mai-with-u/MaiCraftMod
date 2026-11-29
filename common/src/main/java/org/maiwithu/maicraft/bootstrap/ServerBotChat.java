// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import org.maiwithu.maicraft.ability.chat.ReadsChatEcho;
import org.maiwithu.maicraft.ability.chat.SendsChatMessage;
import org.maiwithu.maicraft.game.ChatLog;
import org.maiwithu.maicraft.game.ReceivedChat;
import org.maiwithu.maicraft.game.interaction.ChatDraftScreen;
import org.maiwithu.maicraft.kernel.event.ChatEventLog;
import org.maiwithu.maicraft.server.bot.ServerBotPacketListener;
import org.maiwithu.maicraft.server.bot.ServerBotPlayer;

/**
 * 纯服务端角色的聊天收发与回显读端：
 * <ul>
 *   <li>普通聊天向同服全部玩家广播并写入本地 {@link ChatLog}（确认自己那条回显）；</li>
 *   <li>以 {@code /} 开头的命令按服务端角色自身权限交由服务端命令分发器执行，命令反馈经反馈监听回流；</li>
 *   <li>通过 {@link ServerBotPacketListener.FeedbackSink} 收集系统聊天、玩家聊天与动作栏提示并写入 {@link ChatEventLog}。</li>
 * </ul>
 */
final class ServerBotChat implements SendsChatMessage, ReadsChatEcho, ServerBotPacketListener.FeedbackSink {

    private final MinecraftServer server;
    private final Supplier<ServerBotPlayer> botSupplier;
    private final ChatLog chatLog = new ChatLog();
    private final ChatEventLog chatEvents;
    private volatile String lastActionBar = "";

    ServerBotChat(MinecraftServer server, Supplier<ServerBotPlayer> botSupplier, ChatEventLog chatEvents) {
        this.server = Objects.requireNonNull(server, "server");
        this.botSupplier = Objects.requireNonNull(botSupplier, "botSupplier");
        this.chatEvents = Objects.requireNonNull(chatEvents, "chatEvents");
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
            lastActionBar = text == null ? "" : text;
            return;
        }
        if (text == null || text.isBlank()) return;
        chatLog.shown(text);
        ReceivedChat.fromServer(text, false).ifPresent(chatEvents::append);
    }

    @Override
    public void onPlayerChat(UUID sender, Component content) {
        if (content == null) return;
        String text = content.getString();
        if (text == null || text.isBlank()) return;
        ServerBotPlayer self = botSupplier.get();
        UUID selfId = self == null ? null : self.getUUID();
        chatLog.shown(text);
        ServerPlayer speaker = sender == null ? null : server.getPlayerList().getPlayer(sender);
        String senderName = speaker == null ? null : speaker.getGameProfile().getName();
        boolean online = speaker != null;
        Double distance = measureDistance(self, speaker);
        Optional<ReceivedChat> recorded = ReceivedChat.fromPlayer(
                text, sender, senderName, online, distance, false, selfId);
        recorded.ifPresent(chatEvents::append);
    }

    @Override
    public void onActionBar(Component text) {
        if (text != null) {
            lastActionBar = text.getString();
        }
    }

    private static Double measureDistance(ServerBotPlayer self, ServerPlayer speaker) {
        if (self == null || speaker == null || self.serverLevel() != speaker.serverLevel()) {
            return null;
        }
        return (double) self.distanceTo(speaker);
    }
}
