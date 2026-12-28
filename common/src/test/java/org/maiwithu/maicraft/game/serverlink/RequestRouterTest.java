// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.serverlink;

import org.maiwithu.maicraft.network.CharacterReachTolerance;
import org.maiwithu.maicraft.network.ProtocolJson;
import org.maiwithu.maicraft.network.ServerFeature;
import org.maiwithu.maicraft.network.ServerProtocolDispatcher;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 客户端请求路由的离线场景：握手、只读请求的分发与结果、服务端未确认时不下发。
 * 发送通道用列表捕获，应答信封按服务端协议手工构造。
 */
class RequestRouterTest {

    /** 捕获发出的信封；available 可切换，模拟通道协商前后的状态。 */
    private static final class CapturingTransport implements LinkTransport {
        boolean available;
        final List<JsonObject> sent = new ArrayList<>();

        @Override public boolean available() { return available; }
        @Override public void send(JsonObject envelope) { sent.add(envelope.deepCopy()); }

        JsonObject last() { return sent.get(sent.size() - 1); }
    }

    private static JsonObject welcome(String clientNonce, String sessionId) {
        JsonObject envelope = new JsonObject();
        envelope.addProperty("kind", "welcome");
        envelope.addProperty("bootstrap", 1);
        envelope.addProperty("status", "succeeded");
        envelope.addProperty("clientNonce", clientNonce);
        envelope.addProperty("sessionId", sessionId);
        envelope.addProperty("dimension", "minecraft:overworld");
        envelope.addProperty("controlGeneration", 0);
        envelope.addProperty("allowed", true);
        envelope.addProperty("serverTick", 100);
        JsonObject features = new JsonObject();
        JsonObject query = new JsonObject();
        query.addProperty("version", 1);
        query.addProperty("mutating", false);
        query.addProperty("enabled", true);
        query.add("limits", new JsonObject());
        features.add("ownership.query", query);
        envelope.add("features", features);
        JsonObject limits = new JsonObject();
        limits.addProperty("retentionTicks", 6000);
        limits.addProperty("maxRequests", 512);
        limits.addProperty("maxRequestsPerTick", 8);
        envelope.add("limits", limits);
        return envelope;
    }

    private static JsonObject receipt(String sessionId, String requestId) {
        JsonObject envelope = new JsonObject();
        envelope.addProperty("kind", "receipt");
        envelope.addProperty("bootstrap", 1);
        envelope.addProperty("sessionId", sessionId);
        envelope.addProperty("dimension", "minecraft:overworld");
        envelope.addProperty("requestId", requestId);
        envelope.addProperty("operationId", "ownership.query");
        envelope.addProperty("version", 1);
        envelope.addProperty("status", "succeeded");
        envelope.addProperty("effect", "not_applied");
        envelope.addProperty("serverTick", 101);
        envelope.add("result", new JsonObject());
        return envelope;
    }

    @Test
    void 服务端确认之前请求留在队列里确认之后才发出() {
        var transport = new CapturingTransport();
        transport.available = true;
                var router = new RequestRouter(transport::available, envelope -> { transport.send(envelope); return true; },
                () -> { }, Runnable::run, (ClientRequest request, Runnable send) -> true);
        var session = router.session();
        router.register(new ClientOperation("ownership.query", 1, false));
        router.bind(1, 1, "minecraft:overworld", 0, true, 0);
        router.observe(0);
        // 绑定后立即发出 hello。
        assertEquals("hello", transport.last().get("kind").getAsString());

        var request = router.submit("ownership.query", new JsonObject(), false);
        router.dispatch(true);
        // 服务器还没确认支持，连只读请求也不下发。
        assertEquals(ClientRequest.Status.QUEUED, router.poll(request.id()).orElseThrow().status());

        // 用捕获到的 nonce 回一个欢迎包；随后确认生效，请求可以发出。
        router.receive(welcome(session.nonce, "session-1"), 1);
        assertTrue(router.serverConfirmed());
        router.dispatch(true);
        assertEquals("request", transport.last().get("kind").getAsString());
        assertEquals("ownership.query", transport.last().get("operationId").getAsString());
        assertEquals("session-1", transport.last().get("sessionId").getAsString());

        // 服务端按请求身份回结果：请求结算成功，只读操作的效果是"未应用"。
        router.receive(receipt("session-1", request.id().toString()), 1);
        var snapshot = router.poll(request.id()).orElseThrow();
        assertEquals(ClientRequest.Status.SUCCEEDED, snapshot.status());
        assertEquals(ClientRequest.Effect.NOT_APPLIED, snapshot.effect());
        assertFalse(snapshot.unresolvedMutation());
        // 正常入服一次握手成功：不弹任何名单提示，保持静默。
        assertNull(router.session().pollLocalNotice());
    }

    @Test
    void 欢迎包里的世界编号记下来_没报或不像样时为空_换维度重新握手前清掉() {
        var transport = new CapturingTransport();
        transport.available = true;
        var router = new RequestRouter(transport::available, envelope -> { transport.send(envelope); return true; },
                () -> { }, Runnable::run, (ClientRequest request, Runnable send) -> true);
        var session = router.session();
        router.register(new ClientOperation("ownership.query", 1, false));
        router.bind(1, 1, "minecraft:overworld", 0, true, 0);
        router.observe(0);
        // 还没收到欢迎包：没有作用域，也没有编号，认世界的一方继续等。
        assertNull(session.capabilities.scope());
        assertNull(session.capabilities.worldId());

        // 服务器报了存档的世界编号：原样记下。
        JsonObject welcome = welcome(session.nonce, "session-1");
        welcome.addProperty("worldId", "ab".repeat(32));
        router.receive(welcome, 1);
        assertEquals("ab".repeat(32), session.capabilities.worldId());

        // 换维度重新握手：欢迎包回来之前作用域与编号都清掉，不拿上一次握手的当这一次的。
        router.bind(1, 2, "minecraft:the_nether", 0, true, 1);
        assertNull(session.capabilities.scope());
        assertNull(session.capabilities.worldId());

        // 旧版本服务端不报编号、或报来的不是 64 位十六进制：握手照样生效，编号按没报算。
        router.bind(2, 3, "minecraft:overworld", 0, true, 2);
        JsonObject odd = welcome(session.nonce, "session-2");
        odd.addProperty("worldId", "../saves/新的世界");
        router.receive(odd, 2);
        assertNotNull(session.capabilities.scope());
        assertNull(session.capabilities.worldId());
    }

    @Test
    void 欢迎包带的随机数不对时握手不生效() {
        var transport = new CapturingTransport();
        transport.available = true;
                var router = new RequestRouter(transport::available, envelope -> { transport.send(envelope); return true; },
                () -> { }, Runnable::run, (ClientRequest request, Runnable send) -> true);
        var session = router.session();
        router.register(new ClientOperation("ownership.query", 1, false));
        router.bind(1, 1, "minecraft:overworld", 0, true, 0);
        router.observe(0);
        router.receive(welcome("not-our-nonce", "session-1"), 1);
        assertFalse(router.serverConfirmed());
    }

    @Test
    void 通道不可用时请求不能发出() {
        var transport = new CapturingTransport();
        transport.available = false;
                var router = new RequestRouter(transport::available, envelope -> { transport.send(envelope); return true; },
                () -> { }, Runnable::run, (ClientRequest request, Runnable send) -> true);
        var session = router.session();
        router.register(new ClientOperation("ownership.query", 1, false));
        router.bind(1, 1, "minecraft:overworld", 0, true, 0);
        router.observe(0);
        // 通道恢复后才收到欢迎包：握手生效，但发送仍走不可用的通道。
        transport.available = true;
        router.observe(0);
        router.receive(welcome(session.nonce, "session-1"), 1);
        assertTrue(router.serverConfirmed());
        // 通道再次断开时，请求发不出去，仍留在队列里等下一刻。
        transport.available = false;
        int before = transport.sent.size();
        var request = router.submit("ownership.query", new JsonObject(), false);
        router.dispatch(true);
        assertEquals(before, transport.sent.size());
        assertEquals(ClientRequest.Status.QUEUED, router.poll(request.id()).orElseThrow().status());
    }

    @Test
    void 未登记的操作提交直接拒绝() {
        var router = new RequestRouter(() -> true, envelope -> true,
                () -> { }, Runnable::run, (ClientRequest request, Runnable send) -> true);
        assertThrows(IllegalArgumentException.class,
                () -> router.submit("unknown.op", new JsonObject(), false));
    }

    private static JsonObject refused(String clientNonce) {
        JsonObject envelope = new JsonObject();
        envelope.addProperty("kind", "welcome");
        envelope.addProperty("bootstrap", 1);
        envelope.addProperty("status", "rejected");
        envelope.addProperty("code", "not_character_account");
        envelope.addProperty("clientNonce", clientNonce);
        return envelope;
    }

    /** 服务端那一侧的假对端：只为握手，死亡不掉落按字段报。 */
    private static final class ServerSide implements ServerProtocolDispatcher.Peer {
        Boolean keepInventory;
        Boolean onlineMode;
        List<String> generatedTerrain;
        List<ServerFeature> offeredFeatures = List.of();

        @Override public String dimension() { return "minecraft:overworld"; }
        @Override public long tick() { return 100; }
        @Override public boolean admitted() { return true; }
        @Override public String worldId() { return null; }
        @Override public Boolean keepInventory() { return keepInventory; }
        @Override public Boolean onlineMode() { return onlineMode; }
        @Override public List<String> generatedTerrain() { return generatedTerrain; }
        @Override public boolean mayMutate() { return true; }
        @Override public List<ServerFeature> features() { return offeredFeatures; }
        @Override public JsonObject execute(String operationId, JsonObject body) { return new JsonObject(); }
    }

    // 客户端发出的握手原样交给服务端协议引擎，回的欢迎包按线上的样子编码再解码交回客户端。
    private static void handshake(RequestRouter router, CapturingTransport transport, ServerSide server, long connection) {
        JsonObject hello = ProtocolJson.decode(ProtocolJson.encodeRequest(transport.last()));
        JsonObject welcome = new ServerProtocolDispatcher().receive(hello, server);
        router.receive(ProtocolJson.decode(ProtocolJson.encode(welcome)), connection);
    }

    @Test
    void 服务端报的死亡不掉落_握手往返记下_改了照新值_旧服务端不报() {
        var transport = new CapturingTransport();
        transport.available = true;
        var router = new RequestRouter(transport::available, envelope -> { transport.send(envelope); return true; },
                () -> { }, Runnable::run, (ClientRequest request, Runnable send) -> true);
        var session = router.session();
        router.bind(1, 1, "minecraft:overworld", 0, true, 0);
        router.observe(0);
        assertNull(session.capabilities.keepInventory(), "还没握好手：读不到");

        var server = new ServerSide();
        server.keepInventory = true;
        handshake(router, transport, server, 1);
        assertTrue(router.serverConfirmed());
        assertEquals(Boolean.TRUE, session.capabilities.keepInventory());

        // 服主中途关了：服务端推一条"规则变了"，照新值记，不重新握手。
        router.receive(ServerProtocolDispatcher.rulesNotice(false), 1);
        assertEquals(Boolean.FALSE, session.capabilities.keepInventory());
        assertTrue(router.serverConfirmed());

        // 换到旧版服务端（不报这一项）：重新握手后按没报算。
        router.bind(2, 2, "minecraft:overworld", 0, true, 1);
        router.observe(1);
        handshake(router, transport, new ServerSide(), 2);
        assertTrue(router.serverConfirmed());
        assertNull(session.capabilities.keepInventory());
    }

    @Test
    void 服务端报的正版验证_握手往返记下_旧服务端不报时读不到() {
        var transport = new CapturingTransport();
        transport.available = true;
        var router = new RequestRouter(transport::available, envelope -> { transport.send(envelope); return true; },
                () -> { }, Runnable::run, (ClientRequest request, Runnable send) -> true);
        var session = router.session();
        router.bind(1, 1, "minecraft:overworld", 0, true, 0);
        router.observe(0);
        assertNull(session.capabilities.onlineMode(), "还没握好手：读不到");

        // 服务器关着正版验证（离线模式）：握手往返后记下 false。
        var server = new ServerSide();
        server.onlineMode = false;
        handshake(router, transport, server, 1);
        assertTrue(router.serverConfirmed());
        assertEquals(Boolean.FALSE, session.capabilities.onlineMode());

        // 换到旧版服务端（不报这一项）：重新握手后按没报算，不沿用上一台的值。
        router.bind(2, 2, "minecraft:overworld", 0, true, 1);
        router.observe(1);
        handshake(router, transport, new ServerSide(), 2);
        assertTrue(router.serverConfirmed());
        assertNull(session.capabilities.onlineMode());
    }

    @Test
    void 新服务端报世界生成铺的地形方块_握手往返记下_旧服务端不报时读不到() {
        var transport = new CapturingTransport();
        transport.available = true;
        var router = new RequestRouter(transport::available, envelope -> { transport.send(envelope); return true; },
                () -> { }, Runnable::run, (ClientRequest request, Runnable send) -> true);
        var session = router.session();
        router.bind(1, 1, "minecraft:overworld", 0, true, 0);
        router.observe(0);
        assertNull(session.capabilities.generatedTerrain(), "还没握好手：读不到");

        // 新客户端配新服务端：清单原样记下，不像方块 ID 的条目丢掉，别的照收。
        var server = new ServerSide();
        server.keepInventory = true;
        server.generatedTerrain = List.of("biomesoplenty:black_sandstone", "Not A Block", "create:asurine");
        handshake(router, transport, server, 1);
        assertTrue(router.serverConfirmed());
        assertEquals(List.of("biomesoplenty:black_sandstone", "create:asurine"), session.capabilities.generatedTerrain());
        assertEquals(Boolean.TRUE, session.capabilities.keepInventory(), "多了清单，旧字段照读");

        // 新客户端配旧服务端（不报这一项）：握手照常成功，清单读不到，客户端只按方块标签认。
        router.bind(2, 2, "minecraft:overworld", 0, true, 1);
        router.observe(1);
        handshake(router, transport, new ServerSide(), 2);
        assertTrue(router.serverConfirmed());
        assertNull(session.capabilities.generatedTerrain());
    }

    @Test
    void 新服务端的欢迎包_只认旧字段的客户端照旧握手() {
        // 旧客户端读欢迎包只取能力协商、会话、世界编号、死亡不掉落和限额，多出来的字段不读；
        // 这里核的是新服务端发出的欢迎包在线上解码得回来（旧客户端用同一套解码上限），旧字段一个不少。
        var server = new ServerSide();
        server.keepInventory = false;
        List<String> many = new ArrayList<>();
        for (int i = 0; i < 600; i++) many.add("somemod:generated_rock_" + i);
        server.generatedTerrain = many;
        JsonObject hello = new JsonObject();
        hello.addProperty("kind", "hello");
        hello.addProperty("bootstrap", 1);
        hello.addProperty("clientNonce", "old-client");
        hello.addProperty("controlGeneration", 0);
        hello.add("features", new JsonObject());
        JsonObject welcome = ProtocolJson.decode(ProtocolJson.encode(new ServerProtocolDispatcher().receive(hello, server)));
        assertEquals("succeeded", welcome.get("status").getAsString());
        assertEquals("old-client", welcome.get("clientNonce").getAsString());
        assertNotNull(welcome.get("sessionId"));
        assertFalse(welcome.get("keepInventory").getAsBoolean());
        assertTrue(welcome.has("features") && welcome.has("limits"));
        assertEquals(600, welcome.getAsJsonArray("generatedTerrain").size());
    }

    @Test
    void 还没握好手时收到规则变了_不记() {
        var transport = new CapturingTransport();
        transport.available = true;
        var router = new RequestRouter(transport::available, envelope -> { transport.send(envelope); return true; },
                () -> { }, Runnable::run, (ClientRequest request, Runnable send) -> true);
        router.bind(1, 1, "minecraft:overworld", 0, true, 0);
        router.observe(0);
        router.receive(ServerProtocolDispatcher.rulesNotice(true), 1);
        assertNull(router.session().capabilities.keepInventory(), "欢迎包会带当时的值，握手前的推送不算");
    }

    private static JsonObject admission(boolean admitted) {
        JsonObject envelope = new JsonObject();
        envelope.addProperty("kind", "admission");
        envelope.addProperty("bootstrap", 1);
        envelope.addProperty("admitted", admitted);
        return envelope;
    }

    @Test
    void 服主用命令加进名单后当场重新握手_撤掉后当场按不是角色账号收场() {
        var transport = new CapturingTransport();
        transport.available = true;
        var router = new RequestRouter(transport::available, envelope -> { transport.send(envelope); return true; },
                () -> { }, Runnable::run, (ClientRequest request, Runnable send) -> true);
        var session = router.session();
        router.register(new ClientOperation("ownership.query", 1, false));
        router.bind(1, 1, "minecraft:overworld", 0, true, 0);
        router.observe(0);
        // 先是不在白名单里：握手被拒。
        router.receive(refused(session.nonce), 1);
        assertEquals(ServerCapabilityState.State.DENIED, session.capabilities.state());
        assertTrue(session.capabilities.whitelistDenied());
        assertFalse(router.serverConfirmed());
        assertNull(session.pollLocalNotice(), "被拒时不发提示，提示留给超时判断那一侧");
        // 白名单拒绝态下请求不分发也不结算：留在队列里等准入，加入白名单重新握手成功后自动继续；
        // 对外的"找服主"错误由 execute 工具层在下达时给（见 ExecuteWhitelistTest）。
        var deniedRead = router.submit("ownership.query", new JsonObject(), false);
        router.dispatch(true);
        assertEquals(ClientRequest.Status.QUEUED, router.poll(deniedRead.id()).orElseThrow().status());
        String firstNonce = session.nonce;
        int sentBefore = transport.sent.size();

        // 服主 /mai 加进白名单：服务端推一条"准入了"，下一刻换随机数重新握手，欢迎包到了就开放。
        router.receive(admission(true), 1);
        router.observe(5);
        assertEquals(sentBefore + 1, transport.sent.size());
        assertEquals("hello", transport.last().get("kind").getAsString());
        assertFalse(firstNonce.equals(session.nonce), "重新握手换一个随机数");
        router.receive(welcome(session.nonce, "session-2"), 1);
        assertTrue(router.serverConfirmed());
        // 加进白名单后的重新握手成功了：接入提示一句，取走即清。
        assertEquals(ServerLinkNotice.ADMITTED, session.pollLocalNotice());
        assertNull(session.pollLocalNotice(), "提示只发一次");
        assertEquals("已加入 MaiCraft 白名单，MaiCraft 已接入。", ServerLinkNotice.ADMITTED.message());

        // 服主 /mai remove：服务端关掉会话并推一条"不准入了"，这边当场收场并提示停用一句。
        router.receive(admission(false), 1);
        assertFalse(router.serverConfirmed());
        assertEquals(ServerCapabilityState.State.DENIED, session.capabilities.state());
        assertEquals(ServerCapabilityState.NOT_CHARACTER_ACCOUNT, session.capabilities.reason());
        assertEquals(ServerLinkNotice.REMOVED, session.pollLocalNotice());
        assertEquals("该账号已移出 MaiCraft 白名单，MaiCraft 功能已停用。", ServerLinkNotice.REMOVED.message());
        // 在线被移出白名单后请求同样留队列等准入。
        var removedRead = router.submit("ownership.query", new JsonObject(), false);
        router.dispatch(true);
        assertEquals(ClientRequest.Status.QUEUED, router.poll(removedRead.id()).orElseThrow().status());
    }

    @Test
    void 没被拒过的连接收到准入了不重新握手() {
        var transport = new CapturingTransport();
        transport.available = true;
        var router = new RequestRouter(transport::available, envelope -> { transport.send(envelope); return true; },
                () -> { }, Runnable::run, (ClientRequest request, Runnable send) -> true);
        var session = router.session();
        router.register(new ClientOperation("ownership.query", 1, false));
        router.bind(1, 1, "minecraft:overworld", 0, true, 0);
        router.observe(0);
        router.receive(welcome(session.nonce, "session-1"), 1);
        int sentBefore = transport.sent.size();
        router.receive(admission(true), 1);
        router.observe(5);
        assertTrue(router.serverConfirmed());
        assertTrue(transport.sent.size() >= sentBefore);
        assertTrue(transport.sent.subList(sentBefore, transport.sent.size()).stream()
                .noneMatch(envelope -> envelope.get("kind").getAsString().equals("hello")), "已经握好手的不重来");
    }

    @Test
    void 角色距离容差随握手往返开启_旧服务端或移出名单时退回原版余量() {
        var transport = new CapturingTransport();
        transport.available = true;
        var router = new RequestRouter(transport::available, envelope -> { transport.send(envelope); return true; },
                () -> { }, Runnable::run, (ClientRequest request, Runnable send) -> true);
        router.register(new ClientOperation(
                CharacterReachTolerance.OPERATION, CharacterReachTolerance.VERSION, false));
        router.bind(1, 1, "minecraft:overworld", 0, true, 0);
        router.observe(0);
        assertEquals(1.0, router.serverReachPadding(), "还没握手前按原版 1.0 格余量算");

        // 新服务端声明支持 character.reach：握手完成后客户端切换到 2.0 格余量。
        var upgraded = new ServerSide();
        upgraded.offeredFeatures = List.of(new ServerFeature(
                CharacterReachTolerance.OPERATION, CharacterReachTolerance.VERSION, false, true, new JsonObject()));
        handshake(router, transport, upgraded, 1);
        assertTrue(router.serverConfirmed());
        assertEquals(2.0, router.serverReachPadding(), "握手确认后启用角色距离容差 2.0 格");

        // 服主把账号移出名单：准入撤销后当场退回原版 1.0 格余量。
        router.receive(admission(false), 1);
        assertEquals(1.0, router.serverReachPadding(), "移出名单后退回原版 1.0 格余量");

        // 换连未声明该能力的旧服务端：重新握手后自动退回原版 1.0 格余量。
        router.bind(2, 2, "minecraft:overworld", 0, true, 2);
        router.observe(2);
        handshake(router, transport, new ServerSide(), 2);
        assertTrue(router.serverConfirmed());
        assertEquals(1.0, router.serverReachPadding(), "旧服务端未报能力时退回原版 1.0 格余量");
    }
    @Test
    void 同维度旧会话关闭后续订_容量暂满等待后恢复_不重放原请求() {
        var transport = new CapturingTransport();
        transport.available = true;
        var router = new RequestRouter(transport::available, e -> { transport.send(e); return true; },
                () -> {}, Runnable::run, (request, send) -> false);
        router.register(new ClientOperation("ownership.query", 1, false));
        router.bind(1, 1, "minecraft:overworld", 0, true, 0);
        router.receive(welcome(router.session().nonce, "first"), 1);
        router.observe(1);
        var pending = router.submit("ownership.query", new JsonObject(), false);
        router.dispatch(true);
        // 同维度复活时连接仍在，服务端却已关掉旧会话。
        var closed = receipt("first", pending.id().toString());
        closed.addProperty("status", "rejected");
        closed.addProperty("code", "session_closed");
        router.receive(closed, 1);
        router.observe(2);
        assertEquals("hello", transport.last().get("kind").getAsString());
        var busy = welcome(router.session().nonce, "unused");
        busy.addProperty("status", "rejected");
        busy.addProperty("code", "session_capacity");
        router.receive(busy, 1);
        int count = transport.sent.size();
        router.observe(3);
        assertEquals(count, transport.sent.size());
        router.observe(202);
        assertEquals(count + 1, transport.sent.size());
        assertEquals("hello", transport.last().get("kind").getAsString());
        router.receive(welcome(router.session().nonce, "second"), 1);
        router.receive(closed, 1);
        router.observe(203);
        router.dispatch(true);
        assertTrue(router.serverSupported("ownership.query"));
        assertEquals(1, transport.sent.stream().filter(e -> e.get("kind").getAsString().equals("request")).count());
    }
    @Test
    void 同连接同维度换玩家实体只重绑一次_重生前的回答不干扰新会话() {
        var transport = new CapturingTransport();
        transport.available = true;
        var router = new RequestRouter(transport::available, e -> { transport.send(e); return true; },
                () -> {}, Runnable::run, (request, send) -> false);
        router.register(new ClientOperation("ownership.query", 1, false));
        for (long binding = 1; binding <= 12; binding++) {
            String dimension = binding == 6 ? "minecraft:the_nether" : "minecraft:overworld";
            router.bind(1, binding, dimension, 0, true, binding);
            var reply = welcome(router.session().nonce, "session-" + binding);
            reply.addProperty("dimension", dimension);
            router.receive(reply, 1);
            // 同一个实体的下一刻不再握手。
            router.bind(1, binding, dimension, 0, true, binding);
            assertTrue(router.serverSupported("ownership.query"));
        }
        assertEquals(12, transport.sent.stream().filter(e -> "hello".equals(e.get("kind").getAsString())).count());
    }
}
