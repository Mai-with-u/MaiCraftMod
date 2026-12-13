// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap.serverbot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.authlib.GameProfile;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.maiwithu.maicraft.bootstrap.serverbot.ServerBotHost.PlayerLocation;
import org.maiwithu.maicraft.bootstrap.serverbot.ServerAccess;
import org.maiwithu.maicraft.kernel.event.CursorLog;
import org.maiwithu.maicraft.kernel.event.StoredEventJournal;
import org.maiwithu.maicraft.kernel.event.TaskEvent;
import org.maiwithu.maicraft.kernel.storage.DocumentStore;
import org.maiwithu.maicraft.mcp.skill.SkillLibrary;
import org.maiwithu.maicraft.mcp.tool.McpTool;
import org.maiwithu.maicraft.mcp.tool.ToolCatalog;
import org.maiwithu.maicraft.mcp.tool.ToolDispatcher;
import org.maiwithu.maicraft.mcp.tool.ToolReply;
import org.maiwithu.maicraft.mcp.transport.EmbeddedMcpService;
import org.maiwithu.maicraft.mcp.transport.McpConfig;
import org.maiwithu.maicraft.mcp.transport.ProtectedRoute;
import org.maiwithu.maicraft.server.bot.ServerBotPacketListener;
import org.maiwithu.maicraft.server.bot.ServerBotRoster;
import org.maiwithu.maicraft.server.bot.ServerBotState;
import org.maiwithu.maicraft.server.control.ListeningSocketSwitchResult;
import org.maiwithu.maicraft.server.control.ServerBotConfig;
import org.maiwithu.maicraft.server.control.ServerBotControlHost.Coordinates;
import org.maiwithu.maicraft.server.control.ServerBotControlHost.OnlineState;
import org.maiwithu.maicraft.server.control.ServerBotControlHost.SleepMode;
import org.maiwithu.maicraft.server.control.ServerBotControlHost.SleepRequest;
import org.maiwithu.maicraft.server.control.ServerBotControlHost.SleepResult;
import org.maiwithu.maicraft.server.control.ServerBotControlHost.SleepStatus;
import org.maiwithu.maicraft.server.control.ServerBotControlHost.StatusSnapshot;
import org.maiwithu.maicraft.server.control.ServerBotControlHost.WakeRequest;
import org.maiwithu.maicraft.server.control.ServerBotControlHost.WakeResult;
import org.maiwithu.maicraft.server.control.ServerBotControlHost.WakeStatus;
import org.maiwithu.maicraft.server.control.ServerBotGuardrail;
import org.maiwithu.maicraft.server.control.ServerBotGuardrail.TimeWindow;
import org.maiwithu.maicraft.server.control.ServerControlRoutes;

/**
 * 服务端角色控制宿主离线单测：覆盖状态快照与 TPS 计算、同线程直行防死锁与跨线程切回主线程、
 * 自动休眠与活动计时刷新、持久化事件写入与防重交接、配置写回保角色名单、工具转发接口与同端口 HTTP 联调。
 */
class ServerBotHostTest {

    private static final UUID BOT_UUID = UUID.fromString("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee");
    private static final String WORLD_KEY = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

    @TempDir
    Path tempDir;

    private EmbeddedMcpService httpService;
    private ExecutorService serverExecutor;

    @AfterEach
    void tearDown() {
        if (httpService != null) httpService.close();
        if (serverExecutor != null) serverExecutor.shutdownNow();
    }

    @Test
    void 实时TPS换算与兜底世界键格式正确() {
        assertEquals(20.0, ServerBotHost.computeTps(0L), 1e-6);
        assertEquals(20.0, ServerBotHost.computeTps(-10L), 1e-6);
        assertEquals(20.0, ServerBotHost.computeTps(25_000_000L), 1e-6);
        assertEquals(20.0, ServerBotHost.computeTps(50_000_000L), 1e-6);
        assertEquals(10.0, ServerBotHost.computeTps(100_000_000L), 1e-6);

        String fallbackKey = ServerBotHost.fallbackWorldKey(tempDir.resolve("world-a"));
        assertTrue(fallbackKey.matches("[0-9a-f]{64}"), "兜底世界键应为 64 位小写十六进制：" + fallbackKey);
        assertEquals(fallbackKey, ServerBotHost.fallbackWorldKey(tempDir.resolve("world-a").resolve(".")));
    }

    @Test
    void 未配置角色身份时拒绝唤醒并返回合法提示() {
        MutableClock clock = new MutableClock(Instant.parse("2026-11-29T10:00:00Z"));
        FakeServerAccess access = new FakeServerAccess(tempDir);
        ServerBotConfig noIdentity = new ServerBotConfig(
                true, "127.0.0.1", 0, "", "", null, 6, 1800, ServerBotGuardrail.defaults());
        ServerBotHost host = new ServerBotHost(access, noIdentity, WORLD_KEY, null, clock);

        WakeResult result = host.wake(new WakeRequest("尝试唤醒", null, null));
        assertEquals(WakeStatus.INVALID_REQUEST, result.status());
        assertTrue(result.message().contains("characterUuid"));
    }

    @Test
    void 同线程直接执行防死锁_外部线程自动切回服务端线程() throws Exception {
        MutableClock clock = new MutableClock(Instant.parse("2026-11-29T10:00:00Z"));
        serverExecutor = Executors.newSingleThreadExecutor(runnable -> new Thread(runnable, "fake-server-thread"));
        FakeServerAccess access = new FakeServerAccess(tempDir);
        access.bindServerThread(serverExecutor);
        ServerBotHost host = new ServerBotHost(access, enabledConfig(ServerBotGuardrail.defaults()),
                WORLD_KEY, openJournal(clock), clock);

        // 在服务端线程内部直接调用 status/wake：绝不走 submitToServerThread，彻底避免自等死锁。
        Future<StatusSnapshot> sameThreadResult = serverExecutor.submit(() -> {
            WakeResult wake = host.wake(new WakeRequest("主线程唤醒", 600, 300));
            assertEquals(WakeStatus.WOKEN, wake.status());
            return host.status();
        });
        StatusSnapshot onMain = sameThreadResult.get(5, TimeUnit.SECONDS);
        assertEquals(OnlineState.SERVER_BOT_ONLINE, onMain.onlineState());
        assertEquals("server_bot", onMain.runtimeMode());
        assertEquals(0, access.submitCalls.get(), "已在服务端主线程时不得重复 submit");

        // 从外部测试线程调用 status：必须切回服务端主线程执行。
        StatusSnapshot fromOutside = host.status();
        assertEquals(OnlineState.SERVER_BOT_ONLINE, fromOutside.onlineState());
        assertEquals(1, access.submitCalls.get(), "外部线程必须通过 submit 切回服务端主线程");
    }

    @Test
    void 自动休眠覆盖空闲超时最长时长与离窗_活动刷新延长倒计时() {
        MutableClock clock = new MutableClock(Instant.parse("2026-11-29T10:00:00Z"));
        ServerBotGuardrail guardrail = new ServerBotGuardrail(
                "UTC",
                List.of(TimeWindow.daily(LocalTime.of(8, 0), LocalTime.of(12, 0))),
                600, 120, 15.0, true);
        FakeServerAccess access = new FakeServerAccess(tempDir);
        StoredEventJournal journal = openJournal(clock);
        ServerBotHost host = new ServerBotHost(access, enabledConfig(guardrail), WORLD_KEY, journal, clock);
        host.setActiveGoalSummarySupplier(() -> "整理仓库");

        WakeResult wake = host.wake(new WakeRequest("日常自玩", 600, 120));
        assertEquals(WakeStatus.WOKEN, wake.status());
        assertEquals("整理仓库", wake.snapshot().activeGoalSummary());

        // 推进 100 秒后刷新一次活动，再推进 100 秒仍不应触发 120 秒空闲超时。
        clock.advanceSeconds(100);
        host.recordActivity();
        clock.advanceSeconds(100);
        host.checkRunningSession();
        assertEquals(OnlineState.SERVER_BOT_ONLINE, host.status().onlineState());
        assertEquals(400L, host.status().remainingDurationSeconds());
        assertEquals(20L, host.status().remainingIdleSeconds());

        // 再静默 25 秒（累计空闲 125 秒 >= 120 秒）触发温和自动休眠。
        clock.advanceSeconds(25);
        host.checkRunningSession();
        assertEquals(OnlineState.OFFLINE, host.status().onlineState());
        assertEquals(ServerBotRoster.SleepMode.GRACEFUL, access.lastSleepMode);

        // 再次唤醒并推进到窗口外（12:05 UTC），触发离窗自动休眠。
        assertEquals(WakeStatus.WOKEN, host.wake(new WakeRequest("第二轮", 600, 120)).status());
        clock.set(Instant.parse("2026-11-29T12:05:00Z"));
        host.checkRunningSession();
        assertEquals(OnlineState.OFFLINE, host.status().onlineState());

        // 读持久化日志：两轮各自恰好 1 条 session_started + 1 条 session_handover，共 4 条。
        CursorLog.Page<StoredEventJournal.Entry> page = journal.read(null, 0, 20);
        assertEquals(4, page.events().size());
        assertEquals("session_started", page.events().get(0).payload().get("kind").getAsString());
        assertEquals("session_handover", page.events().get(1).payload().get("kind").getAsString());
        assertEquals("session_started", page.events().get(2).payload().get("kind").getAsString());
        assertEquals("session_handover", page.events().get(3).payload().get("kind").getAsString());
    }

    @Test
    void 强制休眠真人交接与停服收尾各只写入一条交接事件且不重复() {
        MutableClock clock = new MutableClock(Instant.parse("2026-11-29T10:00:00Z"));
        FakeServerAccess access = new FakeServerAccess(tempDir);
        StoredEventJournal journal = openJournal(clock);
        ServerBotHost host = new ServerBotHost(access, enabledConfig(ServerBotGuardrail.defaults()),
                WORLD_KEY, journal, clock);

        // 1) 强制休眠：统计聊天条数并只发一条 session_handover
        assertEquals(WakeStatus.WOKEN, host.wake(new WakeRequest("强制休眠验证", 600, 300)).status());
        access.lastFeedbackSink.onPlayerChat(UUID.randomUUID(), Component.literal("你好"), null);
        access.lastFeedbackSink.onSystemChat(Component.literal("系统广播"), false);
        clock.advanceSeconds(30);
        SleepResult forced = host.sleep(new SleepRequest(SleepMode.FORCE, "立即停手"));
        assertEquals(SleepStatus.SLEPT, forced.status());
        assertNotNull(forced.summary());
        assertEquals(2, forced.summary().recentChatCount());
        assertEquals("立即停手", forced.summary().endReason());
        assertEquals(SleepStatus.ALREADY_OFFLINE, host.sleep(new SleepRequest(SleepMode.FORCE, "重复休眠")).status());

        // 2) 真人同 UUID 登录抢占交接：触发交接回调写 1 条 session_handover，随后状态为 CLIENT_ONLINE
        assertEquals(WakeStatus.WOKEN, host.wake(new WakeRequest("等待真人交接", 600, 300)).status());
        clock.advanceSeconds(15);
        access.simulateRealPlayerHandover(BOT_UUID);
        StatusSnapshot clientSnapshot = host.status();
        assertEquals(OnlineState.CLIENT_ONLINE, clientSnapshot.onlineState());
        assertEquals("client", clientSnapshot.runtimeMode());
        // 真人退服后回到离线
        access.simulateRealPlayerLogout();
        assertNull(host.status().runtimeMode());

        // 3) 停服前收尾写 1 条 session_handover，重复调用不重复写
        assertEquals(WakeStatus.WOKEN, host.wake(new WakeRequest("停服前会话", 600, 300)).status());
        host.onServerStopping();
        host.onServerStopping();

        CursorLog.Page<StoredEventJournal.Entry> page = journal.read(null, 0, 20);
        assertEquals(6, page.events().size());
        long startedCount = page.events().stream()
                .filter(e -> "session_started".equals(e.payload().get("kind").getAsString())).count();
        long handoverCount = page.events().stream()
                .filter(e -> "session_handover".equals(e.payload().get("kind").getAsString())).count();
        assertEquals(3, startedCount);
        assertEquals(3, handoverCount);
        JsonObject handoverFacts = page.events().get(3).payload().getAsJsonObject("session_handover");
        assertEquals("真人客户端登录接管", handoverFacts.get("handover_reason").getAsString());
        assertEquals("server_bot", handoverFacts.get("runtime_mode").getAsString());
        assertEquals(BOT_UUID.toString(), handoverFacts.get("player_uuid").getAsString());
    }

    @Test
    void 更新安全策略持久化配置并保留角色账号名单() throws IOException {
        Path configFile = tempDir.resolve(ServerBotConfig.FILE_NAME);
        Files.writeString(configFile, """
                {
                  "characterAccounts": ["HostPlayer", "AltAccount"],
                  "customKeep": true
                }
                """, StandardCharsets.UTF_8);

        MutableClock clock = new MutableClock(Instant.parse("2026-11-29T10:00:00Z"));
        FakeServerAccess access = new FakeServerAccess(tempDir);
        ServerBotHost host = new ServerBotHost(access, enabledConfig(ServerBotGuardrail.defaults()),
                WORLD_KEY, null, clock);

        ServerBotGuardrail next = new ServerBotGuardrail(
                "Asia/Shanghai",
                List.of(TimeWindow.daily(LocalTime.of(9, 0), LocalTime.of(22, 0))),
                3600, 600, 17.5, true);
        ServerBotGuardrail applied = host.updateGuardrail(next);
        assertEquals(next, applied);

        JsonObject saved = JsonParser.parseString(Files.readString(configFile, StandardCharsets.UTF_8))
                .getAsJsonObject();
        assertEquals(2, saved.getAsJsonArray("characterAccounts").size());
        assertEquals("HostPlayer", saved.getAsJsonArray("characterAccounts").get(0).getAsString());
        assertTrue(saved.get("customKeep").getAsBoolean());
        assertEquals(next, ServerBotConfig.read(tempDir).guardrail());
    }

    @Test
    void 端口切换按需写回配置并保留角色账号名单() throws IOException {
        Path configFile = tempDir.resolve(ServerBotConfig.FILE_NAME);
        Files.writeString(configFile, """
                {
                  "characterAccounts": ["HostPlayer"],
                  "customKeep": true
                }
                """, StandardCharsets.UTF_8);

        MutableClock clock = new MutableClock(Instant.parse("2026-11-29T10:00:00Z"));
        FakeServerAccess access = new FakeServerAccess(tempDir);
        ServerBotHost host = new ServerBotHost(access, enabledConfig(ServerBotGuardrail.defaults()),
                WORLD_KEY, null, clock);
        // 搬移能力由运行现场登记；测试用受控替身模拟"搬到 8790 成功"。
        host.attachHttpServiceSwitch(socketNumber -> ListeningSocketSwitchResult.moved(socketNumber, 8767, 8790));

        ListeningSocketSwitchResult withoutPersist = host.switchListeningSocket(8790, false);
        assertEquals(8790, withoutPersist.listeningSocketNumber());
        assertFalse(withoutPersist.persisted());

        ListeningSocketSwitchResult saved = host.switchListeningSocket(8790, true);
        assertTrue(saved.persisted());
        assertNull(saved.persistFailure());
        JsonObject written = JsonParser.parseString(Files.readString(configFile, StandardCharsets.UTF_8))
                .getAsJsonObject();
        assertEquals(8790, written.getAsJsonObject(ServerBotConfig.KEY).get("port").getAsInt());
        assertEquals(1, written.getAsJsonArray("characterAccounts").size());
        assertTrue(written.get("customKeep").getAsBoolean());
        assertEquals(8790, ServerBotConfig.read(tempDir).socketNumber());
        // 运行态配置同步换掉，之后读 config() 的地方（比如再次搬移时取 bindHost）拿到新值。
        assertEquals(8790, host.config().socketNumber());

        // 搬移失败的现场不写配置：端口还是原来的，写回会把文件改成没生效的值。
        host.attachHttpServiceSwitch(socketNumber ->
                ListeningSocketSwitchResult.failed(socketNumber, 8790, 8790, "端口被占"));
        ListeningSocketSwitchResult refused = host.switchListeningSocket(9000, true);
        assertNotNull(refused.failure());
        assertFalse(refused.persisted());
        assertEquals(8790, ServerBotConfig.read(tempDir).socketNumber());
    }

    @Test
    void 动态工具转发接口在调用时刷新活动时间并支持热替换() {
        MutableClock clock = new MutableClock(Instant.parse("2026-11-29T10:00:00Z"));
        FakeServerAccess access = new FakeServerAccess(tempDir);
        ServerBotHost host = new ServerBotHost(access, enabledConfig(ServerBotGuardrail.defaults()),
                WORLD_KEY, null, clock);
        assertEquals(WakeStatus.WOKEN, host.wake(new WakeRequest("工具接口测试", 600, 300)).status());

        ServerBotToolRelay relay = new ServerBotToolRelay(host::recordActivity);
        assertFalse(relay.isAttached());
        JsonObject unavailable = relay.dispatcher().call(ToolCatalog.OBSERVE, new JsonObject());
        assertFalse(unavailable.get("ok").getAsBoolean());

        McpTool fakeObserve = new McpTool() {
            @Override public String name() { return ToolCatalog.OBSERVE; }
            @Override public JsonObject call(JsonObject arguments) {
                JsonObject body = new JsonObject();
                body.addProperty("seen", "ok");
                return ToolReply.ok(body);
            }
        };
        relay.attach(new ToolDispatcher(List.of(fakeObserve)));
        assertTrue(relay.isAttached());

        clock.advanceSeconds(180);
        JsonObject reply = relay.dispatcher().call(ToolCatalog.OBSERVE, new JsonObject());
        assertTrue(reply.get("ok").getAsBoolean());
        assertEquals(Instant.parse("2026-11-29T10:03:00Z"), host.status().lastActivityAt());
    }

    @Test
    void 同端口HTTP完整打通状态唤醒策略持久化与休眠() throws Exception {
        Path configFile = tempDir.resolve(ServerBotConfig.FILE_NAME);
        Files.writeString(configFile, "{\"characterAccounts\":[\"KeepMe\"]}\n", StandardCharsets.UTF_8);

        MutableClock clock = new MutableClock(Instant.parse("2026-11-29T10:00:00Z"));
        serverExecutor = Executors.newSingleThreadExecutor(runnable -> new Thread(runnable, "http-fake-server"));
        FakeServerAccess access = new FakeServerAccess(tempDir);
        access.bindServerThread(serverExecutor);
        StoredEventJournal journal = openJournal(clock);
        ServerBotHost host = new ServerBotHost(access, enabledConfig(ServerBotGuardrail.defaults()),
                WORLD_KEY, journal, clock);

        String token = "wiring-test-token";
        ServerControlRoutes routes = new ServerControlRoutes(host, clock);
        httpService = new EmbeddedMcpService(new McpConfig(
                "127.0.0.1", 0, token, McpConfig.DEFAULT_MAX_REQUEST_BYTES, Duration.ofSeconds(15)));
        httpService.registerProtectedRoute(ServerControlRoutes.PREFIX, request -> {
            ServerControlRoutes.Reply reply = routes.dispatch(request.method(), request.path(), request.payload());
            return reply.allow() != null
                    ? ProtectedRoute.Response.json(reply.statusCode(), reply.json(), Map.of("Allow", reply.allow()))
                    : ProtectedRoute.Response.json(reply.statusCode(), reply.json());
        });
        httpService.start();

        HttpClient client = HttpClient.newHttpClient();
        String base = "http://127.0.0.1:" + httpService.port();

        HttpResponse<String> statusResp = client.send(HttpRequest.newBuilder(URI.create(base + "/control/status"))
                        .header("Authorization", "Bearer " + token).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, statusResp.statusCode());
        JsonObject statusJson = JsonParser.parseString(statusResp.body()).getAsJsonObject();
        assertEquals("OFFLINE", statusJson.get("state").getAsString());
        assertEquals("TestBot", statusJson.get("character_name").getAsString());
        assertEquals(BOT_UUID.toString(), statusJson.get("player_uuid").getAsString());

        HttpResponse<String> wakeResp = client.send(HttpRequest.newBuilder(URI.create(base + "/control/wake"))
                        .header("Authorization", "Bearer " + token)
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString("{\"reason\":\"HTTP唤醒\"}")).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, wakeResp.statusCode());
        JsonObject wakeJson = JsonParser.parseString(wakeResp.body()).getAsJsonObject();
        assertEquals("SERVER_BOT_ONLINE", wakeJson.get("state").getAsString());
        assertEquals("server_bot", wakeJson.get("runtime_mode").getAsString());

        HttpResponse<String> putResp = client.send(HttpRequest.newBuilder(URI.create(base + "/control/schedule"))
                        .header("Authorization", "Bearer " + token)
                        .header("Content-Type", "application/json")
                        .PUT(HttpRequest.BodyPublishers.ofString("{\"min_tps\":16.0,\"idle_timeout_seconds\":900}")).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, putResp.statusCode());
        JsonObject persisted = JsonParser.parseString(Files.readString(configFile, StandardCharsets.UTF_8))
                .getAsJsonObject();
        assertEquals("KeepMe", persisted.getAsJsonArray("characterAccounts").get(0).getAsString());
        assertEquals(16.0, ServerBotConfig.read(tempDir).guardrail().minTps(), 1e-6);

        HttpResponse<String> sleepResp = client.send(HttpRequest.newBuilder(URI.create(base + "/control/sleep"))
                        .header("Authorization", "Bearer " + token)
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString("{\"mode\":\"graceful\",\"reason\":\"HTTP休眠\"}")).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, sleepResp.statusCode());
        assertEquals("HTTP休眠", JsonParser.parseString(sleepResp.body()).getAsJsonObject()
                .getAsJsonObject("summary").get("end_reason").getAsString());
        assertEquals(2, journal.read(null, 0, 10).events().size());
    }

    @Test
    void 非法配置降级关闭且命令延迟代理在首刻前安全返回未启用() throws IOException {
        Path brokenDir = tempDir.resolve("broken-config");
        Files.createDirectories(brokenDir);
        Files.writeString(brokenDir.resolve(ServerBotConfig.FILE_NAME),
                "{\"serverBot\":{\"enabled\":true,\"bindHost\":\"0.0.0.0\",\"port\":8767,\"bearerToken\":\"\"}}\n",
                StandardCharsets.UTF_8);
        ServerBotConfig degraded = ServerBotRuntime.readConfigSafely(brokenDir);
        assertFalse(degraded.enabled(), "非本机绑定缺口令时应降级为未启用而非拖崩开服");

        Files.writeString(brokenDir.resolve(ServerBotConfig.FILE_NAME), "{not-valid-json", StandardCharsets.UTF_8);
        assertFalse(ServerBotRuntime.readConfigSafely(brokenDir).enabled(), "JSON 损坏时应降级为未启用");

        ServerBotHosts hosts = new ServerBotHosts();
        var proxy = hosts.commandProxy();
        assertFalse(proxy.isEnabled());
        assertEquals(OnlineState.OFFLINE, proxy.status().onlineState());
        assertEquals(WakeStatus.DISABLED, proxy.wake(new WakeRequest("首刻前唤醒", null, null)).status());
        assertEquals(SleepStatus.DISABLED, proxy.sleep(new SleepRequest(SleepMode.GRACEFUL, "首刻前休眠")).status());
    }

    @Test
    void 仅配角色名且正版解析返回非离线UUID时在线态查询与事件转发保持一致() {
        UUID onlineUuid = UUID.fromString("11111111-2222-4333-8444-555555555555");
        MutableClock clock = new MutableClock(Instant.parse("2026-11-29T10:00:00Z"));
        FakeServerAccess access = new FakeServerAccess(tempDir);
        access.resolvedOverride = new GameProfile(onlineUuid, "OnlineHero");
        ServerBotConfig nameOnly = new ServerBotConfig(
                true, "127.0.0.1", 0, "token", "OnlineHero", null, 6, 1800, ServerBotGuardrail.defaults());
        ServerBotHost host = new ServerBotHost(access, nameOnly, WORLD_KEY, null, clock);
        List<TaskEvent.Kind> forwarded = new CopyOnWriteArrayList<>();
        host.setHostEventListener(event -> forwarded.add(event.kind()));

        assertEquals(Optional.of(onlineUuid), host.configuredUuid());
        assertEquals(ServerBotState.OFFLINE, host.currentOnlineState());

        assertEquals(WakeStatus.WOKEN, host.wake(new WakeRequest("正版服唤醒", null, null)).status());
        assertEquals(Optional.of(onlineUuid), host.configuredUuid());
        assertEquals(ServerBotState.SERVER_BOT_ONLINE, host.currentOnlineState());
        assertEquals(List.of(TaskEvent.Kind.SESSION_STARTED), forwarded);

        assertEquals(SleepStatus.SLEPT, host.sleep(new SleepRequest(SleepMode.GRACEFUL, "正版服休眠")).status());
        assertEquals(List.of(TaskEvent.Kind.SESSION_STARTED, TaskEvent.Kind.SESSION_HANDOVER), forwarded);
    }

    @Test
    void 服务端运行时启动的HTTP端点暴露技能目录并支持按URI读取原文() throws Exception {
        MutableClock clock = new MutableClock(Instant.parse("2026-11-29T10:00:00Z"));
        FakeServerAccess access = new FakeServerAccess(tempDir);
        ServerBotConfig config = enabledConfig(ServerBotGuardrail.defaults());
        ServerBotHost host = new ServerBotHost(access, config, WORLD_KEY, null, clock);
        String token = config.bearerToken();

        httpService = ServerBotRuntime.startHttpService(
                config, 0, host, clock, ignored -> new ToolDispatcher(List.of()), new SkillLibrary(mod -> false));
        HttpClient client = HttpClient.newHttpClient();
        URI mcpUri = URI.create("http://127.0.0.1:" + httpService.port() + "/mcp");

        HttpResponse<String> initResp = client.send(HttpRequest.newBuilder(mcpUri)
                        .header("Authorization", "Bearer " + token)
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(
                                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{}}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, initResp.statusCode());
        String sessionId = initResp.headers().firstValue("MCP-Session-Id").orElseThrow();
        JsonObject capabilities = JsonParser.parseString(initResp.body()).getAsJsonObject()
                .getAsJsonObject("result").getAsJsonObject("capabilities");
        assertNotNull(capabilities.getAsJsonObject("resources"));

        HttpResponse<String> listResp = client.send(HttpRequest.newBuilder(mcpUri)
                        .header("Authorization", "Bearer " + token)
                        .header("Content-Type", "application/json")
                        .header("MCP-Session-Id", sessionId)
                        .POST(HttpRequest.BodyPublishers.ofString(
                                "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"resources/list\",\"params\":{}}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, listResp.statusCode());
        JsonArray resources = JsonParser.parseString(listResp.body()).getAsJsonObject()
                .getAsJsonObject("result").getAsJsonArray("resources");
        assertFalse(resources.isEmpty(), "服务端运行时 HTTP /mcp 必须暴露随包技能目录");

        HttpResponse<String> readResp = client.send(HttpRequest.newBuilder(mcpUri)
                        .header("Authorization", "Bearer " + token)
                        .header("Content-Type", "application/json")
                        .header("MCP-Session-Id", sessionId)
                        .POST(HttpRequest.BodyPublishers.ofString(
                                "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"resources/read\","
                                        + "\"params\":{\"uri\":\"skill://survival/survival-opening/SKILL.md\"}}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, readResp.statusCode());
        String text = JsonParser.parseString(readResp.body()).getAsJsonObject()
                .getAsJsonObject("result").getAsJsonArray("contents")
                .get(0).getAsJsonObject().get("text").getAsString();
        assertTrue(text.startsWith("---\nname: survival-opening\n"));
    }

    @Test
    void 其他玩家进服退服写入事件且角色离线期间照常记录() {
        MutableClock clock = new MutableClock(Instant.parse("2026-11-29T10:00:00Z"));
        FakeServerAccess access = new FakeServerAccess(tempDir);
        StoredEventJournal journal = openJournal(clock);
        ServerBotHost host = new ServerBotHost(access, enabledConfig(ServerBotGuardrail.defaults()),
                WORLD_KEY, journal, clock);
        List<TaskEvent.Kind> forwarded = new CopyOnWriteArrayList<>();
        host.setHostEventListener(event -> forwarded.add(event.kind()));

        UUID alexUuid = UUID.fromString("11111111-2222-4333-8444-555555555555");
        UUID bobUuid = UUID.fromString("22222222-3333-4333-8444-666666666666");

        // 角色尚未唤醒（休眠离线）时其他玩家进服/退服：事件照样写入持久化日志并转发内存事件流。
        access.simulatePlayerPresence(alexUuid, "Alex", true);
        access.simulatePlayerPresence(alexUuid, "Alex", false);
        access.simulatePlayerPresence(bobUuid, "Bob", true);

        CursorLog.Page<StoredEventJournal.Entry> page = journal.read(null, 0, 20);
        assertEquals(3, page.events().size());
        assertEquals("player_joined", page.events().get(0).payload().get("kind").getAsString());
        assertEquals("玩家 Alex 进入了服务器", page.events().get(0).payload().get("message").getAsString());
        JsonObject alexJoined = page.events().get(0).payload().getAsJsonObject("player");
        assertEquals("Alex", alexJoined.get("name").getAsString());
        assertEquals(alexUuid.toString(), alexJoined.get("uuid").getAsString());
        assertEquals("player_left", page.events().get(1).payload().get("kind").getAsString());
        assertEquals("玩家 Alex 离开了服务器", page.events().get(1).payload().get("message").getAsString());
        assertEquals("player_joined", page.events().get(2).payload().get("kind").getAsString());
        assertEquals(List.of(TaskEvent.Kind.PLAYER_JOINED, TaskEvent.Kind.PLAYER_LEFT, TaskEvent.Kind.PLAYER_JOINED),
                forwarded);
    }

    @Test
    void 角色自己的真人客户端登录退服不发玩家上下线事件() {
        MutableClock clock = new MutableClock(Instant.parse("2026-11-29T10:00:00Z"));
        FakeServerAccess access = new FakeServerAccess(tempDir);
        StoredEventJournal journal = openJournal(clock);
        ServerBotHost host = new ServerBotHost(access, enabledConfig(ServerBotGuardrail.defaults()),
                WORLD_KEY, journal, clock);

        // 同 UUID 真人客户端（角色自己的账号）登录与退服：只走 session_* 事件，不发玩家上下线事件。
        access.simulatePlayerPresence(BOT_UUID, "TestBot", true);
        access.simulatePlayerPresence(BOT_UUID, "TestBot", false);

        CursorLog.Page<StoredEventJournal.Entry> page = journal.read(null, 0, 20);
        assertEquals(0, page.events().size());
    }

    private ServerBotConfig enabledConfig(ServerBotGuardrail guardrail) {
        return new ServerBotConfig(true, "127.0.0.1", 0, "token", "TestBot", BOT_UUID, 6, 1800, guardrail);
    }

    private StoredEventJournal openJournal(Clock clock) {
        DocumentStore store = new DocumentStore(tempDir.resolve("world").resolve(DocumentStore.FILE_NAME));
        return new StoredEventJournal(store, WORLD_KEY, "self", StoredEventJournal.DEFAULT_CAPACITY, clock);
    }

    private static final class MutableClock extends Clock {
        private Instant current;

        private MutableClock(Instant initial) {
            this.current = initial;
        }

        void advanceSeconds(long seconds) {
            current = current.plusSeconds(seconds);
        }

        void set(Instant next) {
            current = next;
        }

        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return current; }
    }

    private static final class FakeServerAccess implements ServerAccess {
        private final Path configDirectory;
        private final List<ServerBotRoster.SleepHook> sleepHooks = new CopyOnWriteArrayList<>();
        private final List<ServerBotRoster.HandoverHook> handoverHooks = new CopyOnWriteArrayList<>();
        private final List<ServerBotRoster.PresenceHook> presenceHooks = new CopyOnWriteArrayList<>();
        private final AtomicInteger submitCalls = new AtomicInteger();

        private ExecutorService serverExecutor;
        private Thread serverThread;
        private ServerBotState state = ServerBotState.OFFLINE;
        private double tps = 20.0;
        private ServerBotRoster.SleepMode lastSleepMode;
        private ServerBotPacketListener.FeedbackSink lastFeedbackSink;
        private GameProfile resolvedOverride;

        private FakeServerAccess(Path configDirectory) {
            this.configDirectory = configDirectory;
        }

        void bindServerThread(ExecutorService executor) throws Exception {
            this.serverExecutor = executor;
            this.serverThread = executor.submit(Thread::currentThread).get(5, TimeUnit.SECONDS);
        }

        void simulateRealPlayerHandover(UUID uuid) {
            state = ServerBotState.HANDING_OVER;
            for (ServerBotRoster.HandoverHook hook : handoverHooks) {
                hook.beforeHandover(uuid, null);
            }
            state = ServerBotState.CLIENT_ONLINE;
        }

        void simulateRealPlayerLogout() {
            state = ServerBotState.OFFLINE;
        }

        @Override public boolean isSameThread() {
            return serverThread == null || Thread.currentThread() == serverThread;
        }

        @Override public <T> T submitToServerThread(Supplier<T> work, long timeoutMillis) {
            submitCalls.incrementAndGet();
            try {
                return serverExecutor.submit(work::get).get(timeoutMillis, TimeUnit.MILLISECONDS);
            } catch (Exception failure) {
                throw new IllegalStateException(failure);
            }
        }

        @Override public double currentTps() { return tps; }

        @Override public Optional<GameProfile> resolveProfile(UUID configuredUuid, String configuredName) {
            if (resolvedOverride != null) {
                return Optional.of(resolvedOverride);
            }
            if (configuredUuid == null && (configuredName == null || configuredName.isBlank())) {
                return Optional.empty();
            }
            UUID id = configuredUuid != null ? configuredUuid : UUID.nameUUIDFromBytes(
                    ("OfflinePlayer:" + configuredName).getBytes(StandardCharsets.UTF_8));
            String name = configuredName == null || configuredName.isBlank() ? "MaiCraftBot" : configuredName;
            return Optional.of(new GameProfile(id, name));
        }

        @Override public ServerBotState stateOf(UUID uuid) { return state; }

        @Override public Optional<PlayerLocation> onlinePlayerLocation(UUID uuid, ServerBotState currentState) {
            if (currentState == ServerBotState.SERVER_BOT_ONLINE || currentState == ServerBotState.CLIENT_ONLINE) {
                return Optional.of(new PlayerLocation("minecraft:overworld", new Coordinates(12.5, 64.0, -8.5), "TestBot"));
            }
            return Optional.empty();
        }

        @Override public ServerBotRoster.WakeResult wakeBot(GameProfile profile, int viewDistance,
                                                            ServerBotPacketListener.FeedbackSink feedbackSink) {
            this.lastFeedbackSink = feedbackSink;
            this.state = ServerBotState.SERVER_BOT_ONLINE;
            return new ServerBotRoster.WakeResult(ServerBotRoster.WakeStatus.SPAWNED, null, "服务端角色已上线");
        }

        @Override public ServerBotRoster.SleepResult sleepBot(UUID uuid, ServerBotRoster.SleepMode mode, String reason) {
            this.lastSleepMode = mode;
            if (mode == ServerBotRoster.SleepMode.GRACEFUL) {
                for (ServerBotRoster.SleepHook hook : sleepHooks) {
                    hook.beforeSleep(uuid, null, mode, reason);
                }
            }
            this.state = ServerBotState.OFFLINE;
            return new ServerBotRoster.SleepResult(true, ServerBotState.OFFLINE, "服务端角色已保存存档并下线");
        }

        @Override public void addSleepHook(ServerBotRoster.SleepHook hook) { sleepHooks.add(hook); }
        @Override public void removeSleepHook(ServerBotRoster.SleepHook hook) { sleepHooks.remove(hook); }
        @Override public void addHandoverHook(ServerBotRoster.HandoverHook hook) { handoverHooks.add(hook); }
        @Override public void removeHandoverHook(ServerBotRoster.HandoverHook hook) { handoverHooks.remove(hook); }
        @Override public void addPresenceHook(ServerBotRoster.PresenceHook hook) { presenceHooks.add(hook); }
        @Override public void removePresenceHook(ServerBotRoster.PresenceHook hook) { presenceHooks.remove(hook); }

        /** 模拟玩家名册发出其他玩家进服/退服回调。 */
        void simulatePlayerPresence(UUID uuid, String playerName, boolean joined) {
            for (ServerBotRoster.PresenceHook hook : presenceHooks) {
                hook.onPresence(uuid, playerName, joined);
            }
        }

        @Override public void saveConfig(ServerBotConfig updatedConfig) throws IOException {
            updatedConfig.save(configDirectory);
        }
    }
}
