// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.serverlink;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.channel.local.LocalAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.network.ProtocolJson;
import org.maiwithu.maicraft.network.ServerFeature;
import org.maiwithu.maicraft.network.ServerProtocolDispatcher;

/**
 * 服务端链路会话对离线回放连接的识别与静默场景：
 * Replay Mod 等回放通道不发握手、不触发十秒未确认断线，切回真实连接后正常恢复握手。
 */
class ServerLinkSessionTest {

    @Test
    void 嵌入通道无论有没有服务器条目都算离线回放() {
        EmbeddedChannel channel = new EmbeddedChannel();
        try {
            SocketAddress remote = channel.remoteAddress();
            assertNotNull(remote);
            assertTrue(ServerLinkSession.isOfflineReplayConnection(false, false, false, remote));
            assertTrue(ServerLinkSession.isOfflineReplayConnection(false, true, false, remote));
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void 没有内置服务端的本地内存通道算离线回放() {
        SocketAddress local = new LocalAddress("replay-local");
        assertTrue(ServerLinkSession.isOfflineReplayConnection(false, false, true, local));
        assertTrue(ServerLinkSession.isOfflineReplayConnection(false, true, true, local));
    }

    @Test
    void 无内置服务端且非网络套接字地址时算离线回放() {
        SocketAddress custom = new SocketAddress() { };
        assertTrue(ServerLinkSession.isOfflineReplayConnection(false, false, false, null));
        assertTrue(ServerLinkSession.isOfflineReplayConnection(false, false, false, custom));
        // 即使有服务器列表条目，缺失远端地址仍视为非真实服务器连接。
        assertTrue(ServerLinkSession.isOfflineReplayConnection(false, true, false, null));
    }

    @Test
    void 单人内置服务端不算离线回放() {
        SocketAddress local = new LocalAddress("integrated");
        assertFalse(ServerLinkSession.isOfflineReplayConnection(true, false, true, local));
        assertFalse(ServerLinkSession.isOfflineReplayConnection(true, false, false, null));
    }

    @Test
    void 真实网络套接字地址与带服务器条目的非内存非嵌入通道不算离线回放() {
        InetSocketAddress realServer = new InetSocketAddress("127.0.0.1", 25565);
        SocketAddress tunnel = new SocketAddress() { };
        assertFalse(ServerLinkSession.isOfflineReplayConnection(false, false, false, realServer));
        assertFalse(ServerLinkSession.isOfflineReplayConnection(false, true, false, realServer));
        assertFalse(ServerLinkSession.isOfflineReplayConnection(false, true, false, tunnel));
    }

    @Test
    void 离线回放期间断开会话长久停留不超时也不发握手_切回真实连接后恢复() {
        List<JsonObject> sent = new ArrayList<>();
        var router = new RequestRouter(() -> true, envelope -> {
            sent.add(envelope.deepCopy());
            return true;
        }, () -> { }, Runnable::run, (request, send) -> true);

        // 模拟进入离线回放并持续推进超过 200 刻（10 秒）。
        for (long tick = 0; tick <= 300; tick++) {
            router.disconnect(ServerCapabilityState.OFFLINE_REPLAY);
            router.observe(tick);
            router.dispatch(true);
        }

        assertTrue(sent.isEmpty(), "离线回放期间不发送 hello 或任何请求");
        assertEquals(ServerCapabilityState.State.DISCONNECTED, router.session().capabilities.state());
        assertEquals(ServerCapabilityState.OFFLINE_REPLAY, router.session().capabilities.reason());
        assertNull(router.session().capabilities.scope());
        assertFalse(router.serverConfirmed());
        assertFalse(router.serverConfirmationExpired());

        // 退出回放、连上真实服务端后，正常发出 hello 并接受匹配的欢迎包。
        router.bind(1, 1, "minecraft:overworld", 0, true, 301);
        router.observe(301);
        assertEquals(1, sent.size());
        assertEquals("hello", sent.getLast().get("kind").getAsString());

        var server = new FakeServerPeer();
        JsonObject hello = ProtocolJson.decode(ProtocolJson.encodeRequest(sent.getLast()));
        JsonObject welcome = new ServerProtocolDispatcher().receive(hello, server);
        router.receive(ProtocolJson.decode(ProtocolJson.encode(welcome)), 1);

        assertTrue(router.serverConfirmed());
        assertEquals(ServerCapabilityState.State.READY, router.session().capabilities.state());
        assertNotNull(router.session().capabilities.scope());
    }

    @Test
    void 正式会话通过写入许可后把请求交给网络且只发一次() {
        List<JsonObject> sent = new ArrayList<>();
        var session = new ServerLinkSession(new LinkTransport() {
            @Override public boolean available() { return true; }
            @Override public void send(JsonObject envelope) { sent.add(envelope); }
        }, () -> {});
        var router = session.router();
        router.bind(1, 1, "minecraft:overworld", 0, true, 1);
        router.observe(1);
        var server = new FakeServerPeer();
        var dispatcher = new ServerProtocolDispatcher();
        router.receive(dispatcher.receive(sent.removeFirst(), server), 1);
        assertEquals("control", sent.getFirst().get("kind").getAsString());
        router.receive(dispatcher.receive(sent.removeFirst(), server), 1);
        assertTrue(router.serverConfirmed());
        // 通过握手和本刻写入额度检查后，必须把真正的请求发出去才能等到确认。
        var write = router.submit(ServerLinkSession.WORLD_STATE_PUSH_OPERATION, new JsonObject(), true);
        router.dispatch(true);
        router.dispatch(true);
        assertEquals(1, sent.size());
        assertEquals(ClientRequest.Status.PENDING, router.poll(write.id()).orElseThrow().status());
    }

    private static final class FakeServerPeer implements ServerProtocolDispatcher.Peer {
        @Override public String dimension() { return "minecraft:overworld"; }
        @Override public long tick() { return 100; }
        @Override public boolean admitted() { return true; }
        @Override public String worldId() { return null; }
        @Override public Boolean keepInventory() { return null; }
        @Override public Boolean onlineMode() { return true; }
        @Override public List<String> generatedTerrain() { return List.of(); }
        @Override public boolean mayMutate() { return true; }
        @Override public List<ServerFeature> features() {
            return List.of(new ServerFeature(ServerLinkSession.WORLD_STATE_PUSH_OPERATION,
                    ServerLinkSession.WORLD_STATE_SYNC_VERSION, true, true, new JsonObject()));
        }
        @Override public JsonObject execute(String operationId, JsonObject body) { return new JsonObject(); }
    }
}
