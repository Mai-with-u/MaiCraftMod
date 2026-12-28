// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.LongConsumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.maiwithu.maicraft.ability.design.api.DesignStore;
import org.maiwithu.maicraft.behavior.inventory.ReservedItems;
import org.maiwithu.maicraft.behavior.inventory.StoredReservations;
import org.maiwithu.maicraft.behavior.worldmemory.MemoryKind;
import org.maiwithu.maicraft.behavior.worldmemory.WorldMemory;
import org.maiwithu.maicraft.game.serverlink.ClientOperation;
import org.maiwithu.maicraft.game.serverlink.RequestRouter;
import org.maiwithu.maicraft.game.serverlink.ServerLinkSession;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.storage.DocumentStore;
import org.maiwithu.maicraft.network.ProtocolJson;
import org.maiwithu.maicraft.network.ServerFeature;
import org.maiwithu.maicraft.network.ServerOperationException;
import org.maiwithu.maicraft.network.ServerProtocolDispatcher;
import org.maiwithu.maicraft.server.WorldStateAuthority;
import org.maiwithu.maicraft.server.WorldStateSyncOps;
import org.maiwithu.maicraft.server.WorldStateSyncProtocol;

/**
 * 直播客户端与服务端权威库双端双向增量同步端到端离线测试：
 * 串联真实的 RequestRouter、ServerProtocolDispatcher、双 SQLite 权威库与本地 WorldMemory/ReservedItems/DesignStore，
 * 验证首次拉取、双向零失忆交接、超大文档分片不截断、防回声循环、退服刷盘与单人/旧服务端自动降级。
 */
class WorldStateClientSyncTest {

    static final String WORLD_ID = "b".repeat(64);
    private static final String OTHER_WORLD_ID = "c".repeat(64);
    static final UUID PLAYER_ID = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee");
    private static final Instant NOW = Instant.parse("2026-06-01T10:00:00Z");

    /** 端到端链路测试夹具：把 RequestRouter 与 ServerProtocolDispatcher 通过内存队列直连。 */
    static final class LinkHarness {
        final RequestRouter router;
        final ServerProtocolDispatcher serverDispatcher = new ServerProtocolDispatcher();
        final Deque<JsonObject> toServer = new ArrayDeque<>();
        final Deque<JsonObject> toClient = new ArrayDeque<>();
        final WorldStateAuthority authority;
        final boolean serverSupportsSync;
        long tick = 1L;
        int syncRequests;
        int pushRequests;
        // 两条连接各自携带真实登录身份，验证同一世界中的角色不会借用彼此的进度。
        UUID player = PLAYER_ID;
        boolean supportsGoals;
        JsonObject lastGoalUpload;
        boolean supportsExperience;
        boolean legacyExchange;
        boolean rejectUpload;
        int greetings;
        int experiencePulls;
        int experiencePushes;
        JsonObject lastUpload;

        LinkHarness(WorldStateAuthority authority, boolean serverSupportsSync) {
            this.authority = authority;
            this.serverSupportsSync = serverSupportsSync;
            this.router = new RequestRouter(
                    () -> true,
                    envelope -> {
                        toServer.addLast(envelope.deepCopy());
                        return true;
                    },
                    () -> {},
                    Runnable::run,
                    (request, send) -> {
                        send.run();
                        return true;
                    });
            this.router.register(new ClientOperation(
                    ServerLinkSession.WORLD_STATE_SYNC_OPERATION, ServerLinkSession.WORLD_STATE_SYNC_VERSION, false));
            this.router.register(new ClientOperation(
                    ServerLinkSession.WORLD_STATE_PUSH_OPERATION, ServerLinkSession.WORLD_STATE_SYNC_VERSION, true));
            this.router.register(new ClientOperation(ServerLinkSession.EXPERIENCE_OPERATION,
                    ServerLinkSession.EXPERIENCE_VERSION, true));
            this.router.register(new ClientOperation(ServerLinkSession.GOALS_OPERATION,
                    ServerLinkSession.GOALS_VERSION, true));
            this.router.bind(1L, 1L, "minecraft:overworld", 0L, true, tick);
        }

        void pump(WorldStateClientSync sync, long nowMillis, int rounds) {
            pump(sync::tick, nowMillis, rounds);
        }

        void pump(LongConsumer step, long nowMillis, int rounds) {
            for (int i = 0; i < rounds; i++) {
                tick++;
                router.observe(tick);
                router.dispatch(true);
                drainServer();
                drainClient();
                step.accept(nowMillis);
                router.dispatch(true);
                drainServer();
                drainClient();
            }
        }

        void flushLink() {
            drainServer();
            drainClient();
        }

        private void drainServer() {
            while (!toServer.isEmpty()) {
                JsonObject request = toServer.pollFirst();
                if ("hello".equals(request.get("kind").getAsString())) greetings++;
                // 经验分片走真实信封大小检查和序列化，过大的请求无法蒙混过关。
                JsonObject reply = serverDispatcher.receive(ProtocolJson.decode(ProtocolJson.encodeRequest(request)), peer());
                if (reply != null) toClient.addLast(ProtocolJson.decode(ProtocolJson.encode(reply)));
            }
        }

        private void drainClient() {
            while (!toClient.isEmpty()) {
                router.receive(toClient.pollFirst(), 1L);
            }
        }

        private ServerProtocolDispatcher.Peer peer() {
            return new ServerProtocolDispatcher.Peer() {
                @Override public String dimension() { return "minecraft:overworld"; }
                @Override public long tick() { return tick; }
                @Override public boolean admitted() { return true; }
                @Override public String worldId() { return WORLD_ID; }
                @Override public boolean mayMutate() { return true; }
                @Override public List<ServerFeature> features() {
                    if (!serverSupportsSync) return List.of();
                    List<ServerFeature> features = new ArrayList<>();
                    features.add(new ServerFeature(WorldStateSyncOps.SYNC_OPERATION,
                            WorldStateSyncOps.VERSION, false, true, new JsonObject()));
                    features.add(new ServerFeature(WorldStateSyncOps.PUSH_OPERATION,
                            WorldStateSyncOps.VERSION, true, true, new JsonObject()));
                    if (supportsGoals) features.add(new ServerFeature(WorldStateSyncOps.GOALS_OPERATION,
                            WorldStateSyncOps.GOALS_VERSION, true, true, new JsonObject(), WorldStateSyncProtocol::download));
                    if (supportsExperience) features.add(new ServerFeature(WorldStateSyncOps.EXPERIENCE_OPERATION,
                            WorldStateSyncOps.EXPERIENCE_VERSION, true, true, new JsonObject(),
                            body -> !legacyExchange && WorldStateSyncProtocol.download(body)));
                    return features;
                }
                @Override public JsonObject execute(String operationId, JsonObject body) {
                    if (WorldStateSyncOps.SYNC_OPERATION.equals(operationId)) {
                        syncRequests++;
                        return WorldStateSyncOps.buildSyncReply(authority, body, 1024);
                    }
                    if (WorldStateSyncOps.PUSH_OPERATION.equals(operationId)) {
                        pushRequests++;
                        return WorldStateSyncOps.applyPushRequest(authority, player, body);
                    }
                    if (WorldStateSyncOps.GOALS_OPERATION.equals(operationId)) {
                        if (body.has("entry")) lastGoalUpload = body.deepCopy();
                        return ServerStartup.exchangeGoals(authority, player, body);
                    }
                    if (WorldStateSyncOps.EXPERIENCE_OPERATION.equals(operationId)) {
                        if (body.has("entry")) {
                            experiencePushes++;
                            // 模拟对端明确拒收这一份增量，不能把一次失败扩大成反复整库下载。
                            if (rejectUpload) throw ServerOperationException.notApplied("bad_request", "测试拒收");
                            lastUpload = body.deepCopy();
                        } else {
                            experiencePulls++;
                        }
                        return ServerStartup.exchangeExperience(authority, player, body);
                    }
                    throw new IllegalStateException("未预期的操作：" + operationId);
                }
            };
        }
    }

    @Test
    void 协议常量在客户端会话与服务端操作集之间严格一致() {
        assertEquals(WorldStateSyncOps.SYNC_OPERATION, ServerLinkSession.WORLD_STATE_SYNC_OPERATION);
        assertEquals(WorldStateSyncOps.PUSH_OPERATION, ServerLinkSession.WORLD_STATE_PUSH_OPERATION);
        assertEquals(WorldStateSyncOps.VERSION, ServerLinkSession.WORLD_STATE_SYNC_VERSION);
    }

    @Test
    void 多人服首次拉取合入并双向同步_交接前后零失忆且无回声循环(@TempDir Path temp) throws IOException {
        Path serverWorldRoot = temp.resolve("server-world");
        try (WorldStateAuthority authority = ServerStartup.createAuthority(serverWorldRoot, WORLD_ID)) {
            DocumentStore serverState = new DocumentStore(authority.stateFile());
            DocumentStore serverDesigns = new DocumentStore(authority.designsFile());

            // 模拟服务端角色离线交接前落盘了新地标、预留与图纸，同时另一个世界的数据严格隔离。
            WorldMemory serverBotMemory = new WorldMemory(serverState, WORLD_ID);
            WorldPosition botHome = new WorldPosition(120, 64, -40, "minecraft:overworld");
            serverBotMemory.remember("服务端基地", botHome);
            serverBotMemory.flush();
            ReservedItems serverBotReserved = new ReservedItems(id -> Set.of(), Map::of);
            serverBotReserved.attach(new StoredReservations(serverState, WORLD_ID));
            serverBotReserved.set(List.of(new ReservedItems.Reservation("minecraft:torch", 32)));
            String designId = UUID.randomUUID().toString();
            serverDesigns.write(DesignStore.SCOPE, DesignStore.INSTANCE, designId,
                    "{\"design_id\":\"" + designId + "\",\"drawing\":{\"name\":\"塔楼\"}}", false);
            // 写入另一个世界的记忆：验证世界编号隔离，绝不串到当前客户端。
            WorldMemory otherWorldMemory = new WorldMemory(serverState, OTHER_WORLD_ID);
            otherWorldMemory.remember("别的世界", new WorldPosition(999, 70, 999, "minecraft:overworld"));
            otherWorldMemory.flush();

            // 直播客户端连接并握手同步。
            DocumentStore clientState = new DocumentStore(temp.resolve("client/state.sqlite"));
            DocumentStore clientDesigns = new DocumentStore(temp.resolve("client/designs.sqlite"));
            WorldMemory clientMemory = new WorldMemory(clientState, WORLD_ID);
            ReservedItems clientReserved = new ReservedItems(id -> Set.of(), Map::of);
            clientReserved.attach(new StoredReservations(clientState, WORLD_ID));
            int[] refreshCount = {0};
            LinkHarness harness = new LinkHarness(authority, true);
            WorldStateClientSync sync = new WorldStateClientSync(true, harness.router, clientState, clientDesigns, WORLD_ID, () -> {
                clientMemory.reload();
                clientReserved.reload();
                refreshCount[0]++;
            });

            long now = 10_000L;
            harness.pump(sync, now, 12);

            assertEquals(WorldStateClientSync.Phase.IDLE, sync.phase());
            assertEquals(1, refreshCount[0], "首次拉取完成后应刷新一次本地内存模型");
            assertEquals(Optional.of(botHome), clientMemory.place("服务端基地"));
            assertFalse(clientMemory.place("别的世界").isPresent(), "不同世界编号的记录不得泄漏");
            assertEquals(32, clientReserved.keep("minecraft:torch"));
            assertTrue(clientDesigns.contains(DesignStore.SCOPE, DesignStore.INSTANCE, designId));

            // 保持空闲继续推进：不应触发回声推送（pushRequests 必须为 0）。
            int pushesAfterPull = harness.pushRequests;
            harness.pump(sync, now + 500L, 6);
            assertEquals(pushesAfterPull, harness.pushRequests, "合入远端状态不得触发回声推送");

            // 真人客户端写入新地标与新预留，自动增量推回服务端权威库。
            WorldPosition clientMine = new WorldPosition(-30, 12, 88, "minecraft:overworld");
            clientMemory.remember("铁矿洞", clientMine);
            clientReserved.set(List.of(new ReservedItems.Reservation("minecraft:iron_pickaxe", 2)));
            harness.pump(sync, now + 3_000L, 12);
            assertTrue(harness.pushRequests > pushesAfterPull, "本地写入应自动触发 world_state.push");

            // 模拟服务端角色再次唤醒时重载权威库：立刻看见真人客户端写入的新地标与新预留。
            serverBotMemory.reload();
            serverBotReserved.reload();
            assertEquals(Optional.of(clientMine), serverBotMemory.place("铁矿洞"));
            assertEquals(2, serverBotReserved.keep("minecraft:iron_pickaxe"));

            // 模拟服务端角色撤掉火把预留并新增箱子记录后，客户端在周期拉取中收到删除与新增并刷新。
            serverBotReserved.cancel(List.of("minecraft:torch"));
            serverBotMemory.rememberContainerOpened(botHome, "minecraft:chest", List.of("minecraft:coal"), NOW);
            serverBotMemory.flush();
            harness.pump(sync, now + 3_000L + WorldStateClientSync.PULL_INTERVAL_MILLIS + 100L, 12);
            assertEquals(0, clientReserved.keep("minecraft:torch"));
            assertEquals(List.of("minecraft:coal"),
                    clientMemory.recordAt(MemoryKind.CONTAINER, botHome).orElseThrow().contents());
        }
    }

    @Test
    void 客户端超大文档自动分片推送且新客户端完整拉回不截断(@TempDir Path temp) throws IOException {
        try (WorldStateAuthority authority = ServerStartup.createAuthority(temp.resolve("server-world"), WORLD_ID)) {
            DocumentStore clientStateA = new DocumentStore(temp.resolve("client-a/state.sqlite"));
            DocumentStore clientDesignsA = new DocumentStore(temp.resolve("client-a/designs.sqlite"));
            WorldMemory memoryA = new WorldMemory(clientStateA, WORLD_ID);

            LinkHarness harnessA = new LinkHarness(authority, true);
            WorldStateClientSync syncA = new WorldStateClientSync(true, harnessA.router, clientStateA, clientDesignsA, WORLD_ID, () -> {});
            harnessA.pump(syncA, 1_000L, 8);
            assertEquals(WorldStateClientSync.Phase.IDLE, syncA.phase());

            // 写入超过 7000 字符请求上限的超大世界记忆（180 个命名地点，JSON 体积约 15KB+）。
            for (int i = 0; i < 180; i++) {
                memoryA.remember("长地标名称编号_" + i + "_仓库坐标记录",
                        new WorldPosition(i * 10, 64, -i * 5, "minecraft:overworld"));
            }
            memoryA.flush();
            harnessA.pump(syncA, 5_000L, 40);
            assertTrue(harnessA.pushRequests >= 3, "超大文档必须自动拆成多片安全上传");

            // 另一客户端接入并拉取全量：全部 180 个地标完好无损。
            DocumentStore clientStateB = new DocumentStore(temp.resolve("client-b/state.sqlite"));
            DocumentStore clientDesignsB = new DocumentStore(temp.resolve("client-b/designs.sqlite"));
            WorldMemory memoryB = new WorldMemory(clientStateB, WORLD_ID);
            LinkHarness harnessB = new LinkHarness(authority, true);
            WorldStateClientSync syncB = new WorldStateClientSync(true, harnessB.router, clientStateB, clientDesignsB, WORLD_ID, memoryB::reload);
            harnessB.pump(syncB, 10_000L, 60);

            assertEquals(180, memoryB.places().size());
            assertEquals(Optional.of(new WorldPosition(1790, 64, -895, "minecraft:overworld")),
                    memoryB.place("长地标名称编号_179_仓库坐标记录"));
        }
    }

    @Test
    void 退服收尾主动把未推送变更提交给服务端权威库(@TempDir Path temp) throws IOException {
        try (WorldStateAuthority authority = ServerStartup.createAuthority(temp.resolve("server-world"), WORLD_ID)) {
            DocumentStore clientState = new DocumentStore(temp.resolve("client/state.sqlite"));
            DocumentStore clientDesigns = new DocumentStore(temp.resolve("client/designs.sqlite"));
            WorldMemory clientMemory = new WorldMemory(clientState, WORLD_ID);
            LinkHarness harness = new LinkHarness(authority, true);
            WorldStateClientSync sync = new WorldStateClientSync(true, harness.router, clientState, clientDesigns, WORLD_ID, () -> {});
            harness.pump(sync, 1_000L, 8);

            // 写入本地记忆后不走常规 tick，直接模拟 WorldScope.leave() 刷盘推送。
            WorldPosition portal = new WorldPosition(42, 65, 99, "minecraft:overworld");
            clientMemory.remember("下界门", portal);
            clientMemory.flush();
            sync.flushBeforeLeave();
            harness.flushLink();

            WorldMemory serverMemory = new WorldMemory(new DocumentStore(authority.stateFile()), WORLD_ID);
            assertEquals(Optional.of(portal), serverMemory.place("下界门"));
        }
    }

    @Test
    void 单人世界与旧服务端自动静默降级为纯本地存储(@TempDir Path temp) {
        try (WorldStateAuthority authority = ServerStartup.createAuthority(temp.resolve("server-world"), WORLD_ID)) {
            // 场景一：单人世界（remoteMultiplayer=false）直接禁用网络同步，零请求、零报错。
            LinkHarness singleplayerHarness = new LinkHarness(authority, true);
            DocumentStore localState = new DocumentStore(temp.resolve("sp/state.sqlite"));
            DocumentStore localDesigns = new DocumentStore(temp.resolve("sp/designs.sqlite"));
            WorldStateClientSync singleplayerSync = new WorldStateClientSync(
                    false, singleplayerHarness.router, localState, localDesigns, WORLD_ID, () -> {});
            assertEquals(WorldStateClientSync.Phase.DISABLED, singleplayerSync.phase());
            singleplayerHarness.pump(singleplayerSync, 1_000L, 6);
            assertEquals(0, singleplayerHarness.syncRequests);
            assertEquals(0, singleplayerHarness.pushRequests);

            // 场景二：多人服未支持 world_state.sync（旧服务端），握手后静默切为 DISABLED，零报错。
            LinkHarness legacyServerHarness = new LinkHarness(authority, false);
            WorldStateClientSync legacySync = new WorldStateClientSync(
                    true, legacyServerHarness.router, localState, localDesigns, WORLD_ID, () -> {});
            legacyServerHarness.pump(legacySync, 1_000L, 8);
            assertEquals(WorldStateClientSync.Phase.DISABLED, legacySync.phase());
            assertEquals(0, legacyServerHarness.syncRequests);
            assertEquals(0, legacyServerHarness.pushRequests);
        }
    }

    @Test
    void 推送超过六十四条短文档时自动拆批且不触发服务端条目超限拒绝(@TempDir Path temp) throws IOException {
        try (WorldStateAuthority authority = ServerStartup.createAuthority(temp.resolve("server-world"), WORLD_ID)) {
            DocumentStore clientState = new DocumentStore(temp.resolve("client/state.sqlite"));
            DocumentStore clientDesigns = new DocumentStore(temp.resolve("client/designs.sqlite"));
            LinkHarness harness = new LinkHarness(authority, true);
            WorldStateClientSync sync = new WorldStateClientSync(true, harness.router, clientState, clientDesigns, WORLD_ID, () -> {});
            harness.pump(sync, 1_000L, 8);
            assertEquals(WorldStateClientSync.Phase.IDLE, sync.phase());

            // 连续写入 70 条极短建筑档案，总字节数远低于 5200 但条目数超过 64，必须被客户端自动拆为至少 2 包。
            for (int i = 0; i < 70; i++) {
                clientState.write(WorldStateAuthority.SCOPE_BUILDING_ARCHIVE, WORLD_ID, "b" + i, "{}", false);
            }
            harness.pump(sync, 3_000L, 20);

            assertEquals(WorldStateClientSync.Phase.IDLE, sync.phase());
            assertTrue(harness.pushRequests >= 2, "超过 64 条短文档必须按上限切分成多包推送");
            WorldStateAuthority.SyncSnapshot snapshot = authority.readSince(0L, Set.of(WorldStateAuthority.SCOPE_BUILDING_ARCHIVE));
            assertEquals(70, snapshot.entries().size());
        }
    }

    @Test
    void 推送前服务端发生并发写入时保留旧游标并立即补拉绝不跳过并发变更(@TempDir Path temp) throws IOException {
        try (WorldStateAuthority authority = ServerStartup.createAuthority(temp.resolve("server-world"), WORLD_ID)) {
            DocumentStore serverState = new DocumentStore(authority.stateFile());
            DocumentStore clientState = new DocumentStore(temp.resolve("client/state.sqlite"));
            DocumentStore clientDesigns = new DocumentStore(temp.resolve("client/designs.sqlite"));
            WorldMemory clientMemory = new WorldMemory(clientState, WORLD_ID);
            ReservedItems clientReserved = new ReservedItems(id -> Set.of(), Map::of);
            clientReserved.attach(new StoredReservations(clientState, WORLD_ID));

            LinkHarness harness = new LinkHarness(authority, true);
            WorldStateClientSync sync = new WorldStateClientSync(true, harness.router, clientState, clientDesigns, WORLD_ID, () -> {
                clientMemory.reload();
                clientReserved.reload();
            });

            long now = 1_000L;
            harness.pump(sync, now, 8);
            assertEquals(WorldStateClientSync.Phase.IDLE, sync.phase());

            // 客户端与服务端对齐后，服务端角色先并发写入一条预留（rev=1），此时客户端尚未到 30 秒拉取周期。
            ReservedItems serverReserved = new ReservedItems(id -> Set.of(), Map::of);
            serverReserved.attach(new StoredReservations(serverState, WORLD_ID));
            serverReserved.set(List.of(new ReservedItems.Reservation("minecraft:golden_apple", 5)));

            // 客户端随后写入本地地标并推送（服务端 rev=2, applied=1，大于 syncedRevision + 1）。
            WorldPosition harbor = new WorldPosition(66, 63, -12, "minecraft:overworld");
            clientMemory.remember("港口", harbor);
            clientMemory.flush();
            // 时间仅前进 1 秒（远小于 30 秒定期拉取间隔），验证推送发现版本号跳跃后立刻主动补拉并发变更。
            harness.pump(sync, now + 1_000L, 16);

            assertEquals(WorldStateClientSync.Phase.IDLE, sync.phase());
            assertEquals(5, clientReserved.keep("minecraft:golden_apple"), "并发写入的金苹果预留必须立即补拉到位，绝不能被跳过");
            assertEquals(Optional.of(harbor), new WorldMemory(serverState, WORLD_ID).place("港口"));
        }
    }
}
