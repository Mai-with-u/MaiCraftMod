// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.server.bot;

import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;
import net.minecraft.network.Connection;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.PacketSendListener;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundPlayerChatPacket;
import net.minecraft.network.protocol.game.ClientboundSetActionBarTextPacket;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.jetbrains.annotations.Nullable;

/**
 * 服务端角色的协议监听端：吞掉仅用于客户端画面渲染的下行网络包，
 * 同时拦截系统聊天、玩家聊天与动作栏提示三类反馈包并回调给监听器，
 * 让纯服务端模式下的角色同样能收到聊天消息与原版/模组的拒绝提示语。
 */
public class ServerBotPacketListener extends ServerGamePacketListenerImpl {

    /**
     * 服务端角色消息反馈接收口：按包类型接收系统聊天、玩家聊天与动作栏提示。
     */
    public interface FeedbackSink {
        /** 收到系统聊天包；overlay 为 true 时表示显示在动作栏的系统提示（如不能在此时睡觉）。 */
        default void onSystemChat(Component content, boolean overlay) {}

        /** 收到其他玩家或角色发出的玩家聊天包。 */
        default void onPlayerChat(UUID sender, Component content) {}

        /** 收到独立的动作栏标题提示包。 */
        default void onActionBar(Component text) {}
    }

    /** 什么都不做的默认空监听器，避免未挂接事件系统时产生空判断分支。 */
    public static final FeedbackSink NO_OP_FEEDBACK = new FeedbackSink() {};

    private volatile FeedbackSink feedbackSink;
    private volatile @Nullable Consumer<Component> onDisconnectRequested;
    private volatile boolean disconnected;

    /** 为指定服务端角色创建监听端，并立即绑定其当前的反馈监听器。 */
    public ServerBotPacketListener(MinecraftServer server, Connection connection,
                                   ServerBotPlayer player, CommonListenerCookie cookie) {
        super(server, connection, player, cookie);
        this.feedbackSink = player.feedbackSink();
    }

    /** 替换消息反馈监听器；传入 null 时回退到空监听器。 */
    public void setFeedbackSink(@Nullable FeedbackSink sink) {
        this.feedbackSink = sink == null ? NO_OP_FEEDBACK : sink;
    }

    /** 登记被动断开时的收尾回调（例如被管理员 /kick 或服务器关闭触发断开）。 */
    public void setOnDisconnectRequested(@Nullable Consumer<Component> callback) {
        this.onDisconnectRequested = callback;
    }

    /**
     * 按下行包类型分发聊天与动作栏反馈；无关渲染包直接返回 false 供调用方吞掉。
     * 拆为纯静态分派方法，便于离线单元测试直接验证三类包的拦截语义。
     */
    public static boolean dispatchFeedback(@Nullable Packet<?> packet, @Nullable FeedbackSink sink) {
        if (packet == null || sink == null) {
            return false;
        }
        // 系统消息与大部分原版拒绝提示（如床边有怪、不能在此时睡觉）走 ClientboundSystemChatPacket。
        if (packet instanceof ClientboundSystemChatPacket systemChat) {
            sink.onSystemChat(systemChat.content(), systemChat.overlay());
            return true;
        }
        // 玩家聊天优先取未签名装饰文本，没有时回退到签名正文里的原始字符串。
        if (packet instanceof ClientboundPlayerChatPacket playerChat) {
            Component text = playerChat.unsignedContent();
            if (text == null) {
                text = Component.literal(playerChat.body().content());
            }
            sink.onPlayerChat(playerChat.sender(), text);
            return true;
        }
        // 独立的动作栏提示（如 /title actionbar 或模组提示条）单独回调。
        if (packet instanceof ClientboundSetActionBarTextPacket actionBar) {
            sink.onActionBar(actionBar.text());
            return true;
        }
        return false;
    }

    /** 拦截下行包：聊天与动作栏交给反馈监听器，其余渲染同步包安全吞掉。 */
    @Override
    public void send(Packet<?> packet) {
        dispatchFeedback(packet, this.feedbackSink);
    }

    /** 拦截带发送回调的下行包：只分发聊天与动作栏，其余渲染包安全吞掉。 */
    @Override
    public void send(Packet<?> packet, @Nullable PacketSendListener listener) {
        dispatchFeedback(packet, this.feedbackSink);
    }

    /** 服务端角色不经客户端连接保活超时与防飞行计时踢人，每刻只同步基础位置基线。 */
    @Override
    public void tick() {
        resetPosition();
    }

    /** 服务端主动要求踢出或停服断开时，关闭环回连接并通知名册收尾。 */
    @Override
    public void disconnect(Component reason) {
        disconnect(new DisconnectionDetails(Objects.requireNonNull(reason, "reason")));
    }

    /** 同步标记断开并触发回调，不等待网络写出完成。 */
    @Override
    public void disconnect(DisconnectionDetails details) {
        if (this.disconnected) {
            return;
        }
        this.disconnected = true;
        this.connection.disconnect(details);
        Consumer<Component> callback = this.onDisconnectRequested;
        if (callback != null) {
            callback.accept(details.reason());
        }
    }

    @Override
    public boolean isAcceptingMessages() {
        return !this.disconnected && this.connection.isConnected();
    }

    /** 主动关闭底层的环回连接，不触发被动踢出回调，用于正常下线与原子交接收尾。 */
    public void closeLoopback() {
        this.disconnected = true;
        this.connection.disconnect(Component.literal("server_bot_offline"));
    }
}
