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
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import org.maiwithu.maicraft.bootstrap.serverbot.ServerBotRuntime;
import org.maiwithu.maicraft.kernel.event.CursorLog;
import org.maiwithu.maicraft.kernel.event.StoredEventJournal;
import org.maiwithu.maicraft.server.bot.ServerBotPlayer;
import org.maiwithu.maicraft.server.control.ServerBotConfig;
import org.maiwithu.maicraft.server.control.ServerBotGuardrail;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 纯服务端首批 11 项能力闭环与在线态门控的端到端游戏内测试：
 * 经同端口真实 HTTP（{@code /control/*} 与 {@code /mcp}）依次验证离线态门控、{@code lookup} 服务端能力筛选、
 * 唤醒与 {@code observe} 视图（含 {@code picture -> unavailable}）、{@code chat}、{@code body_language}、
 * {@code eat}、{@code equip}、{@code drop}、{@code remember}、{@code reserve}、{@code timer}、{@code sequence}、
 * {@code events}，以及休眠后的离线门控与持久化事件日志落盘无重复。
 */
public final class ServerBotMvpGameChecks {
    private static final Logger LOG = LoggerFactory.getLogger(ServerBotMvpGameChecks.class);
    private static final String TOKEN = "gametest-mvp-token";
    private static final String PROTOCOL_VERSION = "2025-11-25";

    private ServerBotMvpGameChecks() {}

    /** 在真实服务端世界中跑通纯服务端 11 项能力与在线态门控全链路。 */
    public static void serverBotMvpElevenAbilitiesAndOnlineStateGate(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        MinecraftServer server = level.getServer();
        for (int x = 0; x <= 8; x++) {
            for (int z = 0; z <= 8; z++) {
                helper.setBlock(x, 1, z, Blocks.STONE);
            }
        }
        UUID botUuid = UUID.randomUUID();
        String worldId = UUID.randomUUID().toString().replace("-", "")
                + UUID.randomUUID().toString().replace("-", "");
        Path tempConfigDir;
        try {
            tempConfigDir = Files.createTempDirectory("maicraft-server-mvp-gametest-");
            // GameTestServer 并发冷启动多个测试时瞬时 TPS 可能抖动，测试环境关闭低 TPS 门槛避免误拒唤醒。
            ServerBotGuardrail testGuardrail = new ServerBotGuardrail(
                    ServerBotGuardrail.DEFAULT_ZONE_ID, List.of(),
                    ServerBotGuardrail.DEFAULT_MAX_SESSION_DURATION_SECONDS,
                    ServerBotGuardrail.DEFAULT_IDLE_TIMEOUT_SECONDS, 0.0, true);
            ServerBotConfig config = new ServerBotConfig(
                    true, "127.0.0.1", 0, TOKEN, "MvpBot", botUuid, 4, 1800, testGuardrail);
            config.save(tempConfigDir);
        } catch (IOException failure) {
            helper.fail("创建纯服务端 MVP 临时配置目录失败：" + failure.getMessage());
            return;
        }

        ServerBotRuntime runtime = ServerBotRuntime.create(server, tempConfigDir, worldId);
        if (!runtime.httpRunning() || runtime.listeningSocketNumber() <= 0) {
            cleanup(runtime, tempConfigDir);
            helper.fail("纯服务端 MVP HTTP 服务未能使用端口 0 正常启动");
            return;
        }

        AtomicBoolean finished = new AtomicBoolean(false);
        AtomicBoolean pendingSuccess = new AtomicBoolean(false);
        AtomicReference<String> pendingFailure = new AtomicReference<>();
        // 测试现场独立于默认启动实例，需每刻驱动世界作用域刷新场景、排空 MCP 队列并推进任务；
        // 异步回调里的成功与失败均在此处由 GameTest 框架栈帧提交，避免多批次 GameTestRunner 漏收非刻内完成通知。
        helper.onEachTick(() -> {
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
                    LOG.error("纯服务端 MVP 每刻推进异常", failure);
                    if (finished.compareAndSet(false, true)) {
                        cleanup(runtime, tempConfigDir);
                    }
                    helper.fail("纯服务端每刻推进异常：" + failure.getClass().getSimpleName() + ": " + failure.getMessage());
                }
            }
        });
        new MvpRun(helper, level, server, botUuid, tempConfigDir, runtime, finished, pendingSuccess, pendingFailure).start();
    }

    private static void cleanup(ServerBotRuntime runtime, Path tempConfigDir) {
        if (runtime != null) {
            runtime.close();
        }
        if (tempConfigDir != null && Files.exists(tempConfigDir)) {
            try (Stream<Path> walk = Files.walk(tempConfigDir)) {
                walk.sorted(Comparator.reverseOrder()).forEach(path -> {
                    try {
                        Files.deleteIfExists(path);
                    } catch (IOException ignored) {
                        // 临时目录删除失败不影响测试结论。
                    }
                });
            } catch (IOException ignored) {
                // 临时目录遍历失败不影响收尾。
            }
        }
    }

    /** 串行推进异步 HTTP 调用与服务端主线程核对的状态机，避免主线程同步等待死锁。 */
    private static final class MvpRun {
        private final GameTestHelper helper;
        private final ServerLevel level;
        private final MinecraftServer server;
        private final UUID botUuid;
        private final Path tempConfigDir;
        private final ServerBotRuntime runtime;
        private final AtomicBoolean finished;
        private final AtomicBoolean pendingSuccess;
        private final AtomicReference<String> pendingFailure;
        private final HttpClient http = HttpClient.newHttpClient();
        private final String baseUrl;
        private final AtomicInteger rpcId = new AtomicInteger(1);
        private volatile String sessionId;

        private MvpRun(GameTestHelper helper, ServerLevel level, MinecraftServer server, UUID botUuid,
                       Path tempConfigDir, ServerBotRuntime runtime, AtomicBoolean finished,
                       AtomicBoolean pendingSuccess, AtomicReference<String> pendingFailure) {
            this.helper = helper;
            this.level = level;
            this.server = server;
            this.botUuid = botUuid;
            this.tempConfigDir = tempConfigDir;
            this.runtime = runtime;
            this.finished = finished;
            this.pendingSuccess = pendingSuccess;
            this.pendingFailure = pendingFailure;
            this.baseUrl = "http://127.0.0.1:" + runtime.listeningSocketNumber();
        }

        void start() {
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
                verifyOfflineGateAndLookup();
            });
        }

        private void verifyOfflineGateAndLookup() {
            callTool("observe", json("{\"what\":\"self\"}"), observeReply -> {
                if (isOk(observeReply)
                        || !"not_in_world".equals(errorCode(observeReply))
                        || !errorMessage(observeReply).contains("offline")) {
                    fail("离线态 observe(self) 应报 not_in_world 并含 offline，实际：" + observeReply);
                    return;
                }
                callTool("lookup", json("{\"topic\":\"abilities\"}"), lookupReply -> {
                    if (!isOk(lookupReply)) {
                        fail("离线态 lookup(abilities) 应成功，实际：" + lookupReply);
                        return;
                    }
                    String text = lookupReply.toString();
                    for (String ability : List.of("maicraft:chat", "maicraft:body_language", "maicraft:eat",
                            "maicraft:equip", "maicraft:drop", "maicraft:remember", "maicraft:reserve",
                            "maicraft:timer", "maicraft:sequence")) {
                        if (!text.contains(ability)) {
                            fail("服务端 lookup(abilities) 缺少能力 " + ability + "：" + lookupReply);
                            return;
                        }
                    }
                    if (text.contains("maicraft:quest")) {
                        fail("服务端 lookup(abilities) 不应包含纯客户端能力 maicraft:quest");
                        return;
                    }
                    wakeAndVerifyObserve();
                });
            });
        }

        private void wakeAndVerifyObserve() {
            sendRaw(controlPost("/control/wake", "{\"reason\":\"mvp能力验收\"}"), response -> {
                if (response.statusCode() != 200) {
                    fail("唤醒服务端角色失败：" + response.statusCode() + " " + response.body());
                    return;
                }
                ServerBotPlayer bot = requireBot();
                if (bot == null) return;
                BlockPos stand = helper.absolutePos(new BlockPos(4, 2, 4));
                bot.teleportTo(level, stand.getX() + 0.5, stand.getY(), stand.getZ() + 0.5, 0.0F, 0.0F);
                bot.setDeltaMovement(0.0, 0.0, 0.0);

                callTool("observe", json("{\"what\":\"self\"}"), selfReply -> {
                    if (!isOk(selfReply)) {
                        fail("在线 observe(self) 失败：" + selfReply);
                        return;
                    }
                    callTool("observe", json("{\"what\":\"scene\"}"), sceneReply -> {
                        if (!isOk(sceneReply)) {
                            fail("在线 observe(scene) 失败：" + sceneReply);
                            return;
                        }
                        callTool("observe", json("{\"what\":\"menu\"}"), menuReply -> {
                            if (!isOk(menuReply)
                                    || menuReply.getAsJsonObject("data").get("open").getAsBoolean()) {
                                fail("在线常规背包态 observe(menu) 应返回 ok=true 且 open=false，实际：" + menuReply);
                                return;
                            }
                            callTool("observe", json("{\"what\":\"picture\"}"), pictureReply -> {
                                if (isOk(pictureReply) || !"unavailable".equals(errorCode(pictureReply))) {
                                    fail("纯服务端 observe(picture) 应返回 unavailable，实际：" + pictureReply);
                                    return;
                                }
                                // 唤醒后事件流仅有首条会话上线事件，此时核对 events(topic=self) 实时可见 session_started。
                                callTool("events", json("{\"topic\":\"self\",\"after_cursor\":0,\"wait_ms\":0}"),
                                        wakeEvents -> {
                                            if (!isOk(wakeEvents) || !wakeEvents.toString().contains("session_started")) {
                                                fail("唤醒后 events(topic=self) 缺少 session_started 事件：" + wakeEvents);
                                                return;
                                            }
                                            runChatAndBodyLanguage();
                                        });
                            });
                        });
                    });
                });
            });
        }

        private void runChatAndBodyLanguage() {
            executeAndAwait("chat", json("{\"goal\":{\"ability\":\"maicraft:chat\",\"purpose\":\"打招呼\","
                    + "\"parameters\":{\"message\":\"纯服务端你好\"}}}"), () ->
                    executeAndAwait("body_language.swing", json("{\"goal\":{\"ability\":\"maicraft:body_language\","
                            + "\"purpose\":\"挥手\",\"parameters\":{\"operation\":\"swing\",\"count\":1}}}"), () ->
                            executeAndAwait("body_language.crouch", json("{\"goal\":{\"ability\":\"maicraft:body_language\","
                                    + "\"purpose\":\"蹲起\",\"parameters\":{\"operation\":\"crouch\",\"count\":1}}}"),
                                    this::runEatAndEquip)));
        }

        private void runEatAndEquip() {
            ServerBotPlayer bot = requireBot();
            if (bot == null) return;
            // GameTestServer 默认以创造模式生成玩家，切到生存模式以真实检验进食耗料与恢复饱食度。
            // 饱食度设到 14：熟牛排回复 8 点（14 + 8 > 20），不会在异步 HTTP 下达 eat 前触发空闲态 HungerNeed 提前自吃，
            // 同时仍低于满食度 20，可真实检验手动 execute(eat) 消耗 1 块熟牛排并提升饱食度。
            bot.setGameMode(GameType.SURVIVAL);
            bot.getInventory().clearContent();
            bot.getFoodData().setFoodLevel(14);
            bot.getFoodData().setSaturation(0.0F);
            bot.getInventory().setItem(0, new ItemStack(Items.COOKED_BEEF, 2));

            executeAndAwait("eat", json("{\"goal\":{\"ability\":\"maicraft:eat\",\"purpose\":\"吃熟牛排\","
                    + "\"parameters\":{\"item\":\"minecraft:cooked_beef\",\"count\":1}}}"), () -> {
                ServerBotPlayer afterEat = requireBot();
                if (afterEat == null) return;
                int beefLeft = afterEat.getInventory().countItem(Items.COOKED_BEEF);
                int foodLevel = afterEat.getFoodData().getFoodLevel();
                if (beefLeft != 1 || foodLevel <= 14) {
                    fail("进食后牛排数量或饱食度未如实变化：beefLeft=" + beefLeft + " foodLevel=" + foodLevel);
                    return;
                }
                // 把铁胸甲放在主背包第 9 格，验证服务端菜单动作能从主背包直接穿到胸甲槽。
                afterEat.getInventory().setItem(9, new ItemStack(Items.IRON_CHESTPLATE, 1));
                executeAndAwait("equip", json("{\"goal\":{\"ability\":\"maicraft:equip\",\"purpose\":\"穿铁胸甲\","
                        + "\"parameters\":{\"operation\":\"equip\",\"slot\":\"chest\","
                        + "\"item\":\"minecraft:iron_chestplate\"}}}"), () -> {
                    ServerBotPlayer afterEquip = requireBot();
                    if (afterEquip == null) return;
                    if (!afterEquip.getItemBySlot(EquipmentSlot.CHEST).is(Items.IRON_CHESTPLATE)) {
                        fail("穿戴后胸甲槽未变成铁胸甲：" + afterEquip.getItemBySlot(EquipmentSlot.CHEST));
                        return;
                    }
                    runDropRememberReserve();
                });
            });
        }

        private void runDropRememberReserve() {
            ServerBotPlayer bot = requireBot();
            if (bot == null) return;
            bot.getInventory().setItem(1, new ItemStack(Items.COBBLESTONE, 4));
            executeAndAwait("drop", json("{\"goal\":{\"ability\":\"maicraft:drop\",\"purpose\":\"丢圆石\","
                    + "\"parameters\":{\"item\":\"minecraft:cobblestone\",\"count\":2}}}"), () -> {
                ServerBotPlayer afterDrop = requireBot();
                if (afterDrop == null) return;
                int cobbleLeft = afterDrop.getInventory().countItem(Items.COBBLESTONE);
                AABB searchBox = afterDrop.getBoundingBox().inflate(6.0);
                List<ItemEntity> dropped = level.getEntitiesOfClass(ItemEntity.class, searchBox,
                        entity -> entity.getItem().is(Items.COBBLESTONE));
                if (cobbleLeft != 2 || dropped.isEmpty()) {
                    fail("丢弃后背包剩余或世界掉落物不符：cobbleLeft=" + cobbleLeft + " dropped=" + dropped.size());
                    return;
                }
                executeAndAwait("remember", json("{\"goal\":{\"ability\":\"maicraft:remember\",\"purpose\":\"记住营地\","
                        + "\"target\":{\"kind\":\"here\"},"
                        + "\"parameters\":{\"operation\":\"remember\",\"name\":\"服务端营地\"}}}"), () ->
                        callTool("observe", json("{\"what\":\"world_memory\"}"), memReply -> {
                            if (!isOk(memReply) || !memReply.toString().contains("服务端营地")) {
                                fail("remember 后 observe(world_memory) 未找到服务端营地：" + memReply);
                                return;
                            }
                            runReserveTimerSequence();
                        }));
            });
        }

        private void runReserveTimerSequence() {
            executeAndAwait("reserve", json("{\"goal\":{\"ability\":\"maicraft:reserve\",\"purpose\":\"预留圆石\","
                    + "\"parameters\":{\"operation\":\"set\","
                    + "\"items\":[{\"item\":\"minecraft:cobblestone\",\"at_least\":2}]}}}"), () ->
                    callTool("observe", json("{\"what\":\"self\"}"), selfReply -> {
                        if (!isOk(selfReply) || !selfReply.toString().contains("minecraft:cobblestone")) {
                            fail("reserve 后 observe(self) 未反映预留条目：" + selfReply);
                            return;
                        }
                        executeAndAwait("timer", json("{\"goal\":{\"ability\":\"maicraft:timer\",\"purpose\":\"一秒提醒\","
                                + "\"parameters\":{\"operation\":\"set\",\"after_seconds\":1,\"note\":\"一秒到点提醒\"}}}"), () ->
                                executeAndAwait("sequence", json("{\"goal\":{\"ability\":\"maicraft:sequence\","
                                        + "\"purpose\":\"顺序记点并打招呼\",\"steps\":["
                                        + "{\"ability\":\"maicraft:remember\",\"purpose\":\"记二号点\","
                                        + "\"target\":{\"kind\":\"here\"},"
                                        + "\"parameters\":{\"operation\":\"remember\",\"name\":\"二号地标\"}},"
                                        + "{\"ability\":\"maicraft:chat\",\"purpose\":\"报平安\","
                                        + "\"parameters\":{\"message\":\"顺序任务完成\"}}]}}"), () ->
                                        helper.runAfterDelay(30, this::verifyEventsAndSleep)));
                    }));
        }

        private void verifyEventsAndSleep() {
            if (finished.get()) return;
            callTool("observe", json("{\"what\":\"world_memory\"}"), memReply -> {
                if (!isOk(memReply) || !memReply.toString().contains("二号地标")) {
                    fail("sequence 执行后 observe(world_memory) 缺少二号地标：" + memReply);
                    return;
                }
                callTool("events", json("{\"topic\":\"self\",\"after_cursor\":0,\"wait_ms\":0}"), eventsReply -> {
                    if (!isOk(eventsReply)) {
                        fail("events 读取失败：" + eventsReply);
                        return;
                    }
                    String rawEvents = eventsReply.toString();
                    if (!rawEvents.contains("timer_due") || !rawEvents.contains("一秒到点提醒")) {
                        fail("events 未收到 timer_due 事件或备注缺失");
                        return;
                    }
                    if (!rawEvents.contains("world_memory_changed")) {
                        fail("events 缺少 world_memory_changed 事件");
                        return;
                    }
                    sleepAndVerifyFinalGateAndJournal();
                });
            });
        }

        private void sleepAndVerifyFinalGateAndJournal() {
            sendRaw(controlPost("/control/sleep", "{\"mode\":\"graceful\",\"reason\":\"mvp验收结束\"}"), response -> {
                if (response.statusCode() != 200) {
                    fail("休眠服务端角色失败：" + response.statusCode() + " " + response.body());
                    return;
                }
                callTool("observe", json("{\"what\":\"self\"}"), offlineReply -> {
                    if (isOk(offlineReply)
                            || !"not_in_world".equals(errorCode(offlineReply))
                            || !errorMessage(offlineReply).contains("offline")) {
                        fail("休眠后 observe(self) 应回到 offline 门控，实际：" + offlineReply);
                        return;
                    }
                    callTool("events", json("{\"topic\":\"self\",\"after_cursor\":0,\"wait_ms\":0}"), sleepEvents -> {
                        if (!isOk(sleepEvents) || !sleepEvents.toString().contains("session_handover")) {
                            fail("休眠后 events(topic=self) 缺少 session_handover 事件");
                            return;
                        }
                        verifyPersistedJournal();
                    });
                });
            });
        }

        private void verifyPersistedJournal() {
            StoredEventJournal journal = runtime.host().journal();
            if (journal == null) {
                fail("持久化事件日志未打开");
                return;
            }
            CursorLog.Page<StoredEventJournal.Entry> page = journal.read(null, 0, 100);
            int startedCount = 0;
            int handoverCount = 0;
            Set<String> seenKinds = new HashSet<>();
            for (StoredEventJournal.Entry entry : page.events()) {
                String kind = str(entry.payload(), "kind");
                seenKinds.add(kind);
                if ("session_started".equals(kind)) startedCount++;
                if ("session_handover".equals(kind)) handoverCount++;
            }
            if (startedCount != 1 || handoverCount != 1) {
                fail("持久化事件日志会话起止条数异常（应各为 1）：started=" + startedCount
                        + " handover=" + handoverCount);
                return;
            }
            if (!seenKinds.contains("world_memory_changed") || !seenKinds.contains("timer_due")) {
                fail("持久化事件日志缺少增量镜像的任务事件：" + seenKinds);
                return;
            }
            if (finished.compareAndSet(false, true)) {
                cleanup(runtime, tempConfigDir);
                pendingSuccess.set(true);
            }
        }

        private void executeAndAwait(String label, JsonObject arguments, Runnable onDone) {
            callTool("execute", arguments, reply -> {
                if (!isOk(reply)) {
                    fail(label + " 下达失败：" + reply);
                    return;
                }
                JsonObject data = reply.getAsJsonObject("data");
                if (isGoalDone(label, data)) {
                    onDone.run();
                    return;
                }
                if (finished.get()) return;
                long goalId = data.get("goal_id").getAsLong();
                pollGoal(label, goalId, 0, onDone);
            });
        }

        private void pollGoal(String label, long goalId, int attempts, Runnable onDone) {
            if (finished.get()) return;
            if (attempts > 80) {
                fail(label + " 轮询等待完成超时（goal_id=" + goalId + "）");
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
                    if (isGoalDone(label, data)) {
                        onDone.run();
                        return;
                    }
                    if (!finished.get()) {
                        pollGoal(label, goalId, attempts + 1, onDone);
                    }
                });
            });
        }

        private boolean isGoalDone(String label, JsonObject data) {
            String state = str(data, "state");
            if ("finished".equals(state)) {
                JsonObject result = data.has("result") && data.get("result").isJsonObject()
                        ? data.getAsJsonObject("result") : null;
                String status = result == null ? "" : str(result, "status");
                if ("done".equals(status)) {
                    return true;
                }
                fail(label + " 结束但未成功：" + data);
                return false;
            }
            if ("cancelled".equals(state)) {
                fail(label + " 被意外取消：" + data);
            }
            return false;
        }

        private ServerBotPlayer requireBot() {
            if (server.getPlayerList().getPlayer(botUuid) instanceof ServerBotPlayer bot) {
                return bot;
            }
            fail("服务端角色当前不在 PlayerList 中");
            return null;
        }

        private void callTool(String toolName, JsonObject arguments, CheckedConsumer<JsonObject> onReply) {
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
                    fail("MCP tools/call(" + toolName + ") HTTP 状态异常：" + response.statusCode()
                            + " " + response.body());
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

        private HttpRequest controlPost(String path, String payload) {
            return HttpRequest.newBuilder(URI.create(baseUrl + path))
                    .header("Authorization", "Bearer " + TOKEN)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(payload)).build();
        }

        private void sendRaw(HttpRequest request, CheckedConsumer<HttpResponse<String>> onResponse) {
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
                    fail("MVP 端到端测试出现未捕获异常：" + error.getMessage());
                }
            }));
        }

        private void fail(String message) {
            if (finished.compareAndSet(false, true)) {
                cleanup(runtime, tempConfigDir);
                pendingFailure.set(message);
            }
        }
    }

    private static JsonObject json(String raw) {
        return JsonParser.parseString(raw).getAsJsonObject();
    }

    private static boolean isOk(JsonObject reply) {
        return reply != null && reply.has("ok") && reply.get("ok").getAsBoolean();
    }

    private static String errorCode(JsonObject reply) {
        if (reply == null || !reply.has("error") || !reply.get("error").isJsonObject()) return "";
        return str(reply.getAsJsonObject("error"), "code");
    }

    private static String errorMessage(JsonObject reply) {
        if (reply == null || !reply.has("error") || !reply.get("error").isJsonObject()) return "";
        return str(reply.getAsJsonObject("error"), "message");
    }

    private static String str(JsonObject object, String key) {
        if (object == null || !object.has(key)) return "";
        JsonElement value = object.get(key);
        return value.isJsonPrimitive() ? value.getAsString() : "";
    }

    @FunctionalInterface
    private interface CheckedConsumer<T> {
        void accept(T value) throws Exception;
    }
}
