// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.serverlink;

import com.google.gson.JsonObject;
import java.util.Collection;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import org.maiwithu.maicraft.network.ServerProtocolDispatcher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 在客户端线程完成能力协商和控制许可续订，不重放任何业务操作。 */
final class ServerSessionConnection {
    private static final Logger LOG = LoggerFactory.getLogger(ServerSessionConnection.class);
    private static final long RETRY_TICKS = 100;
    final ServerCapabilityState capabilities = new ServerCapabilityState();
    final BooleanSupplier available;
    final Predicate<JsonObject> sender;
    long connection = -1;
    long binding = -1;
    String dimension = "";
    String nonce = "";
    long authority;
    long wireGeneration;
    boolean allowed;
    boolean acknowledged;
    long helloDeadline;
    long controlRetryTick;
    int controlAttempts;
    long observedTick, lastScopeActivityTick;
    // 新连接最多等待十秒确认服主已安装 MaiCraft；换维度和会话续期沿用同一连接的确认。
    private long serverConfirmationDeadline;
    private boolean serverConfirmed;
    /** 服主刚把这个号加进 MaiCraft 白名单：下一刻重新握手。 */
    private boolean rehello;
    /** 这次握手是加名单后的重新握手：欢迎包握手成功时提示一句接入，正常入服的握手不提示。 */
    private boolean rehelloHandshake;
    /** 白名单变动后待发给玩家本人的提示；取走即清。 */
    private ServerLinkNotice localNotice;

    ServerSessionConnection(BooleanSupplier available, Predicate<JsonObject> sender) {
        this.available = available;
        this.sender = sender;
    }

    void bind(long connection, long binding, String dimension, long authority, boolean allowed,
              long tick, Collection<ClientOperation> operations) {
        // 换连接或实体时不沿用上一条连接尚未送出的白名单通知。
        rehello = false;
        observedTick = lastScopeActivityTick = tick;
        if (this.connection == connection) close();
        else {
            serverConfirmed = false;
            serverConfirmationDeadline = tick + 200;
            // 换了连接不带上一台服务器的名单变动提示；同一连接换维度与续订不重置。
            localNotice = null;
            rehelloHandshake = false;
        }
        this.connection = connection;
        this.binding = binding;
        this.dimension = dimension;
        this.authority = authority;
        this.allowed = allowed;
        wireGeneration = 0;
        acknowledged = false;
        nonce = UUID.randomUUID().toString();
        capabilities.reset(ServerCapabilityState.State.UNCONFIRMED, "channel_unavailable");
        if (available.getAsBoolean()) hello(tick, operations);
    }

    private void hello(long tick, Collection<ClientOperation> operations) {
        JsonObject envelope = new JsonObject();
        envelope.addProperty("kind", "hello");
        envelope.addProperty("bootstrap", 1);
        envelope.addProperty("clientNonce", nonce);
        envelope.addProperty("controlGeneration", wireGeneration);
        JsonObject versions = new JsonObject();
        operations.forEach(operation -> versions.addProperty(operation.id(), operation.version()));
        envelope.add("features", versions);
        capabilities.reset(ServerCapabilityState.State.NEGOTIATING, "awaiting_welcome");
        helloDeadline = tick + 100;
        if (!send(envelope)) capabilities.reset(ServerCapabilityState.State.UNCONFIRMED, "hello_not_sent");
    }

    void tick(long tick, Collection<ClientOperation> operations) {
        observedTick = tick;
        if (connection < 0) return;
        if (!available.getAsBoolean()) {
            if (capabilities.state == ServerCapabilityState.State.READY) {
                capabilities.state = ServerCapabilityState.State.LOST;
                capabilities.reason = "transport_lost";
                acknowledged = false;
            }
            return;
        }
        if (capabilities.state == ServerCapabilityState.State.UNCONFIRMED
                && capabilities.reason.equals("channel_unavailable")) hello(tick, operations);
        // 服主刚用 /mai 把这个号加进 MaiCraft 白名单：换一个握手随机数，当场重新握手，不用重进服。
        if (rehello) {
            rehello = false;
            rehelloHandshake = true;
            nonce = UUID.randomUUID().toString();
            serverConfirmationDeadline = tick + 200;
            hello(tick, operations);
        }
        if (capabilities.state == ServerCapabilityState.State.NEGOTIATING && tick >= helloDeadline) {
            // 服务端明确说空间暂满才等待重试。沿用本次随机数，重复欢迎包不能创建第二份会话。
            if (ServerCapabilityState.SESSION_CAPACITY.equals(capabilities.reason)) {
                serverConfirmationDeadline = tick + 200;
                hello(tick, operations);
            } else {
                capabilities.reset(ServerCapabilityState.State.UNCONFIRMED, "negotiation_timeout");
            }
        }
        if (capabilities.state == ServerCapabilityState.State.READY && !acknowledged && tick >= controlRetryTick) {
            if (controlAttempts < 5) transmitControl(tick);
            else {
                capabilities.state = ServerCapabilityState.State.DENIED;
                capabilities.reason = "control_ack_timeout";
            }
        }
    }

    boolean receive(JsonObject envelope, long receivedConnection) {
        if (receivedConnection != connection) return false;
        String kind = ServerCapabilityState.text(envelope, "kind");
        if (kind.equals(ServerProtocolDispatcher.ADMISSION)) {
            admission(envelope);
            return true;
        }
        // 服主中途改了死亡不掉落：照新值记下，不重新握手。
        if (kind.equals(ServerProtocolDispatcher.RULES)) {
            capabilities.rulesChanged(envelope);
            return true;
        }
        if (kind.equals("welcome")) {
            if (!nonce.equals(ServerCapabilityState.text(envelope, "clientNonce"))
                    || capabilities.state != ServerCapabilityState.State.NEGOTIATING) return true;
            String status = ServerCapabilityState.text(envelope, "status");
            if (!status.equals("succeeded") && !status.equals("ok") && !status.equals("ready")) {
                String code = ServerCapabilityState.text(envelope, "code");
                LOG.warn("服务端握手未成功，原因 {}", code);
                if (ServerCapabilityState.SESSION_CAPACITY.equals(code)) {
                    // 确认记录尚未过期，保留同一连接的确认和待发队列，不执行任何未协商的操作。
                    capabilities.reset(ServerCapabilityState.State.NEGOTIATING, code);
                    helloDeadline = observedTick + RETRY_TICKS;
                } else {
                    capabilities.reset(ServerCapabilityState.State.DENIED, code);
                }
                return true;
            }
            if (!dimension.equals(ServerCapabilityState.text(envelope, "dimension"))) return true;
            try {
                if (!envelope.has("bootstrap") || envelope.get("bootstrap").getAsInt() != 1)
                    throw new IllegalArgumentException("unsupported bootstrap version");
                capabilities.welcome(envelope, connection, dimension);
                // 只有当前随机握手与维度均匹配的有效欢迎包，才能开放客户端感知和玩家自动化。
                serverConfirmed = true;
                // 加进白名单后的重新握手成功了：提示一句接入；正常入服一次握手成功不发提示。
                if (rehelloHandshake) {
                    rehelloHandshake = false;
                    localNotice = ServerLinkNotice.ADMITTED;
                }
                sendControl();
            } catch (RuntimeException malformed) {
                capabilities.reset(ServerCapabilityState.State.DENIED, "invalid_welcome");
            }
            return true;
        }
        if (kind.equals("control") && matchesScope(envelope)) {
            if (!envelope.has("controlGeneration")
                    || envelope.get("controlGeneration").getAsLong() != wireGeneration) return true;
            acknowledged = ServerCapabilityState.text(envelope, "status").equals("succeeded")
                    && envelope.has("allowed") && envelope.get("allowed").getAsBoolean() == allowed;
            // 控制包也可能是重生后第一个被拒的包。由路由统一续订，不能把会话关闭误判成服主撤权。
            if (!acknowledged && !"session_closed".equals(ServerCapabilityState.text(envelope, "code"))) {
                capabilities.state = ServerCapabilityState.State.DENIED;
                capabilities.reason = "control_rejected";
            }
            return true;
        }
        return false;
    }

    void control(long authority, boolean allowed) {
        if (this.authority == authority && this.allowed == allowed) return;
        this.authority = authority;
        this.allowed = allowed;
        acknowledged = false;
        if (capabilities.scope != null) sendControl();
    }

    private void sendControl() {
        wireGeneration = Math.incrementExact(wireGeneration);
        acknowledged = false;
        controlAttempts = 0;
        transmitControl(0);
    }

    private void transmitControl(long tick) {
        controlAttempts++;
        controlRetryTick = tick + 20;
        JsonObject envelope = scoped("control");
        envelope.addProperty("controlGeneration", wireGeneration);
        envelope.addProperty("allowed", allowed);
        try { send(envelope); } catch (RuntimeException ignored) { /* 同一代控制许可可安全重试，不会新增游戏操作 */ }
    }

    // 服主改了 MaiCraft 白名单：加进来的、之前握手被拒的，下一刻重新握手，握手成功后提示一句接入；
    // 撤掉的，服务端已经关掉会话，这边当场按"不在白名单"收场，不再开放游戏能力，并提示一句停用，
    // 调试面板也说清要找服主加名单。
    private void admission(JsonObject envelope) {
        boolean admitted = envelope.has("admitted") && envelope.get("admitted").getAsBoolean();
        if (admitted) {
            rehello = capabilities.whitelistDenied();
            return;
        }
        serverConfirmed = false;
        acknowledged = false;
        capabilities.reset(ServerCapabilityState.State.DENIED, ServerCapabilityState.NOT_CHARACTER_ACCOUNT);
        localNotice = ServerLinkNotice.REMOVED;
    }

    boolean mutationPermitted() {
        return allowed && acknowledged && capabilities.state == ServerCapabilityState.State.READY;
    }

    boolean serverConfirmed() { return connection >= 0 && serverConfirmed; }

    boolean serverConfirmationExpired() {
        return connection >= 0 && !serverConfirmed && observedTick >= serverConfirmationDeadline
                && !ServerCapabilityState.SESSION_CAPACITY.equals(capabilities.reason);
    }

    boolean send(JsonObject envelope) {
        if (!available.getAsBoolean()) return false;
        boolean sent = sender.test(envelope.deepCopy());
        if (sent && matchesScope(envelope)) lastScopeActivityTick = observedTick;
        return sent;
    }

    boolean idleRenewalDue(long tick) {
        return capabilities.state == ServerCapabilityState.State.READY
                && tick - lastScopeActivityTick >= Math.max(1, capabilities.limit("retentionTicks", 6000, 72000) - 100);
    }

    boolean canQuery(ServerCapabilityState.Scope scope) {
        return scope != null && scope.connection() == connection && available.getAsBoolean();
    }

    void disconnect() {
        disconnect("disconnected");
    }

    void disconnect(String reason) {
        // 断线或进入离线回放后清掉服主支持的证据，下一台服务器必须重新完成握手。
        serverConfirmed = false;
        connection = -1;
        binding = -1;
        allowed = false;
        acknowledged = false;
        nonce = "";
        localNotice = null;
        capabilities.reset(ServerCapabilityState.State.DISCONNECTED, reason);
    }

    /** 白名单变动后待发给玩家本人的提示；取走即清，没有时为 null。 */
    ServerLinkNotice pollLocalNotice() {
        ServerLinkNotice notice = localNotice;
        localNotice = null;
        return notice;
    }

    void close() {
        if (capabilities.scope != null && available.getAsBoolean()) {
            try { send(scoped("close")); } catch (RuntimeException ignored) { /* 保留未决请求，等待后续核对实际效果 */ }
        }
    }

    private boolean matchesScope(JsonObject envelope) {
        return capabilities.scope != null
                && capabilities.scope.sessionId().equals(ServerCapabilityState.text(envelope, "sessionId"))
                && dimension.equals(ServerCapabilityState.text(envelope, "dimension"));
    }

    private JsonObject scoped(String kind) {
        JsonObject envelope = new JsonObject();
        envelope.addProperty("kind", kind);
        envelope.addProperty("bootstrap", 1);
        envelope.addProperty("sessionId", capabilities.scope.sessionId());
        envelope.addProperty("dimension", capabilities.scope.dimension());
        return envelope;
    }
}
