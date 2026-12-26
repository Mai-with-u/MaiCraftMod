// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.maiwithu.maicraft.bootstrap.WorldStateClientSyncTest.WORLD_ID;

import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.maiwithu.maicraft.bootstrap.WorldStateClientSyncTest.LinkHarness;
import org.maiwithu.maicraft.kernel.ability.AbilityDoc;
import org.maiwithu.maicraft.kernel.ability.AbilityModule;
import org.maiwithu.maicraft.kernel.ability.AbilityRegistry;
import org.maiwithu.maicraft.kernel.ability.AbilitySpec;
import org.maiwithu.maicraft.kernel.ability.ExecutionMode;
import org.maiwithu.maicraft.kernel.ability.Listing;
import org.maiwithu.maicraft.kernel.goal.DocumentGoalRunStore;
import org.maiwithu.maicraft.kernel.goal.Goal;
import org.maiwithu.maicraft.kernel.goal.GoalRun;
import org.maiwithu.maicraft.kernel.goal.GoalRunDocument;
import org.maiwithu.maicraft.kernel.goal.GoalRunState;
import org.maiwithu.maicraft.kernel.goal.GoalRunTable;
import org.maiwithu.maicraft.kernel.goal.PlayerControlHandover;
import org.maiwithu.maicraft.kernel.goal.StepContext;
import org.maiwithu.maicraft.kernel.goal.StepDecision;
import org.maiwithu.maicraft.kernel.interrupt.ControlLoop;
import org.maiwithu.maicraft.kernel.param.ParamSpecs;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.storage.DocumentStore;
import org.maiwithu.maicraft.kernel.task.TaskFactories;
import org.maiwithu.maicraft.network.ServerOperationException;
import org.maiwithu.maicraft.server.WorldStateAuthority;
import org.maiwithu.maicraft.server.WorldStateSyncProtocol;

/** 同服两人各有本机存档，进入世界与交接都通过真实同步协议。 */
class GoalHandoverTest {
    @TempDir Path temp;

    @Test
    void 公共同步不接收也不下发目标或编号() throws IOException {
        try (var authority = ServerStartup.createAuthority(temp.resolve("server"), WORLD_ID)) {
            var a = new DocumentStore(temp.resolve("a.sqlite"));
            var b = new DocumentStore(temp.resolve("b.sqlite"));
            var designs = new DocumentStore(temp.resolve("designs.sqlite"));
            var first = new LinkHarness(authority, true);
            var second = new LinkHarness(authority, true);
            second.player = UUID.randomUUID();
            var sync = new WorldStateClientSync(true, first.router, a, designs, WORLD_ID, () -> {});
            first.pump(sync, 1000, 12);
            // 甲本机有一份无法认领的共享存档。乙首次进服后重读本机库也不能找到它。
            a.write("goal-runs", WORLD_ID, "unfinished", "{\"next_id\":3668,\"runs\":{}}", false);
            first.pump(sync, 4000, 12);
            second.pump(new WorldStateClientSync(true, second.router, b, designs, WORLD_ID, () -> {}), 8000, 12);
            assertTrue(b.keys("goal-runs", WORLD_ID).isEmpty());
            assertEquals(0, first.pushRequests);
        }
    }

    private static final UUID A = UUID.randomUUID();
    private static final UUID B = UUID.randomUUID();
    private final AbilityRegistry abilities = new AbilityRegistry(new TaskFactories());

    GoalHandoverTest() {
        abilities.register(new AbilityModule() {
            @Override public AbilitySpec spec() {
                return new AbilitySpec("maicraft:dig", "挖一格", AbilityDoc.forAbility("test"), ParamSpecs.of(),
                        Set.of(), ExecutionMode.CONTROLS_PLAYER, Set.of(), List.of(), Listing.LISTED);
            }

            @Override public StepDecision decide(StepContext step) { return StepDecision.NOT_READY; }
        });
    }

    private GoalRun start(DocumentGoalRunStore runs, String purpose) {
        var goal = new Goal("maicraft:dig", purpose, null, null, null, List.of(), null);
        var run = new GoalRun(runs.nextId(), goal);
        run.start(1);
        runs.save(run);
        return run;
    }

    /** 一次登录只在交接完成后让目标表恢复本人的记录。 */
    private final class Client implements AutoCloseable {
        final LinkHarness link;
        final DocumentGoalRunStore runs;
        final GoalHandover handover;

        Client(WorldStateAuthority authority, UUID player, String file) {
            link = new LinkHarness(authority, true);
            link.player = player;
            link.supportsGoals = true;
            var document = new GoalRunDocument(new DocumentStore(temp.resolve(file)), WORLD_ID, player);
            runs = DocumentGoalRunStore.withAsyncFlush(document, abilities);
            handover = new GoalHandover(true, link.router, document, runs);
        }

        void sync() {
            link.pump(handover::tick, 1000, 120);
            assertTrue(handover.tick(1001));
        }

        GoalRunTable enter() {
            assertFalse(handover.tick(0));
            sync();
            var table = new GoalRunTable(abilities, runs, (name, pos) -> {}, new ControlLoop(List.of()),
                    new PlayerControlHandover() {
                        @Override public boolean automationOwnsControls() { return true; }
                        @Override public void requestControl() {}
                    });
            table.enterWorld((name, pos) -> {}, runs);
            return table;
        }

        @Override public void close() { runs.close(); }
    }

    @Test
    void 同服两人先后写回或同机切换账号都不能接手对方的目标() throws IOException {
        try (var server = ServerStartup.createAuthority(temp.resolve("server"), WORLD_ID);
             var a = new Client(server, A, "a")) {
            a.enter();
            var first = start(a.runs, "甲的矿洞");
            first.pause();
            a.runs.save(first);
            a.sync();
            try (var b = new Client(server, B, "b")) {
                var table = b.enter();
                assertTrue(table.recent().isEmpty());
                assertTrue(table.find(first.id()).isEmpty());
                assertThrows(GoalRunTable.UnknownGoalRun.class, () -> table.resume(first.id()));
                first.finish(TaskResult.done("甲已完成"), 10);
                a.runs.save(first);
                start(a.runs, "甲的第二件");
                start(a.runs, "甲的第三件");
                a.sync();
                start(b.runs, "乙自己的事");
                b.sync();
            }
            try (var back = new Client(server, A, "b")) {
                var table = back.enter();
                assertTrue(table.find(first.id()).isEmpty());
                assertEquals(List.of("甲的第三件", "甲的第二件"),
                        table.recent().stream().map(r -> r.goal().purpose()).toList());
                assertEquals(4, back.runs.nextId());
            }
            try (var back = new Client(server, B, "a")) {
                assertEquals("乙自己的事", back.enter().recent().getFirst().goal().purpose());
            }
        }
    }

    @Test
    void 本人两端交接先暂停再明确恢复_完成后不让迟来的旧进度覆盖() throws IOException {
        try (var server = ServerStartup.createAuthority(temp.resolve("server"), WORLD_ID)) {
            var document = new GoalRunDocument(new DocumentStore(server.stateFile()), WORLD_ID, A);
            try (var bot = DocumentGoalRunStore.withAsyncFlush(document, abilities)) {
                start(bot, "服务端开工");
            }
            JsonObject delayed;
            try (var a = new Client(server, A, "client")) {
                var table = a.enter();
                assertEquals(GoalRunState.PAUSED, table.find(1).orElseThrow().state());
                assertTrue(table.mainGoal().isEmpty());
                table.resume(1);
                assertEquals(1, table.mainGoal().orElseThrow().id());
                table.leaveWorld();
                a.sync();
                delayed = a.link.lastGoalUpload;
            }
            try (var bot = DocumentGoalRunStore.withAsyncFlush(document, abilities)) {
                var r = bot.unfinished().getFirst();
                assertEquals(GoalRunState.PAUSED, r.state());
                r.finish(TaskResult.done("服务端收工"), 10);
                bot.save(r);
            }
            assertTrue(ServerStartup.exchangeGoals(server, A, delayed).get("conflict").getAsBoolean());
            try (var a = new Client(server, A, "client")) {
                assertTrue(a.enter().recent().isEmpty());
                assertEquals(2, a.runs.nextId());
            }
        }
    }

    @Test
    void 断线前未发出的完成记录重连补交_大目标分片完整往返() throws IOException {
        try (var server = ServerStartup.createAuthority(temp.resolve("server"), WORLD_ID)) {
            String large = "挖🌳".repeat(8000);
            try (var a = new Client(server, A, "client")) {
                a.enter();
                start(a.runs, large);
                a.sync();
            }
            try (var a = new Client(server, A, "other")) {
                var table = a.enter();
                assertEquals(large, table.recent().getFirst().goal().purpose());
                table.cancel(1);
            }
            try (var a = new Client(server, A, "other")) {
                assertTrue(a.enter().recent().isEmpty());
                a.sync();
            }
            try (var a = new Client(server, A, "client")) {
                assertTrue(a.enter().recent().isEmpty());
            }
        }
    }

    @Test
    void 断线只传了第一片不改存档_换人或换世界都不能拼完() throws IOException {
        try (var server = ServerStartup.createAuthority(temp.resolve("server"), WORLD_ID);
             var a = new Client(server, A, "local")) {
            a.enter();
            var original = new GoalRunDocument(new DocumentStore(server.stateFile()), WORLD_ID, A);
            String saved = original.read();
            start(a.runs, "长目标".repeat(3000));
            a.link.pump(a.handover::tick, 1000, 1);
            assertEquals(saved, original.read());
            var packet = a.link.lastGoalUpload.deepCopy();
            var piece = packet.getAsJsonObject("entry");
            assertTrue(piece.get("chunk_count").getAsInt() > 1);
            assertFalse(ServerStartup.exchangeGoals(server, B, packet).get("applied").getAsBoolean());
            server.clearStagedFor(A);
            packet.addProperty("world_id", "e".repeat(64));
            assertThrows(ServerOperationException.class, () -> ServerStartup.exchangeGoals(server, A, packet));
            packet.addProperty("world_id", WORLD_ID);
            piece.addProperty("key", B.toString());
            assertThrows(ServerOperationException.class, () -> ServerStartup.exchangeGoals(server, A, packet));
            assertEquals(saved, original.read());
        }
    }

    @Test
    void 即使带当前版本也不能倒退编号或把已完成目标写回来() throws IOException {
        try (var server = ServerStartup.createAuthority(temp.resolve("server"), WORLD_ID);
             var a = new Client(server, A, "local")) {
            a.enter();
            var run = start(a.runs, "完成后不再挂起");
            String pending = a.runs.snapshot();
            run.finish(TaskResult.done("完成"), 10);
            a.runs.save(run);
            a.sync();
            var request = a.link.lastGoalUpload.deepCopy();
            String done = a.runs.snapshot();
            request.addProperty("base", WorldStateSyncProtocol.digestOf(done));
            for (String invalid : List.of(pending, "{\"next_id\":0,\"runs\":{}}")) {
                request.add("entry", WorldStateSyncProtocol.encodePushItem(GoalRunDocument.SCOPE, "self", false, invalid));
                assertThrows(ServerOperationException.class, () -> ServerStartup.exchangeGoals(server, A, request));
            }
            assertEquals(done, new GoalRunDocument(new DocumentStore(server.stateFile()), WORLD_ID, A).read());
        }
    }

    @Test
    void 共享存档只保留编号上限且公共通道不可指定私有目标() throws IOException {
        try (var server = ServerStartup.createAuthority(temp.resolve("server"), WORLD_ID)) {
            var db = new DocumentStore(server.stateFile());
            String old = "{\"next_id\":3668,\"runs\":{\"3592\":{}}}";
            db.write("goal-runs", WORLD_ID, "unfinished", old, false);
            // 过去公共范围内任何键都可能来自他人，即使名字恰好是当前玩家 UUID 也不能认领。
            db.write("goal-runs", WORLD_ID, A.toString(), "{}", false);
            try (var a = new Client(server, A, "a")) {
                assertTrue(a.enter().recent().isEmpty());
                assertEquals(3669, a.runs.nextId());
                a.sync();
            }
            assertEquals(old, db.read("goal-runs", WORLD_ID, "unfinished", 1024));
            assertEquals("{}", db.read("goal-runs", WORLD_ID, A.toString(), 1024));
            assertThrows(IllegalArgumentException.class, () -> server.readSince(0, Set.of(GoalRunDocument.SCOPE)));
            assertTrue(server.readSince(0, Set.of()).entries().isEmpty());
            assertThrows(IllegalArgumentException.class, () -> server.readSince(0, Set.of("goal-runs")));
            var request = new JsonObject();
            request.addProperty("world_id", WORLD_ID);
            request.addProperty("chunk_offset", 0);
            request.addProperty("player_uuid", A.toString());
            assertThrows(ServerOperationException.class, () -> ServerStartup.exchangeGoals(server, B, request));
        }
    }

    @Test
    void 服务端写完未收到确认就掉线_保留其后完成的结果并补交() throws IOException {
        try (var server = ServerStartup.createAuthority(temp.resolve("server"), WORLD_ID)) {
            try (var a = new Client(server, A, "client")) {
                a.enter();
                GoalRun run = start(a.runs, "确认前完成");
                // 服务端已经应用，客户端没有再推进交接，不知道回包内容。
                a.link.pump(a.handover::tick, 2000, 1);
                assertTrue(a.link.lastGoalUpload != null);
                long revision = server.currentRevision();
                assertTrue(ServerStartup.exchangeGoals(server, A, a.link.lastGoalUpload).get("applied").getAsBoolean());
                assertEquals(revision, server.currentRevision());
                run.finish(TaskResult.done("已完成"), 20);
                a.runs.save(run);
            }
            try (var back = new Client(server, A, "client")) {
                assertTrue(back.enter().recent().isEmpty());
                back.sync();
            }
            try (var other = new Client(server, A, "other")) {
                assertTrue(other.enter().recent().isEmpty());
                assertEquals(2, other.runs.nextId());
            }
        }
    }

    @Test
    void 单机和旧服务端只读本机本人的未完成目标() throws IOException {
        try (var server = ServerStartup.createAuthority(temp.resolve("server"), WORLD_ID);
             var client = new Client(server, A, "local")) {
            client.link.supportsGoals = false;
            client.sync();
            start(client.runs, "独自开工");
            client.sync();
            assertTrue(server.readSince(0, Set.of()).entries().isEmpty());
            assertEquals(0, server.currentRevision());
            client.runs.flush();
            var db = new DocumentStore(temp.resolve("local"));
            var own = new GoalRunDocument(db, WORLD_ID, A);
            try (var reentry = DocumentGoalRunStore.withAsyncFlush(own, abilities)) {
                assertTrue(new GoalHandover(false, client.link.router, own, reentry).tick(0));
                assertEquals(1, reentry.unfinished().size());
            }
            var another = new GoalRunDocument(db, WORLD_ID, B);
            assertTrue(new DocumentGoalRunStore(another, abilities).unfinished().isEmpty());
            var anotherWorld = new GoalRunDocument(db, "d".repeat(64), A);
            assertTrue(new DocumentGoalRunStore(anotherWorld, abilities).unfinished().isEmpty());
            // 服务端也启用交接后，受身份保护的本地目标能第一次交回。
            try (var upgraded = new Client(server, A, "local")) {
                assertEquals("独自开工", upgraded.enter().recent().getFirst().goal().purpose());
                upgraded.sync();
            }
            try (var fresh = new Client(server, A, "fresh")) {
                assertEquals("独自开工", fresh.enter().recent().getFirst().goal().purpose());
            }
        }
    }
}
