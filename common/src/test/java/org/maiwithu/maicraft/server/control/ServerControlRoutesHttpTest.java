// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.server.control;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.mcp.transport.EmbeddedMcpService;
import org.maiwithu.maicraft.mcp.transport.McpConfig;
import org.maiwithu.maicraft.mcp.transport.ProtectedRoute;
import org.maiwithu.maicraft.server.control.ServerBotControlHost.Coordinates;
import org.maiwithu.maicraft.server.control.ServerBotControlHost.OnlineState;
import org.maiwithu.maicraft.server.control.ServerBotControlHost.SessionSummary;
import org.maiwithu.maicraft.server.control.ServerBotControlHost.SleepMode;
import org.maiwithu.maicraft.server.control.ServerBotControlHost.SleepRequest;
import org.maiwithu.maicraft.server.control.ServerBotControlHost.SleepResult;
import org.maiwithu.maicraft.server.control.ServerBotControlHost.SleepStatus;
import org.maiwithu.maicraft.server.control.ServerBotControlHost.StatusSnapshot;
import org.maiwithu.maicraft.server.control.ServerBotControlHost.WakeRequest;
import org.maiwithu.maicraft.server.control.ServerBotControlHost.WakeResult;
import org.maiwithu.maicraft.server.control.ServerBotControlHost.WakeStatus;
import org.maiwithu.maicraft.server.control.ServerBotGuardrail.TimeWindow;

/**
 * 同端口 HTTP 联调测试：将 /control/* 挂载到 EmbeddedMcpService，验证与 /mcp 共用鉴权与来源检查，
 * 以及 409 真人在线冲突、403 时段外拒绝、503 低 TPS 拒绝、休眠摘要与策略读写。
 */
class ServerControlRoutesHttpTest {

    private static final String TOKEN = "server-control-secret";
    private final HttpClient client = HttpClient.newHttpClient();
    private EmbeddedMcpService service;

    @AfterEach
    void tearDown() {
        if (service != null) service.close();
    }

    @Test
    void 鉴权来源检查与MCP同端口互不干扰() throws Exception {
        StubHost host = new StubHost();
        startService(host, Instant.parse("2026-11-29T10:00:00Z"));
        URI statusUri = endpoint("/control/status");

        HttpResponse<String> noToken = client.send(HttpRequest.newBuilder(statusUri).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(401, noToken.statusCode(), "未带 Bearer 口令必须返回 401");

        HttpResponse<String> badOrigin = client.send(HttpRequest.newBuilder(statusUri)
                        .header("Origin", "https://evil.example")
                        .header("Authorization", "Bearer " + TOKEN)
                        .GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(403, badOrigin.statusCode(), "非法 Origin 必须返回 403");

        HttpResponse<String> status = get("/control/status");
        assertEquals(200, status.statusCode());
        JsonObject statusJson = JsonParser.parseString(status.body()).getAsJsonObject();
        assertTrue(statusJson.get("ok").getAsBoolean());
        assertEquals("OFFLINE", statusJson.get("state").getAsString());
        assertFalse(statusJson.has("online_state"));
        assertFalse(statusJson.has("runtime_mode"));
        assertEquals("world-abc", statusJson.get("world_id").getAsString());
        assertEquals("ServerBot", statusJson.get("character_name").getAsString());
        assertEquals(StubHost.BOT_UUID.toString(), statusJson.get("player_uuid").getAsString());

        // 同端口的 /mcp 端点继续正常工作。
        HttpResponse<String> mcpInit = client.send(HttpRequest.newBuilder(endpoint("/mcp"))
                        .header("Content-Type", "application/json")
                        .header("Authorization", "Bearer " + TOKEN)
                        .POST(HttpRequest.BodyPublishers.ofString(
                                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{}}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, mcpInit.statusCode());
        assertTrue(mcpInit.headers().firstValue("MCP-Session-Id").isPresent());
    }

    @Test
    void 唤醒按在线态时段与TPS返回409_403_503与200() throws Exception {
        StubHost host = new StubHost();
        host.guardrail = new ServerBotGuardrail(
                "UTC",
                List.of(TimeWindow.daily(LocalTime.of(8, 0), LocalTime.of(18, 0))),
                3600, 1200, 16.0, true);
        startService(host, Instant.parse("2026-11-29T10:00:00Z"));

        // 真人在线 -> 409
        host.onlineState = OnlineState.CLIENT_ONLINE;
        HttpResponse<String> conflict = post("/control/wake", "{\"reason\":\"定时巡逻\"}");
        assertEquals(409, conflict.statusCode());
        assertEquals("client_online", errorCode(conflict));

        // 离线但低 TPS -> 503
        host.onlineState = OnlineState.OFFLINE;
        host.tps = 12.0;
        HttpResponse<String> lowTps = post("/control/wake", "{\"reason\":\"定时巡逻\"}");
        assertEquals(503, lowTps.statusCode());
        assertEquals("low_tps", errorCode(lowTps));

        // 正常 TPS 且在窗口内 -> 200，且时长受策略上限约束
        host.tps = 19.8;
        HttpResponse<String> woken = post("/control/wake",
                "{\"reason\":\"整理仓库\",\"duration_seconds\":9999,\"idle_timeout_seconds\":600}");
        assertEquals(200, woken.statusCode());
        JsonObject wokenJson = JsonParser.parseString(woken.body()).getAsJsonObject();
        assertEquals("woken", wokenJson.get("status").getAsString());
        assertEquals(3600, wokenJson.get("effective_duration_seconds").getAsInt());
        assertEquals(600, wokenJson.get("effective_idle_timeout_seconds").getAsInt());
        assertEquals("SERVER_BOT_ONLINE", wokenJson.get("state").getAsString());
        assertEquals("server_bot", wokenJson.get("runtime_mode").getAsString());
        assertEquals("ServerBot", wokenJson.get("character_name").getAsString());
        assertEquals(StubHost.BOT_UUID.toString(), wokenJson.get("player_uuid").getAsString());

        // 切换到窗口外时间（21:00 UTC） -> 403
        service.close();
        host.onlineState = OnlineState.OFFLINE;
        startService(host, Instant.parse("2026-11-29T21:00:00Z"));
        HttpResponse<String> outside = post("/control/wake", "{\"reason\":\"夜间尝试\"}");
        assertEquals(403, outside.statusCode());
        assertEquals("outside_allowed_window", errorCode(outside));
    }

    @Test
    void 休眠支持温和与强制模式并返回本趟摘要_策略接口拒绝Webhook() throws Exception {
        StubHost host = new StubHost();
        host.onlineState = OnlineState.SERVER_BOT_ONLINE;
        startService(host, Instant.parse("2026-11-29T10:00:00Z"));

        HttpResponse<String> slept = post("/control/sleep", "{\"mode\":\"force\",\"reason\":\"服主维护\"}");
        assertEquals(200, slept.statusCode());
        assertEquals(SleepMode.FORCE, host.lastSleepMode);
        JsonObject sleptJson = JsonParser.parseString(slept.body()).getAsJsonObject();
        JsonObject summary = sleptJson.getAsJsonObject("summary");
        assertEquals("服主维护", summary.get("end_reason").getAsString());
        assertEquals(2, summary.get("recent_chat_count").getAsInt());
        assertEquals("整理矿石", summary.getAsJsonArray("completed_goals").get(0).getAsString());

        // GET / PUT /control/schedule
        HttpResponse<String> getSchedule = get("/control/schedule");
        assertEquals(200, getSchedule.statusCode());

        HttpResponse<String> putSchedule = put("/control/schedule", """
                {
                  "zone_id": "Asia/Shanghai",
                  "allowed_windows": [{"days": ["MONDAY"], "start": "09:00", "end": "17:00"}],
                  "max_session_duration_seconds": 5400,
                  "idle_timeout_seconds": 900,
                  "min_tps": 16.5,
                  "require_client_offline": true
                }
                """);
        assertEquals(200, putSchedule.statusCode());
        assertEquals("Asia/Shanghai", host.guardrail.zoneId());
        assertEquals(5400, host.guardrail.maxSessionDurationSeconds());

        HttpResponse<String> rejectedWebhook = put("/control/schedule",
                "{\"webhook_url\":\"https://agent.invalid/callback\"}");
        assertEquals(400, rejectedWebhook.statusCode());
        assertFalse(JsonParser.parseString(rejectedWebhook.body()).getAsJsonObject().get("ok").getAsBoolean());

        // 顶层夹带 webhook_url 且同时包裹 guardrail 子对象时，同样必须返回 400 拒绝。
        HttpResponse<String> rejectedTopLevelWebhook = put("/control/schedule",
                "{\"webhook_url\":\"https://agent.invalid/callback\",\"guardrail\":{\"min_tps\":16.0}}");
        assertEquals(400, rejectedTopLevelWebhook.statusCode());
        assertFalse(JsonParser.parseString(rejectedTopLevelWebhook.body()).getAsJsonObject().get("ok").getAsBoolean());

        // 非法方法与未知路径
        HttpResponse<String> badMethod = post("/control/status", "{}");
        assertEquals(405, badMethod.statusCode());
        assertEquals("GET", badMethod.headers().firstValue("Allow").orElse(""));

        HttpResponse<String> unknown = get("/control/nonexistent");
        assertEquals(404, unknown.statusCode());
    }

    private void startService(StubHost host, Instant fixedNow) throws Exception {
        ServerControlRoutes routes = new ServerControlRoutes(host, Clock.fixed(fixedNow, ZoneOffset.UTC));
        service = new EmbeddedMcpService(new McpConfig(
                "127.0.0.1", 0, TOKEN, McpConfig.DEFAULT_MAX_REQUEST_BYTES, Duration.ofSeconds(15)));
        service.registerProtectedRoute(ServerControlRoutes.PREFIX, request -> {
            ServerControlRoutes.Reply reply = routes.dispatch(request.method(), request.path(), request.payload());
            return reply.allow() != null
                    ? ProtectedRoute.Response.json(reply.statusCode(), reply.json(), Map.of("Allow", reply.allow()))
                    : ProtectedRoute.Response.json(reply.statusCode(), reply.json());
        });
        service.start();
    }

    private URI endpoint(String path) {
        return URI.create("http://127.0.0.1:" + service.port() + path);
    }

    private HttpResponse<String> get(String path) throws Exception {
        return client.send(HttpRequest.newBuilder(endpoint(path))
                        .header("Authorization", "Bearer " + TOKEN)
                        .GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path, String payload) throws Exception {
        return client.send(HttpRequest.newBuilder(endpoint(path))
                        .header("Authorization", "Bearer " + TOKEN)
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(payload)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> put(String path, String payload) throws Exception {
        return client.send(HttpRequest.newBuilder(endpoint(path))
                        .header("Authorization", "Bearer " + TOKEN)
                        .header("Content-Type", "application/json")
                        .PUT(HttpRequest.BodyPublishers.ofString(payload)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static String errorCode(HttpResponse<String> response) {
        return JsonParser.parseString(response.body()).getAsJsonObject()
                .getAsJsonObject("error").get("code").getAsString();
    }

    private static final class StubHost implements ServerBotControlHost {
        static final UUID BOT_UUID = UUID.fromString("12345678-1234-5678-9abc-def012345678");

        OnlineState onlineState = OnlineState.OFFLINE;
        double tps = 20.0;
        ServerBotGuardrail guardrail = ServerBotGuardrail.defaults();
        SleepMode lastSleepMode;

        @Override public boolean isEnabled() { return true; }

        @Override public StatusSnapshot status() {
            String runtimeMode = switch (onlineState) {
                case SERVER_BOT_ONLINE -> "server_bot";
                case CLIENT_ONLINE -> "client";
                case OFFLINE, HANDING_OVER -> null;
            };
            return new StatusSnapshot(onlineState, "world-abc", "minecraft:overworld",
                    new Coordinates(1.0, 64.0, 2.0), "整理仓库", tps,
                    Instant.parse("2026-11-29T09:00:00Z"), Instant.parse("2026-11-29T09:50:00Z"),
                    3000L, 1200L, guardrail, runtimeMode, "ServerBot", BOT_UUID);
        }

        @Override public WakeResult wake(WakeRequest request) {
            onlineState = OnlineState.SERVER_BOT_ONLINE;
            return new WakeResult(WakeStatus.WOKEN, "已唤醒", status(),
                    request.durationSeconds(), request.idleTimeoutSeconds());
        }

        @Override public SleepResult sleep(SleepRequest request) {
            lastSleepMode = request.mode();
            onlineState = OnlineState.OFFLINE;
            SessionSummary summary = new SessionSummary(
                    Instant.parse("2026-11-29T09:00:00Z"), Instant.parse("2026-11-29T10:00:00Z"),
                    request.reason(), List.of("整理矿石"), List.of("矿洞入口"), List.of("仓库"), 2);
            return new SleepResult(SleepStatus.SLEPT, "已休眠", summary);
        }

        @Override public ServerBotGuardrail guardrail() { return guardrail; }

        @Override public ServerBotGuardrail updateGuardrail(ServerBotGuardrail next) {
            guardrail = next;
            return guardrail;
        }

        @Override public ListeningSocketSwitchResult switchListeningSocket(int socketNumber, boolean persist) {
            throw new UnsupportedOperationException("管理端点测试用不到端口搬移");
        }
    }
}
