// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.gametest;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.stream.Stream;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;
import org.maiwithu.maicraft.bootstrap.serverbot.ServerBotRuntime;
import org.maiwithu.maicraft.server.bot.ServerBotPlayer;
import org.maiwithu.maicraft.server.control.ServerBotConfig;
import org.maiwithu.maicraft.server.control.ServerBotGuardrail;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 纯服务端 GameTest 共用 MCP 会话驱动：封装同端口 {@code /control/*} 与 {@code /mcp} 异步 HTTP 调用、
 * 每刻推进服务端运行现场、目标状态轮询及临时目录清理，供端到端游戏内验收复用。
 */
final class ServerBotMcpTestSession {
    private static final Logger LOG = LoggerFactory.getLogger(ServerBotMcpTestSession.class);
    private static final String TOKEN = "gametest-stage3-token";
    private static final String PROTOCOL_VERSION = "2025-11-25";

    private final GameTestHelper helper;
    private final MinecraftServer server;
    private final UUID botUuid;
    private final Path tempConfigDir;
    private final ServerBotRuntime runtime;
    private final Runnable extraCleanup;
    private final AtomicBoolean finished = new AtomicBoolean(false);
    private final AtomicBoolean pendingSuccess = new AtomicBoolean(false);
    private final AtomicReference<String> pendingFailure = new AtomicReference<>();
    private final HttpClient http = HttpClient.newHttpClient();
    private final String baseUrl;
    private final AtomicInteger rpcId = new AtomicInteger(1);
    private volatile String sessionId;

    private ServerBotMcpTestSession(GameTestHelper helper, UUID botUuid, Path tempConfigDir,
                                    ServerBotRuntime runtime, Runnable extraCleanup) {
        this.helper = helper;
        this.server = helper.getLevel().getServer();
        this.botUuid = botUuid;
        this.tempConfigDir = tempConfigDir;
        this.runtime = runtime;
        this.extraCleanup = extraCleanup == null ? () -> {} : extraCleanup;
        this.baseUrl = "http://127.0.0.1:" + runtime.listeningSocketNumber();
    }

    /** 启动测试专用服务端运行现场、唤醒服务端角色并完成 MCP 初始化后回调场景入口。 */
    static void start(GameTestHelper helper, String botName, UUID botUuid, String worldId,
                      BlockPos spawnPos, Runnable extraCleanup, Consumer<ServerBotMcpTestSession> onReady) {
        ServerLevel level = helper.getLevel();
        MinecraftServer server = level.getServer();
        Path tempConfigDir;
        try {
            tempConfigDir = Files.createTempDirectory("maicraft-stage3-gametest-");
            ServerBotGuardrail testGuardrail = new ServerBotGuardrail(
                    ServerBotGuardrail.DEFAULT_ZONE_ID, List.of(),
                    ServerBotGuardrail.DEFAULT_MAX_SESSION_DURATION_SECONDS,
                    ServerBotGuardrail.DEFAULT_IDLE_TIMEOUT_SECONDS, 0.0, true);
            ServerBotConfig config = new ServerBotConfig(
                    true, "127.0.0.1", 0, TOKEN, botName, botUuid, 4, 1800, testGuardrail);
            config.save(tempConfigDir);
        } catch (IOException failure) {
            helper.fail("创建纯服务端测试配置目录失败：" + failure.getMessage());
            return;
        }
        ServerBotRuntime runtime = ServerBotRuntime.create(server, tempConfigDir, worldId);
        if (!runtime.httpRunning() || runtime.listeningSocketNumber() <= 0) {
            cleanupResources(runtime, tempConfigDir, extraCleanup);
            helper.fail("纯服务端 HTTP 服务未能正常启动");
            return;
        }
        ServerBotMcpTestSession session = new ServerBotMcpTestSession(helper, botUuid, tempConfigDir, runtime, extraCleanup);
        helper.onEachTick(session::onTick);
        session.sendRaw(session.controlPost("/control/wake", "{\"reason\":\"阶段三端到端验收\"}"), response -> {
            if (response.statusCode() != 200) {
                session.fail("经 /control/wake 唤醒服务端角色失败：" + response.statusCode() + " " + response.body());
                return;
            }
            ServerBotPlayer bot = session.requireBot();
            if (bot == null) return;
            bot.setGameMode(GameType.SURVIVAL);
            bot.teleportTo(level, spawnPos.getX() + 0.5, spawnPos.getY(), spawnPos.getZ() + 0.5, -90.0F, 0.0F);
            bot.setDeltaMovement(Vec3.ZERO);
            bot.setHealth(bot.getMaxHealth());
            bot.getFoodData().setFoodLevel(20);
            bot.getFoodData().setSaturation(20.0F);
            session.ensureInitialized(() -> onReady.accept(session));
        });
    }

    ServerBotRuntime runtime() {
        return runtime;
    }

    private void onTick() {
        String error = pendingFailure.getAndSet(null);
        if (error != null) {
            helper.fail(error);
            return;
        }
        if (pendingSuccess.compareAndSet(true, false)) {
            helper.succeed();
            return;
        }
        if (!finished.get()) {
            try {
                runtime.tickEnd(server);
            } catch (Throwable failure) {
                LOG.error("纯服务端端到端测试每刻推进异常", failure);
                if (finished.compareAndSet(false, true)) {
                    cleanupResources(runtime, tempConfigDir, extraCleanup);
                }
                helper.fail("纯服务端每刻推进异常：" + failure.getClass().getSimpleName() + ": " + failure.getMessage());
            }
        }
    }

    /** 通过 MCP execute 下达目标并按每 4 刻轮询 goal(get) 直至终态，校验状态落在预期集合内。 */
    void executeAndAwait(String label, JsonObject arguments, Set<String> acceptedStatuses,
                         Consumer<JsonObject> onFinished) {
        ensureInitialized(() -> callTool("execute", arguments, reply -> {
            if (!isOk(reply)) {
                fail(label + " 下达失败：" + reply);
                return;
            }
            JsonObject data = reply.getAsJsonObject("data");
            if (handleTerminal(label, data, acceptedStatuses, onFinished)) return;
            if (finished.get()) return;
            long goalId = data.get("goal_id").getAsLong();
            pollGoal(label, goalId, 0, acceptedStatuses, onFinished);
        }));
    }

    private void pollGoal(String label, long goalId, int attempts, Set<String> acceptedStatuses,
                          Consumer<JsonObject> onFinished) {
        if (finished.get()) return;
        if (attempts > 180) {
            fail(label + " 轮询等待超时（goal_id=" + goalId + "）");
            return;
        }
        helper.runAfterDelay(4, () -> {
            if (finished.get()) return;
            callTool("goal", json("{\"operation\":\"get\",\"goal_id\":" + goalId + "}"), reply -> {
                if (!isOk(reply)) {
                    fail(label + " 查询目标失败：" + reply);
                    return;
                }
                JsonObject data = reply.getAsJsonObject("data");
                if (handleTerminal(label, data, acceptedStatuses, onFinished)) return;
                if (!finished.get()) {
                    pollGoal(label, goalId, attempts + 1, acceptedStatuses, onFinished);
                }
            });
        });
    }

    private boolean handleTerminal(String label, JsonObject data, Set<String> acceptedStatuses,
                                   Consumer<JsonObject> onFinished) {
        String state = str(data, "state");
        if ("finished".equals(state)) {
            JsonObject result = data.has("result") && data.get("result").isJsonObject()
                    ? data.getAsJsonObject("result") : null;
            String status = result == null ? "" : str(result, "status");
            if (acceptedStatuses.contains(status)) {
                onFinished.accept(data);
                return true;
            }
            fail(label + " 结束状态不符合预期（期望 " + acceptedStatuses + "）：" + data);
            return true;
        }
        if ("cancelled".equals(state)) {
            fail(label + " 被意外取消：" + data);
            return true;
        }
        return false;
    }

    /** 经真实同端口 /mcp 发起一次 tools/call 并把返回载荷投递回服务端主线程。 */
    void callTool(String toolName, JsonObject arguments, Consumer<JsonObject> onReply) {
        ensureInitialized(() -> {
            JsonObject params = new JsonObject();
            params.addProperty("name", toolName);
            params.add("arguments", arguments);
            JsonObject rpc = new JsonObject();
            rpc.addProperty("jsonrpc", "2.0");
            rpc.addProperty("id", rpcId.incrementAndGet());
            rpc.addProperty("method", "tools/call");
            rpc.add("params", params);
            sendRaw(mcpPost(rpc.toString(), sessionId), response -> {
                if (response.statusCode() != 200) {
                    fail("MCP tools/call(" + toolName + ") HTTP 状态异常：" + response.statusCode());
                    return;
                }
                JsonObject envelope = JsonParser.parseString(response.body()).getAsJsonObject();
                if (envelope.has("error")) {
                    fail("MCP tools/call(" + toolName + ") 返回 JSON-RPC 错误：" + envelope);
                    return;
                }
                JsonArray content = envelope.getAsJsonObject("result").getAsJsonArray("content");
                String payloadText = content.get(0).getAsJsonObject().get("text").getAsString();
                onReply.accept(JsonParser.parseString(payloadText).getAsJsonObject());
            });
        });
    }

    private void ensureInitialized(Runnable afterInit) {
        if (sessionId != null) {
            afterInit.run();
            return;
        }
        String initBody = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"parameters\":{"
                + "\"protocolVersion\":\"" + PROTOCOL_VERSION + "\",\"capabilities\":{},"
                + "\"clientInfo\":{\"name\":\"gametest\",\"version\":\"1.0\"}}}";
        sendRaw(mcpPost(initBody, null), response -> {
            if (response.statusCode() != 200) {
                fail("MCP initialize 失败：" + response.statusCode() + " " + response.body());
                return;
            }
            sessionId = response.headers().firstValue("MCP-Session-Id").orElse(null);
            if (sessionId == null || sessionId.isBlank()) {
                fail("MCP initialize 未返回 MCP-Session-Id");
                return;
            }
            afterInit.run();
        });
    }

    ServerBotPlayer requireBot() {
        if (server.getPlayerList().getPlayer(botUuid) instanceof ServerBotPlayer bot) {
            return bot;
        }
        fail("服务端角色当前不在 PlayerList 中");
        return null;
    }

    void succeed() {
        if (finished.compareAndSet(false, true)) {
            cleanupResources(runtime, tempConfigDir, extraCleanup);
            pendingSuccess.set(true);
        }
    }

    void fail(String message) {
        if (finished.compareAndSet(false, true)) {
            cleanupResources(runtime, tempConfigDir, extraCleanup);
            pendingFailure.set(message);
        }
    }

    private HttpRequest mcpPost(String payload, String currentSession) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(baseUrl + "/mcp"))
                .header("Authorization", "Bearer " + TOKEN)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .header("MCP-Protocol-Version", PROTOCOL_VERSION);
        if (currentSession != null) {
            builder.header("MCP-Session-Id", currentSession);
        }
        return builder.POST(HttpRequest.BodyPublishers.ofString(payload)).build();
    }

    HttpRequest controlPost(String path, String payload) {
        return HttpRequest.newBuilder(URI.create(baseUrl + path))
                .header("Authorization", "Bearer " + TOKEN)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(payload)).build();
    }

    void sendRaw(HttpRequest request, Consumer<HttpResponse<String>> onResponse) {
        CompletableFuture<HttpResponse<String>> future =
                http.sendAsync(request, HttpResponse.BodyHandlers.ofString());
        future.whenComplete((response, failure) -> server.execute(() -> {
            if (finished.get()) return;
            if (failure != null) {
                fail("异步 HTTP 请求失败：" + failure.getMessage());
                return;
            }
            try {
                onResponse.accept(response);
            } catch (Throwable error) {
                fail("端到端测试出现未捕获异常：" + error.getMessage());
            }
        }));
    }

    static void cleanupResources(ServerBotRuntime runtime, Path tempConfigDir, Runnable extraCleanup) {
        if (extraCleanup != null) {
            try {
                extraCleanup.run();
            } catch (RuntimeException ignored) {
                // 清理辅助状态失败不掩盖主结论。
            }
        }
        if (runtime != null) {
            runtime.close();
        }
        deleteRecursively(tempConfigDir);
    }

    static void deleteRecursively(Path directory) {
        if (directory == null || !Files.exists(directory)) return;
        try (Stream<Path> walk = Files.walk(directory)) {
            walk.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // 忽略临时文件删除错误。
                }
            });
        } catch (IOException ignored) {
            // 忽略临时目录遍历错误。
        }
    }

    static JsonObject json(String raw) {
        return JsonParser.parseString(raw).getAsJsonObject();
    }

    static boolean isOk(JsonObject reply) {
        return reply != null && reply.has("ok") && reply.get("ok").getAsBoolean();
    }

    static String errorCode(JsonObject reply) {
        if (reply == null || !reply.has("error") || !reply.get("error").isJsonObject()) return "";
        return str(reply.getAsJsonObject("error"), "code");
    }

    static String str(JsonObject object, String key) {
        if (object == null || !object.has(key)) return "";
        JsonElement value = object.get(key);
        return value.isJsonPrimitive() ? value.getAsString() : "";
    }
}
