// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.network;

import com.google.gson.JsonObject;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 按连接隔离且行为确定的协议引擎；无需 Minecraft 类即可测试。 */
public final class ServerProtocolDispatcher {
    private static final Logger LOG = LoggerFactory.getLogger(ServerProtocolDispatcher.class);
    public static final int MAX_REQUESTS_PER_TICK = 8;
    public static final int MAX_SESSIONS = 8;
    /** 握手被拒的原因码：这个玩家不是服务器认的角色账号，服务端链路不对他开放。 */
    public static final String NOT_CHARACTER_ACCOUNT = "not_character_account";
    /** 服务端主动推的"准入变了"：服主用命令把这个号加进或撤出角色账号名单。 */
    public static final String ADMISSION = "admission";
    /** 服务端主动推的"游戏规则变了"：死亡不掉落被改了，客户端照新值读。 */
    public static final String RULES = "rules";

    public interface Peer {
        String dimension();
        long tick();
        /** 这个玩家是不是服务器认的角色账号：不是就不给会话，普通玩家照常游玩，只是用不了服务端链路。 */
        boolean admitted();
        /** 这台服务器当前存档的世界编号，握手时报给客户端，客户端按它认出是哪个世界；没有时为 null，欢迎包里就不带。 */
        String worldId();
        /** 这台服务器此刻的死亡不掉落规则，握手时报给客户端；读不到为 null，欢迎包里就不带。 */
        default Boolean keepInventory() { return null; }
        /**
         * 这台服务器开没开正版验证（server.properties 的 online-mode），握手时报给客户端；读不到为 null，欢迎包里就不带。
         * 关着时玩家的 UUID 由名字算出，改名就成了另一个人，客户端据此告诉宿主认人能信到几分。
         */
        default Boolean onlineMode() { return null; }
        /** 这个世界的世界生成往地上铺的实心方块 ID，握手时报给客户端；读不到为 null，欢迎包里就不带。 */
        default List<String> generatedTerrain() { return null; }
        boolean mayMutate();
        List<ServerFeature> features();
        JsonObject execute(String operationId, JsonObject body);
    }

    private final Map<String, ProtocolSession> sessions = new LinkedHashMap<>();
    // 只在正常轮换挤满会话时，把最早关闭的会话缩到只剩写入凭据。历史区按实际记录数和字符数计费。
    private final Map<String, ProtocolSession> history = new LinkedHashMap<>();
    private long rateTick = Long.MIN_VALUE;
    private int requestsThisTick;

    public JsonObject receive(JsonObject request, Peer peer) {
        try {
            ProtocolJson.encodeRequest(request);
            String kind = ProtocolJson.string(request, "kind");
            if (request.has("bootstrap") && ProtocolJson.number(request, "bootstrap") != ProtocolJson.BOOTSTRAP)
                return failure(request, kind, "unsupported_bootstrap", "Bootstrap version is unsupported", peer.tick());
            if (kind.equals("hello")) return hello(request, peer);
            String sessionId = ProtocolJson.string(request, "sessionId");
            ProtocolSession session = sessions.get(sessionId);
            if (session == null) session = history.get(sessionId);
            if (session == null || session.expired(peer.tick())) {
                sessions.remove(sessionId);
                history.remove(sessionId);
                return ProtocolReplies.error(request, "unknown", "unknown", "session_expired",
                        "Session is absent or expired; previous effects cannot be replayed", peer.tick());
            }
            if (!session.dimension.equals(ProtocolJson.string(request, "dimension")))
                return ProtocolReplies.reject(request, "session_scope_mismatch", "Envelope does not match the session world", peer.tick());
            // 迟来的查询、重传和关闭包不能让已经关闭的会话永远不过期。
            if (!session.closed) session.lastTick = peer.tick();
            return switch (kind) {
                case "query" -> ProtocolRequests.query(session, request, peer.tick());
                case "cancel" -> ProtocolRequests.cancel(session, request, peer.tick());
                case "close" -> close(session, request, peer.tick());
                case "control" -> control(session, request, peer);
                case "request" -> ProtocolRequests.execute(session, request, peer, limited(peer.tick()));
                default -> ProtocolReplies.reject(request, "invalid_kind", "Unknown envelope kind", peer.tick());
            };
        } catch (RuntimeException malformed) {
            return ProtocolReplies.reject(request, "invalid_envelope", "Malformed or oversized envelope", peer.tick());
        }
    }

    private JsonObject hello(JsonObject request, Peer peer) {
        if (ProtocolJson.number(request, "bootstrap") != ProtocolJson.BOOTSTRAP)
            return failure(request, "hello", "unsupported_bootstrap", "Bootstrap version is unsupported", peer.tick());
        String nonce = ProtocolJson.string(request, "clientNonce");
        if (request.has("dimension") && !peer.dimension().equals(ProtocolJson.string(request, "dimension")))
            return failure(request, "hello", "dimension_changed", "Hello belongs to a different world", peer.tick());
        // 不是角色账号的玩家来握手：不建会话，连同之前留下的会话一起关掉（服主刚把他从名单里拿掉时，旧会话也不再能用）。
        if (!peer.admitted()) {
            invalidateWorld();
            return failure(request, "hello", NOT_CHARACTER_ACCOUNT,
                    "This player is not a MaiCraft character account on this server", peer.tick());
        }
        sessions.values().removeIf(session -> session.expired(peer.tick()));
        history.values().removeIf(session -> session.expired(peer.tick()));
        if (history.values().stream().anyMatch(session -> session.nonce.equals(nonce)))
            return failure(request, "hello", "session_closed", "Use a new nonce for the current world", peer.tick());
        for (ProtocolSession session : sessions.values()) {
            if (session.nonce.equals(nonce)) {
                if (session.closed || !session.dimension.equals(peer.dimension()))
                    return failure(request, "hello", "session_closed", "Use a new nonce for the current world", peer.tick());
                session.lastTick = peer.tick();
                return session.welcome(peer.tick(), peer.keepInventory(), peer.onlineMode(), peer.generatedTerrain());
            }
        }
        if (limited(peer.tick())) return failure(request, "hello", "rate_limited", "Per-tick request budget exhausted", peer.tick());
        if (sessions.size() >= MAX_SESSIONS && !archiveClosed()) {
            LOG.warn("保留写入确认记录的空间暂满，等待过期后重新握手，当前会话 {}，历史会话 {}", sessions.size(), history.size());
            return failure(request, "hello", "session_capacity", "Receipt retention prevents another session yet", peer.tick());
        }
        ProtocolSession session = new ProtocolSession(request, peer);
        JsonObject welcome = session.welcome(peer.tick(), peer.keepInventory(), peer.onlineMode(), peer.generatedTerrain());
        ProtocolJson.encode(welcome);
        // 新作用域会撤销已有修改权限，同时保留请求记录的查询能力。
        invalidateWorld();
        sessions.put(session.id, session);
        return welcome;
    }

    private boolean archiveClosed() {
        int remaining = MAX_SESSIONS * ServerRequestLedger.MAX_REQUESTS;
        int chars = MAX_SESSIONS * ServerRequestLedger.MAX_MUTATION_CHARS;
        for (var old : history.values()) {
            remaining -= old.ledger.size();
            chars -= old.ledger.mutationChars();
        }
        // 只读历史可以整体失效；写入凭据保留到原期限，绝不为一次握手丢掉还可能被查询的写入。
        var candidates = sessions.values().iterator();
        while (candidates.hasNext()) {
            var old = candidates.next();
            if (!old.closed) continue;
            old.ledger.retainWrites();
            if (old.ledger.size() > remaining || old.ledger.mutationChars() > chars) continue;
            candidates.remove();
            if (old.ledger.size() != 0) {
                old.features.clear();
                history.put(old.id, old);
            }
            return true;
        }
        return false;
    }

    private JsonObject control(ProtocolSession session, JsonObject request, Peer peer) {
        long generation = ProtocolJson.number(request, "controlGeneration");
        boolean allowed = ProtocolJson.bool(request, "allowed");
        if (session.closed || !session.dimension.equals(peer.dimension()))
            return failure(request, "control", "session_closed", "Session is no longer active", peer.tick());
        if (generation < session.controlGeneration || generation == session.controlGeneration && allowed != session.allowed)
            return failure(request, "control", "stale_control", "Control changes must advance the generation", peer.tick());
        session.controlGeneration = generation;
        session.allowed = allowed;
        JsonObject response = ProtocolReplies.response("control", request, "succeeded", "not_applied", peer.tick());
        response.addProperty("allowed", allowed);
        return response;
    }

    private JsonObject close(ProtocolSession session, JsonObject request, long tick) {
        session.closed = true;
        session.allowed = false;
        JsonObject response = ProtocolReplies.response("close", request, "succeeded", "not_applied", tick);
        response.addProperty("allowed", false);
        return response;
    }

    public void invalidateWorld() {
        sessions.values().forEach(session -> { session.closed = true; session.allowed = false; });
    }

    /**
     * 准入变了的通知：admitted 为真时这个号刚被加进角色账号名单，客户端当场重新握手；
     * 为假时刚被撤掉，服务端已经关掉他的会话，客户端按"不是角色账号"收场。
     */
    public static JsonObject admissionNotice(boolean admitted) {
        JsonObject notice = new JsonObject();
        notice.addProperty("kind", ADMISSION);
        notice.addProperty("bootstrap", ProtocolJson.BOOTSTRAP);
        notice.addProperty("admitted", admitted);
        return notice;
    }

    /**
     * 游戏规则变了的通知：服主中途改了死亡不掉落（/gamerule keepInventory），推给有会话的角色，
     * 客户端照新值读，不用重新握手。
     */
    public static JsonObject rulesNotice(boolean keepInventory) {
        JsonObject notice = new JsonObject();
        notice.addProperty("kind", RULES);
        notice.addProperty("bootstrap", ProtocolJson.BOOTSTRAP);
        notice.addProperty("keepInventory", keepInventory);
        return notice;
    }

    private boolean limited(long tick) {
        if (tick != rateTick) { rateTick = tick; requestsThisTick = 0; }
        return ++requestsThisTick > MAX_REQUESTS_PER_TICK;
    }

    private JsonObject failure(JsonObject request, String kind, String code, String message, long tick) {
        JsonObject reply = ProtocolReplies.reject(request, code, message, tick);
        reply.addProperty("kind", kind.equals("hello") ? "welcome" : kind);
        return reply;
    }
}
