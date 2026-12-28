// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.serverlink;

import com.google.gson.JsonObject;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.concurrent.ConcurrentLinkedQueue;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import org.maiwithu.maicraft.network.CharacterReachTolerance;
import org.maiwithu.maicraft.network.ProtocolJson;

/**
 * 和服务端 MaiCraft 通信的客户端一侧运行时：绑定当前连接、推进握手与请求、接收服务端确认。
 * 由启动的客户端部分创建；加载器把入服、网络信封与断线事件转交给这里，自己不写业务。
 * 当前连接完成服务端确认之前不开放游戏能力；换服务器后旧确认不算数，必须重新握手。
 */
public final class ServerLinkSession {
    /** 世界状态只读增量同步操作编号，与服务端注册口径一致。 */
    public static final String WORLD_STATE_SYNC_OPERATION = "world_state.sync";
    /** 世界状态写入推送操作编号，与服务端注册口径一致。 */
    public static final String WORLD_STATE_PUSH_OPERATION = "world_state.push";
    /** 登录角色自己的开箱与夜休经验，单独协商，旧服务端继续只用本地经验。 */
    public static final String EXPERIENCE_OPERATION = "world_state.experience";
    /** 补传开箱、夜休与扩展动作尝试时，也必须能保留每次尝试实际花费的时间、损耗与结局。 */
    public static final int EXPERIENCE_VERSION = 3;
    /** 登录角色的未完成目标仅在本人交接时传送。 */
    public static final String GOALS_OPERATION = "world_state.goals";
    public static final int GOALS_VERSION = 1;
    /** 世界状态同步协议版本。 */
    public static final int WORLD_STATE_SYNC_VERSION = 1;
    // Replay Mod / ReForgedPlay 回放使用 Netty 嵌入式通道，远端地址类名为 EmbeddedSocketAddress，不引用包外内部类型名。
    private static final String EMBEDDED_SOCKET_ADDRESS = "io.netty.channel.embedded.EmbeddedSocketAddress";

    private final RequestRouter router;
    private final ReceivedConfirmations confirmations = new ReceivedConfirmations();
    private final ReceivedInteractions interactions = new ReceivedInteractions();
    private final ConcurrentLinkedQueue<Runnable> callbacks = new ConcurrentLinkedQueue<>();
    private long tick;
    private long connectionRevision = -1;
    private long bindingRevision = -1;
    private ClientPacketListener connection;
    private LocalPlayer boundPlayer;
    private String boundDimension;
    /** 名单拒绝提示这个连接只发一次；重进服或换服务器时重置。 */
    private boolean stayNoticeShown;

    public ServerLinkSession(LinkTransport transport) {
        this(transport, () -> requireClientThread(Minecraft.getInstance()));
    }

    // 离线验证复用正式连接的注册和发送路径，只有游戏主线程检查由调用方提供。
    ServerLinkSession(LinkTransport transport, Runnable checkThread) {
        this.router = new RequestRouter(transport::available,
                envelope -> { transport.send(envelope); return true; },
                checkThread, this::enqueue, (request, send) -> {
                    // 路由已核对角色控制权和本刻额度，通过后实际发出写入请求，等服务器确认。
                    send.run();
                    return true;
                });
        // 角色距离容差随每次入服握手自动协商：新服务端在欢迎包里开启，旧服务端未报时自动退回原版余量。
        this.router.register(new ClientOperation(
                CharacterReachTolerance.OPERATION, CharacterReachTolerance.VERSION, false));
        // 世界状态双端增量同步：多人服握手确认并支持该操作时自动拉取与推送，旧服务端未报时静默退回本地库。
        this.router.register(new ClientOperation(
                WORLD_STATE_SYNC_OPERATION, WORLD_STATE_SYNC_VERSION, false));
        this.router.register(new ClientOperation(
                WORLD_STATE_PUSH_OPERATION, WORLD_STATE_SYNC_VERSION, true));
        this.router.register(new ClientOperation(EXPERIENCE_OPERATION, EXPERIENCE_VERSION, true));
        this.router.register(new ClientOperation(GOALS_OPERATION, GOALS_VERSION, true));
    }

    /** 本次连接握手确认的服务端交互距离余量（格）：新服务端返回 2.0 格，未握手或旧服务端返回原版 1.0 格。 */
    public double serverReachPadding() {
        return router.serverReachPadding();
    }

    /** 客户端要登记的操作清单必须在入服前完成；启动时在这里登记。 */
    public RequestRouter router() { return router; }

    /** 收到的服务端确认，供许可与保护、交互确认读取。 */
    public ReceivedConfirmations confirmations() { return confirmations; }

    /** 收到的别人操作方块的通知，供感知观察者读成"别人动了手"的事件。 */
    public ReceivedInteractions receivedInteractions() { return interactions; }

    /** 当前连接完成服务端握手后才算数；旧连接的确认不能带到另一台服务器。 */
    public boolean serverConfirmed() { return router.serverConfirmed(); }

    /** 服务端迟迟没有完成握手；为真时按握手处境处置：名单拒绝留在服务器等准入，其余断开并提示安装。 */
    public boolean confirmationExpired() { return router.serverConfirmationExpired(); }

    /** 和服务端 MaiCraft 握手到哪一步、没握手好的原因；只读，给调试面板说清"服务端那边怎么了"。 */
    public ServerCapabilityState capabilities() { return router.session().capabilities; }

    /**
     * 当前客户端连接是否属于本地离线回放。
     * 单人存档与局域网主机有内置服务端必须正常握手；没有内置服务端时，本地内存通道、Netty 嵌入式通道，
     * 或既无服务器列表条目又不是真实网络套接字地址的连接，属于离线回放（没有真实服务器），保持客户端静默。
     */
    public static boolean isOfflineReplay(Minecraft minecraft) {
        if (minecraft == null) return false;
        ClientPacketListener listener = minecraft.getConnection();
        if (listener == null) return false;
        Connection network = listener.getConnection();
        if (network == null || !network.isConnected()) return false;
        return isOfflineReplayConnection(
                minecraft.hasSingleplayerServer(),
                minecraft.getCurrentServer() != null,
                network.isMemoryConnection(),
                network.getRemoteAddress());
    }

    // 只按传输层通道与内置服状态区分真实服务器和离线回放：真实多人服和局域网客机均走 IP 套接字，不会命中；
    // 单人世界与局域网主机由 hasSingleplayerServer() 放行并继续要求服务端确认。
    static boolean isOfflineReplayConnection(boolean hasSingleplayerServer, boolean hasServerEntry,
                                             boolean memoryConnection, SocketAddress remoteAddress) {
        if (hasSingleplayerServer) return false;
        if (memoryConnection) return true;
        if (remoteAddress == null || EMBEDDED_SOCKET_ADDRESS.equals(remoteAddress.getClass().getName())) {
            return true;
        }
        return !hasServerEntry && !(remoteAddress instanceof InetSocketAddress);
    }

    /** 每个客户端刻结束调用：跟随当前连接与世界绑定会话，推进握手、分发与核对。 */
    public void tick(Minecraft minecraft) {
        requireClientThread(minecraft);
        tick++;
        var current = minecraft.getConnection();
        boolean offlineReplay = isOfflineReplay(minecraft);
        // 离线回放没有真实服务端：保持未绑定状态，不发送 hello、不计时超时，也不踢断回放观看。
        if (minecraft.player == null || minecraft.level == null || current == null
                || !current.getConnection().isConnected() || offlineReplay) {
            boundPlayer = null;
            connection = null;
            connectionRevision = -1;
            bindingRevision = -1;
            router.disconnect(offlineReplay ? ServerCapabilityState.OFFLINE_REPLAY : "disconnected");
        } else {
            // 同维度重生也会换掉玩家实体，服务端已撤销旧会话。新实体只重绑一次，避免每刻抛弃还没回来的欢迎包。
            var dimension = minecraft.level.dimension().location().toString();
            if (connection != current || boundPlayer != minecraft.player || !dimension.equals(boundDimension)) {
                // 只有真换了连接才换会话身份；同一连接换维度只换绑定，已经确认的握手照旧有效。
                if (connection != current) {
                    connection = current;
                    connectionRevision++;
                    stayNoticeShown = false;
                }
                boundPlayer = minecraft.player;
                boundDimension = dimension;
                bindingRevision++;
                router.bind(connectionRevision, bindingRevision, dimension, 0, true, tick);
            }
        }
        for (int i = 0; i < 256; i++) {
            Runnable callback = callbacks.poll();
            if (callback == null) break;
            callback.run();
        }
        router.observe(tick);
        if (connection != null) {
            // 白名单变动的本地提示：加进白名单重新握手成功、移出白名单停用，各说一句，只发到自己的聊天栏。
            ServerLinkNotice notice = router.session().pollLocalNotice();
            if (notice != null) minecraft.player.displayClientMessage(Component.literal(notice.message()), false);
            // 通道声明可能晚于入服事件，因此等待真实欢迎包；迟迟未确认时按判断处置：
            // 名单拒绝留在服务器提示一句等准入，其余断开并让服主安装 MaiCraft，普通玩家客户端不受影响。
            if (router.serverConfirmationExpired()) {
                var decision = ConfirmationTimeoutDecision.of(router.session().capabilities.whitelistDenied());
                if (decision == ConfirmationTimeoutDecision.DISCONNECT_TO_ASK_INSTALL) {
                    connection.getConnection().disconnect(Component.literal(decision.message()));
                } else if (!stayNoticeShown) {
                    // 名单拒绝只提示一次；服主加名单后会重新握手接入，另有接入提示，不刷屏。
                    stayNoticeShown = true;
                    minecraft.player.displayClientMessage(Component.literal(decision.message()), false);
                }
            }
        }
        router.dispatch(true);
    }

    /** 加载器在收到服务端信封时调用；解析后转交客户端线程处理。 */
    public void received(Minecraft minecraft, String json) {
        requireClientThread(minecraft);
        // 离线回放可能回放出录制时录下的旧下行信封：直接忽略，避免历史确认或规则改变污染当前客户端状态。
        if (isOfflineReplay(minecraft)) return;
        JsonObject envelope;
        try { envelope = ProtocolJson.decode(json); }
        catch (RuntimeException malformed) { return; }
        enqueue(() -> {
            String kind = ServerCapabilityState.text(envelope, "kind");
            if (kind.equals("confirmation")) {
                confirmations.receive(envelope);
                return;
            }
            if (kind.equals("interaction")) {
                interactions.receive(envelope);
                return;
            }
            router.receive(envelope, connectionRevision);
        });
    }

    /** 加载器在玩家离开世界时调用：清掉这次服务器已确认的证据，下一台服务器重新握手。 */
    public void disconnected(Minecraft minecraft) {
        requireClientThread(minecraft);
        router.disconnect();
        boundPlayer = null;
        connection = null;
        connectionRevision = -1;
        bindingRevision = -1;
    }

    private void enqueue(Runnable callback) { callbacks.add(callback); }

    private static void requireClientThread(Minecraft minecraft) {
        if (minecraft == null || !minecraft.isSameThread())
            throw new IllegalStateException("server link is client-thread only");
    }
}
