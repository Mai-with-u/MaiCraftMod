// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.server.bot;

import io.netty.channel.embedded.EmbeddedChannel;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import net.minecraft.network.Connection;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.PacketListener;
import net.minecraft.network.PacketSendListener;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import org.jetbrains.annotations.Nullable;

/**
 * 服务端角色专用的环回连接：不建立真实网络套接字，安全吞掉全部下行写出与协议管线配置，
 * 同时挂载嵌入式 Netty 通道保证加载器与第三方模组读取通道属性时不触发空指针。
 */
public class ServerBotConnection extends Connection {
    private static final SocketAddress LOOPBACK_ADDRESS = InetSocketAddress.createUnresolved("127.0.0.1", 0);

    private final EmbeddedChannel embeddedChannel;
    private volatile boolean closed;
    private volatile @Nullable PacketListener activeListener;
    private volatile @Nullable DisconnectionDetails closedDetails;

    /** 创建服务端方向的环回连接，并挂载嵌入式通道使底层连接对象处于可用状态。 */
    public ServerBotConnection() {
        super(PacketFlow.SERVERBOUND);
        // 挂载嵌入式通道并显式触发 channelActive，让父类持有的 channel 字段非空，避免加载器读取通道属性时报错。
        this.embeddedChannel = new EmbeddedChannel();
        this.embeddedChannel.config().setAutoRead(false);
        this.embeddedChannel.pipeline().addLast("maicraft_bot_connection", this);
        this.embeddedChannel.pipeline().fireChannelActive();
    }

    /** 协议切换时只记录最新的包监听器，不往无编解码器的嵌入式管线里安装协议处理器。 */
    @Override
    public <T extends PacketListener> void setupInboundProtocol(ProtocolInfo<T> protocol, T listener) {
        this.activeListener = listener;
    }

    /** 服务端角色没有远端套接字，出站协议切换直接安全忽略。 */
    @Override
    public void setupOutboundProtocol(ProtocolInfo<?> protocol) {
        // 环回连接不需要网络编码管线。
    }

    /** 记录初始监听器，便于外部通过 getPacketListener 查询当前绑定的服务端包监听器。 */
    @Override
    public void setListenerForServerboundHandshake(PacketListener listener) {
        this.activeListener = listener;
    }

    /** 安全吞掉下行发包，避免向无真实远端的嵌入式通道堆积待写缓冲。 */
    @Override
    public void send(Packet<?> packet) {
        // 下行包由 ServerBotPacketListener 优先拦截需要观察的消息，到达连接层的直接丢弃。
    }

    /** 安全吞掉带回调的下行发包。 */
    @Override
    public void send(Packet<?> packet, @Nullable PacketSendListener listener) {
        // 环回连接不做网络写出，直接安全忽略。
    }

    /** 安全吞掉带刷写标志的下行发包。 */
    @Override
    public void send(Packet<?> packet, @Nullable PacketSendListener listener, boolean flush) {
        // 环回连接不做网络写出，直接安全忽略。
    }

    @Override
    public void flushChannel() {
        // 无实际发送队列需要冲刷。
    }

    @Override
    public void tick() {
        // 服务端角色的每刻驱动由 ServerBotPlayer 与 ServerBotRoster 统一控制，不依赖网络线程轮询。
    }

    @Override
    public void setReadOnly() {
        // 环回连接不读套接字，无需切换只读。
    }

    @Override
    public void setupCompression(int threshold, boolean validateDecompressed) {
        // 环回连接不做压缩编解码。
    }

    @Override
    public void handleDisconnection() {
        // 断开收尾由 ServerBotRoster 同步完成，不走网络层的延迟断开处理。
    }

    /** 标记环回连接关闭并释放嵌入式通道，不向外抛异常。 */
    @Override
    public void disconnect(Component reason) {
        disconnect(new DisconnectionDetails(reason));
    }

    /** 标记环回连接关闭、记录断开详情并释放嵌入式通道。 */
    @Override
    public void disconnect(DisconnectionDetails details) {
        if (this.closed) {
            return;
        }
        this.closed = true;
        this.closedDetails = details;
        if (this.embeddedChannel.isOpen()) {
            this.embeddedChannel.close();
        }
    }

    @Override
    public boolean isConnected() {
        return !this.closed && this.embeddedChannel.isOpen();
    }

    @Override
    public boolean isConnecting() {
        return false;
    }

    @Override
    public boolean isMemoryConnection() {
        return true;
    }

    @Override
    public SocketAddress getRemoteAddress() {
        return LOOPBACK_ADDRESS;
    }

    @Override
    public String getLoggableAddress(boolean logIps) {
        return "server-bot";
    }

    @Override
    public @Nullable PacketListener getPacketListener() {
        PacketListener listener = this.activeListener;
        return listener != null ? listener : super.getPacketListener();
    }

    @Override
    public @Nullable DisconnectionDetails getDisconnectionDetails() {
        DisconnectionDetails details = this.closedDetails;
        return details != null ? details : super.getDisconnectionDetails();
    }

    /** 返回当前环回连接是否已经关闭。 */
    public boolean isClosed() {
        return this.closed;
    }
}
