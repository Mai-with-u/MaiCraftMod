// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.gametest;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.authlib.GameProfile;
import com.mojang.brigadier.CommandDispatcher;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import org.maiwithu.maicraft.bootstrap.serverbot.ServerBotRuntime;
import org.maiwithu.maicraft.kernel.event.CursorLog;
import org.maiwithu.maicraft.kernel.event.StoredEventJournal;
import org.maiwithu.maicraft.server.CharacterAccountCommand;
import org.maiwithu.maicraft.server.CharacterAccounts;
import org.maiwithu.maicraft.server.bot.ServerBotConnection;
import org.maiwithu.maicraft.server.bot.ServerBotPlayer;
import org.maiwithu.maicraft.server.control.ServerBotConfig;
import org.maiwithu.maicraft.server.control.ServerBotGuardrail;

/**
 * 服务端控制宿主、同端口 HTTP（/control/*）、/mai bot 命令、安全策略持久化与事件落盘的游戏内联调核对。
 * 使用临时配置目录与随机端口 0 驱动真实服务端，异步发起 HTTP 请求避免阻塞服务端主线程导致死锁。
 */
public final class ServerBotControlGameChecks {
    private static final String TOKEN = "gametest-control-token";

    private ServerBotControlGameChecks() {}

    /**
     * 全链路实测：GET /control/status -> POST /control/wake -> /mai bot status ->
     * PUT /control/schedule 持久化保留 characterAccounts -> POST /control/sleep ->
     * /mai bot wake + 真人登录交接与 StoredEventJournal 事件落盘无重复。
     */
    public static void controlHttpCommandScheduleAndHandoverEvents(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        MinecraftServer server = level.getServer();
        for (int x = 1; x <= 7; x++) {
            for (int z = 1; z <= 7; z++) {
                helper.setBlock(x, 1, z, Blocks.STONE);
            }
        }
        UUID botUuid = UUID.randomUUID();
        String worldId = UUID.randomUUID().toString().replace("-", "")
                + UUID.randomUUID().toString().replace("-", "");
        Path tempConfigDir;
        try {
            tempConfigDir = Files.createTempDirectory("maicraft-server-bot-gametest-");
            writeInitialConfig(tempConfigDir, botUuid);
        } catch (IOException failure) {
            helper.fail("创建临时服务端配置目录失败：" + failure.getMessage());
            return;
        }

        ServerBotRuntime runtime = ServerBotRuntime.create(server, tempConfigDir, worldId);
        if (!runtime.httpRunning() || runtime.listeningSocketNumber() <= 0) {
            cleanup(runtime, tempConfigDir, null, null, null);
            helper.fail("服务端角色 HTTP 服务未能使用端口 0 正常启动");
            return;
        }

        CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();
        CharacterAccountCommand.register(dispatcher, CharacterAccounts.read(tempConfigDir),
                ignored -> { }, runtime.host());

        Scenario scenario = new Scenario(helper, level, server, botUuid, tempConfigDir, runtime, dispatcher);
        scenario.start();
    }

    /**
     * 端口搬移全链路实测：/mai bot port &lt;空闲端口&gt; save 后，监听真的搬过去、
     * 新端口带口令的 /control/* 可达、配置写回 port 且 characterAccounts 保留。
     */
    public static void listeningSocketSwitchMovesServiceConfigAndKeepsAccounts(GameTestHelper helper) {
        MinecraftServer server = helper.getLevel().getServer();
        UUID botUuid = UUID.randomUUID();
        String worldId = UUID.randomUUID().toString().replace("-", "")
                + UUID.randomUUID().toString().replace("-", "");
        Path tempConfigDir;
        try {
            tempConfigDir = Files.createTempDirectory("maicraft-socket-switch-gametest-");
            writeInitialConfig(tempConfigDir, botUuid);
        } catch (IOException failure) {
            helper.fail("创建临时服务端配置目录失败：" + failure.getMessage());
            return;
        }

        ServerBotRuntime runtime = ServerBotRuntime.create(server, tempConfigDir, worldId);
        if (!runtime.httpRunning() || runtime.listeningSocketNumber() <= 0) {
            cleanup(runtime, tempConfigDir, null, null, null);
            helper.fail("服务端角色 HTTP 服务未能使用端口 0 正常启动");
            return;
        }

        // 探一个空闲端口：临时绑定拿到系统分配的端口就释放；测试 JVM 内竞争窗口极小，绑失败如实报失败。
        int targetSocket;
        try (ServerSocket probe = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            targetSocket = probe.getLocalPort();
        } catch (IOException failure) {
            cleanup(runtime, tempConfigDir, null, null, null);
            helper.fail("探测空闲端口失败：" + failure.getMessage());
            return;
        }

        CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();
        CharacterAccountCommand.register(dispatcher, CharacterAccounts.read(tempConfigDir),
                ignored -> { }, runtime.host());
        List<String> feedback = new ArrayList<>();
        CommandSourceStack source = new CommandSourceStack(new CommandSource() {
            @Override public void sendSystemMessage(Component message) {
                feedback.add(message.getString());
            }

            @Override public boolean acceptsSuccess() { return true; }
            @Override public boolean acceptsFailure() { return true; }
            @Override public boolean shouldInformAdmins() { return false; }
        }, Vec3.ZERO, Vec2.ZERO, helper.getLevel(), 3, "gametest", Component.literal("gametest"), server, null);
        int result;
        try {
            result = dispatcher.execute("mai bot port " + targetSocket + " save", source);
        } catch (Exception failure) {
            cleanup(runtime, tempConfigDir, null, null, null);
            helper.fail("搬移命令执行异常：" + failure.getMessage());
            return;
        }
        if (result != 1 || feedback.isEmpty() || !feedback.getFirst().contains(String.valueOf(targetSocket))) {
            cleanup(runtime, tempConfigDir, null, null, null);
            helper.fail("搬移命令没有如实回报新端口（返回 " + result + "）：" + feedback);
            return;
        }
        if (runtime.listeningSocketNumber() != targetSocket) {
            cleanup(runtime, tempConfigDir, null, null, null);
            helper.fail("监听没有搬到目标端口 " + targetSocket + "，实际：" + runtime.listeningSocketNumber());
            return;
        }
        try {
            JsonObject written = JsonParser.parseString(Files.readString(
                    tempConfigDir.resolve(ServerBotConfig.FILE_NAME), StandardCharsets.UTF_8)).getAsJsonObject();
            int savedSocket = written.getAsJsonObject(ServerBotConfig.KEY).get("port").getAsInt();
            if (savedSocket != targetSocket || written.getAsJsonArray("characterAccounts").size() != 1) {
                cleanup(runtime, tempConfigDir, null, null, null);
                helper.fail("配置写回不完整（port=" + savedSocket + "）：" + written);
                return;
            }
        } catch (IOException failure) {
            cleanup(runtime, tempConfigDir, null, null, null);
            helper.fail("读取写回配置失败：" + failure.getMessage());
            return;
        }

        // 异步在新端口带口令查一次 /control/status：真的可达才算搬移完成；不阻塞服务端主线程。
        HttpRequest request = HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + targetSocket + "/control/status"))
                .header("Authorization", "Bearer " + TOKEN).GET().build();
        HttpClient.newHttpClient().sendAsync(request, HttpResponse.BodyHandlers.ofString())
                .whenComplete((response, failure) -> server.execute(() -> {
                    if (failure != null || response.statusCode() != 200) {
                        cleanup(runtime, tempConfigDir, null, null, null);
                        // 异步回包由服务器任务执行，交给测试刻报告错误，避免服务器只记异常而测试等到超时。
                        helper.runAfterDelay(1, () -> helper.fail("新端口 /control/status 不可达（"
                                + (failure == null ? response.statusCode() : failure.getMessage()) + "）"));
                        return;
                    }
                    cleanup(runtime, tempConfigDir, null, null, null);
                    helper.succeed();
                }));
    }

    private static void writeInitialConfig(Path configDir, UUID botUuid) throws IOException {
        Path file = configDir.resolve(ServerBotConfig.FILE_NAME);
        Files.writeString(file, "{\"characterAccounts\":[\"KeepAccount\"]}\n", StandardCharsets.UTF_8);
        // GameTestServer 并发冷启动多个测试时首刻 TPS 可能瞬时抖动，测试初始配置关闭低 TPS 门槛以稳定联调。
        ServerBotGuardrail testGuardrail = new ServerBotGuardrail(
                ServerBotGuardrail.DEFAULT_ZONE_ID, List.of(),
                ServerBotGuardrail.DEFAULT_MAX_SESSION_DURATION_SECONDS,
                ServerBotGuardrail.DEFAULT_IDLE_TIMEOUT_SECONDS, 0.0, true);
        ServerBotConfig config = new ServerBotConfig(
                true, "127.0.0.1", 0, TOKEN, "ControlBot", botUuid, 4, 1800, testGuardrail);
        config.save(configDir);
    }

    private static void cleanup(ServerBotRuntime runtime, Path tempConfigDir, MinecraftServer server,
                                ServerPlayer realPlayer, ServerBotConnection realConnection) {
        if (server != null && realPlayer != null) {
            try {
                server.getPlayerList().remove(realPlayer);
            } catch (RuntimeException ignored) {
                // 收尾时玩家可能已不在玩家列表，忽略。
            }
        }
        if (realConnection != null) {
            try {
                realConnection.disconnect(Component.literal("gametest_cleanup"));
            } catch (RuntimeException ignored) {
                // 收尾清理忽略已关闭连接。
            }
        }
        if (runtime != null) {
            runtime.close();
        }
        if (tempConfigDir != null && Files.exists(tempConfigDir)) {
            try (Stream<Path> walk = Files.walk(tempConfigDir)) {
                walk.sorted(Comparator.reverseOrder()).forEach(path -> {
                    try {
                        Files.deleteIfExists(path);
                    } catch (IOException ignored) {
                        // 临时目录清理失败不影响测试结果。
                    }
                });
            } catch (IOException ignored) {
                // 临时目录遍历失败不影响主流程。
            }
        }
    }

    /** 串行推进异步 HTTP 与主线程游戏内操作的联调状态机，避免在服务端主线程同步等 HTTP 产生死锁。 */
    private static final class Scenario {
        private final GameTestHelper helper;
        private final ServerLevel level;
        private final MinecraftServer server;
        private final UUID botUuid;
        private final Path tempConfigDir;
        private final ServerBotRuntime runtime;
        private final CommandDispatcher<CommandSourceStack> dispatcher;
        private final HttpClient http = HttpClient.newHttpClient();
        private final String baseUrl;

        private ServerPlayer realPlayer;
        private ServerBotConnection realConnection;

        private Scenario(GameTestHelper helper, ServerLevel level, MinecraftServer server, UUID botUuid,
                         Path tempConfigDir, ServerBotRuntime runtime,
                         CommandDispatcher<CommandSourceStack> dispatcher) {
            this.helper = helper;
            this.level = level;
            this.server = server;
            this.botUuid = botUuid;
            this.tempConfigDir = tempConfigDir;
            this.runtime = runtime;
            this.dispatcher = dispatcher;
            this.baseUrl = "http://127.0.0.1:" + runtime.listeningSocketNumber();
        }

        void start() {
            // 第一步：先核对无口令 401，再异步查询初始 /control/status。
            HttpRequest unauthenticated = HttpRequest.newBuilder(URI.create(baseUrl + "/control/status")).GET().build();
            sendAsync(unauthenticated, response -> {
                if (response.statusCode() != 401) {
                    fail("未带 Bearer 口令访问 /control/status 应返回 401，实际：" + response.statusCode());
                    return;
                }
                checkInitialStatus();
            });
        }

        private void checkInitialStatus() {
            sendAsync(authorizedGet("/control/status"), response -> {
                if (response.statusCode() != 200) {
                    fail("初始 /control/status 应返回 200，实际：" + response.statusCode() + " " + response.body());
                    return;
                }
                JsonObject json = JsonParser.parseString(response.body()).getAsJsonObject();
                if (!"OFFLINE".equals(json.get("state").getAsString())
                        || !"ControlBot".equals(json.get("character_name").getAsString())
                        || !botUuid.toString().equals(json.get("player_uuid").getAsString())) {
                    fail("初始状态字段不符合接口约定：" + json);
                    return;
                }
                wakeViaHttp();
            });
        }

        private void wakeViaHttp() {
            sendAsync(authorizedPost("/control/wake", "{\"reason\":\"gametest唤醒\"}"), response -> {
                if (response.statusCode() != 200) {
                    fail("POST /control/wake 失败：" + response.statusCode() + " " + response.body());
                    return;
                }
                JsonObject json = JsonParser.parseString(response.body()).getAsJsonObject();
                if (!"SERVER_BOT_ONLINE".equals(json.get("state").getAsString())
                        || !"server_bot".equals(json.get("runtime_mode").getAsString())) {
                    fail("唤醒后响应状态或运行模式不匹配：" + json);
                    return;
                }
                if (!(server.getPlayerList().getPlayer(botUuid) instanceof ServerBotPlayer)) {
                    fail("HTTP 唤醒后服务端角色未进入 PlayerList");
                    return;
                }
                // 在主线程验证 /mai bot status 命令能直接读到当前在线态。
                List<String> feedback = new ArrayList<>();
                int result = executeCommand("mai bot status", feedback);
                if (result != 1 || feedback.isEmpty() || !feedback.getFirst().contains("SERVER_BOT_ONLINE")) {
                    fail("/mai bot status 未返回预期在线态，result=" + result + " feedback=" + feedback);
                    return;
                }
                updateScheduleViaHttp();
            });
        }

        private void updateScheduleViaHttp() {
            // 测试并发冷启动时瞬时 TPS 可能抖动，校验策略改写与持久化时保持 min_tps=0.0 避免误拒后续 /mai bot wake。
            String body = "{\"zone_id\":\"Asia/Shanghai\",\"max_session_duration_seconds\":3600,\"min_tps\":0.0}";
            sendAsync(authorizedPut("/control/schedule", body), response -> {
                if (response.statusCode() != 200) {
                    fail("PUT /control/schedule 失败：" + response.statusCode() + " " + response.body());
                    return;
                }
                Path file = tempConfigDir.resolve(ServerBotConfig.FILE_NAME);
                JsonObject raw = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8))
                        .getAsJsonObject();
                if (!raw.has("characterAccounts")
                        || !"KeepAccount".equals(raw.getAsJsonArray("characterAccounts").get(0).getAsString())) {
                    fail("PUT /control/schedule 写回配置时未保留 characterAccounts：" + raw);
                    return;
                }
                ServerBotConfig persisted = ServerBotConfig.read(tempConfigDir);
                if (!"Asia/Shanghai".equals(persisted.guardrail().zoneId())
                        || persisted.guardrail().maxSessionDurationSeconds() != 3600) {
                    fail("PUT /control/schedule 持久化值不匹配：" + persisted.guardrail());
                    return;
                }
                sleepViaHttp();
            });
        }

        private void sleepViaHttp() {
            sendAsync(authorizedPost("/control/sleep", "{\"mode\":\"graceful\",\"reason\":\"gametest休眠\"}"), response -> {
                if (response.statusCode() != 200) {
                    fail("POST /control/sleep 失败：" + response.statusCode() + " " + response.body());
                    return;
                }
                JsonObject json = JsonParser.parseString(response.body()).getAsJsonObject();
                if (!"slept".equals(json.get("status").getAsString())
                        || !"gametest休眠".equals(json.getAsJsonObject("summary").get("end_reason").getAsString())) {
                    fail("休眠响应摘要不匹配：" + json);
                    return;
                }
                if (server.getPlayerList().getPlayer(botUuid) != null) {
                    fail("HTTP 休眠后服务端角色仍残留在 PlayerList");
                    return;
                }
                verifyWakeCommandAndHandover();
            });
        }

        private void verifyWakeCommandAndHandover() {
            List<String> feedback = new ArrayList<>();
            int wakeResult = executeCommand("mai bot wake 交接前上线", feedback);
            if (wakeResult != 1) {
                fail("/mai bot wake 执行失败：" + feedback);
                return;
            }
            if (!(server.getPlayerList().getPlayer(botUuid) instanceof ServerBotPlayer bot)) {
                fail("/mai bot wake 后角色未进入 PlayerList");
                return;
            }
            BlockPos stand = helper.absolutePos(new BlockPos(4, 2, 4));
            bot.teleportTo(level, stand.getX() + 0.5, stand.getY(), stand.getZ() + 0.5, 0.0F, 0.0F);
            bot.getInventory().setItem(0, new ItemStack(Items.DIAMOND, 2));

            // 同 UUID 真人登录触发原子交接，并在落盘前经交接回调追加一条 session_handover 事件。
            GameProfile sharedProfile = new GameProfile(botUuid, "ControlBot");
            realPlayer = new ServerPlayer(server, level, sharedProfile, ClientInformation.createDefault());
            realConnection = new ServerBotConnection();
            server.getPlayerList().placeNewPlayer(realConnection, realPlayer,
                    CommonListenerCookie.createInitial(sharedProfile, false));

            ItemStack inherited = realPlayer.getInventory().getItem(0);
            if (!inherited.is(Items.DIAMOND) || inherited.getCount() != 2) {
                fail("真人交接未继承服务端角色落盘物品：" + inherited);
                return;
            }
            // 核对持久化事件日志：两趟上线与两趟交接/休眠各 1 条，共 4 条无重复。
            StoredEventJournal journal = runtime.host().journal();
            if (journal == null) {
                fail("持久化事件日志未打开");
                return;
            }
            // 同服其他玩家的进退也会入库。先按事件种类筛选，再逐条核对两次上线与两次交接，重复也要报错。
            CursorLog.Page<StoredEventJournal.Entry> page = journal.read(null, 0, entry -> {
                String kind = entry.payload().get("kind").getAsString();
                return kind.equals("session_started") || kind.equals("session_handover");
            }, StoredEventJournal.DEFAULT_CAPACITY);
            List<String> kinds = page.events().stream().map(entry -> entry.payload().get("kind").getAsString()).toList();
            if (!kinds.equals(List.of("session_started", "session_handover", "session_started", "session_handover"))) {
                fail("两轮启动和交接事件顺序或数量不对：" + kinds);
                return;
            }
            String firstReason = page.events().get(1).payload()
                    .getAsJsonObject("session_handover").get("handover_reason").getAsString();
            if (!firstReason.equals("gametest休眠")) {
                fail("首轮休眠事件的原因不对：" + firstReason);
                return;
            }
            String fourthReason = page.events().get(3).payload()
                    .getAsJsonObject("session_handover").get("handover_reason").getAsString();
            if (!fourthReason.contains("真人")) {
                fail("真人交接事件的原因为：" + fourthReason);
                return;
            }
            // 最后异步查询 /control/status，核对 CLIENT_ONLINE 与 runtime_mode=client。
            sendAsync(authorizedGet("/control/status"), response -> {
                if (response.statusCode() != 200) {
                    fail("交接后 /control/status 失败：" + response.statusCode());
                    return;
                }
                JsonObject json = JsonParser.parseString(response.body()).getAsJsonObject();
                if (!"CLIENT_ONLINE".equals(json.get("state").getAsString())
                        || !"client".equals(json.get("runtime_mode").getAsString())) {
                    fail("真人在线后 /control/status 应报 CLIENT_ONLINE 与 client，实际：" + json);
                    return;
                }
                cleanup(runtime, tempConfigDir, server, realPlayer, realConnection);
                helper.succeed();
            });
        }

        private int executeCommand(String command, List<String> feedback) {
            CommandSource sink = new CommandSource() {
                @Override public void sendSystemMessage(Component message) {
                    feedback.add(message.getString());
                }

                @Override public boolean acceptsSuccess() { return true; }
                @Override public boolean acceptsFailure() { return true; }
                @Override public boolean shouldInformAdmins() { return false; }
            };
            CommandSourceStack source = new CommandSourceStack(sink, Vec3.ZERO, Vec2.ZERO, level, 3,
                    "gametest", Component.literal("gametest"), server, null);
            try {
                return dispatcher.execute(command, source);
            } catch (Exception failure) {
                feedback.add(failure.getMessage());
                return 0;
            }
        }

        private HttpRequest authorizedGet(String path) {
            return HttpRequest.newBuilder(URI.create(baseUrl + path))
                    .header("Authorization", "Bearer " + TOKEN).GET().build();
        }

        private HttpRequest authorizedPost(String path, String payload) {
            return HttpRequest.newBuilder(URI.create(baseUrl + path))
                    .header("Authorization", "Bearer " + TOKEN)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(payload)).build();
        }

        private HttpRequest authorizedPut(String path, String payload) {
            return HttpRequest.newBuilder(URI.create(baseUrl + path))
                    .header("Authorization", "Bearer " + TOKEN)
                    .header("Content-Type", "application/json")
                    .PUT(HttpRequest.BodyPublishers.ofString(payload)).build();
        }

        private void sendAsync(HttpRequest request, CheckedConsumer<HttpResponse<String>> onResponse) {
            CompletableFuture<HttpResponse<String>> future =
                    http.sendAsync(request, HttpResponse.BodyHandlers.ofString());
            future.whenComplete((response, failure) -> server.execute(() -> {
                if (failure != null) {
                    fail("异步 HTTP 请求失败：" + failure.getMessage());
                    return;
                }
                try {
                    onResponse.accept(response);
                } catch (Throwable error) {
                    fail("联调步骤出现未捕获异常：" + error.getMessage());
                }
            }));
        }

        private void fail(String message) {
            cleanup(runtime, tempConfigDir, server, realPlayer, realConnection);
            // HTTP 回调在服务器任务中执行，只有测试刻抛出的断言才能被 GameTest 记为本场失败。
            helper.runAfterDelay(1, () -> helper.fail(message));
        }
    }

    @FunctionalInterface
    private interface CheckedConsumer<T> {
        void accept(T value) throws Exception;
    }
}
