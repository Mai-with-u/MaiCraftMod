// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.maiwithu.maicraft.bootstrap.WorldStateClientSyncTest.PLAYER_ID;
import static org.maiwithu.maicraft.bootstrap.WorldStateClientSyncTest.WORLD_ID;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import org.maiwithu.maicraft.behavior.experience.ActionCosts.Situation;
import org.maiwithu.maicraft.behavior.experience.ActionCosts.Activity;
import org.maiwithu.maicraft.behavior.experience.ActionAttempt;
import org.maiwithu.maicraft.behavior.experience.AttemptEnd;
import org.maiwithu.maicraft.behavior.experience.AttemptKey;
import org.maiwithu.maicraft.behavior.experience.CostAmount;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.spi.WantedItem;
import org.maiwithu.maicraft.behavior.inventory.containers.ContainerChooser.Candidate;
import org.maiwithu.maicraft.behavior.inventory.containers.ContainerChooser.Lid;
import org.maiwithu.maicraft.behavior.survival.beds.BedCandidate;
import org.maiwithu.maicraft.bootstrap.WorldStateClientSyncTest.LinkHarness;
import org.maiwithu.maicraft.game.serverlink.ServerLinkSession;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.storage.DocumentStore;
import org.maiwithu.maicraft.network.ServerOperationException;
import org.maiwithu.maicraft.server.WorldStateAuthority;
import org.maiwithu.maicraft.server.WorldStateSyncOps;
import org.maiwithu.maicraft.server.WorldStateSyncProtocol;

/** 用两个独立的 SQLite 库和真实协议分发器，反复交接同一角色。 */
class ExperienceSyncTest {
    private static final String DIM = "minecraft:overworld";
    private static final WorldPosition SITE = new WorldPosition(0, 64, 0, DIM);
    private static final BedCandidate BED = new BedCandidate(new BlockPos(30, 64, 0), false, false, false, 30);
    private static final ItemRequest WANT = new ItemRequest(WantedItem.ofItem("minecraft:iron_ingot"), 4, "工具");
    @TempDir Path temp;

    private static void open(DecisionExperience owner, int x, int count, long tick) {
        var box = new Candidate("桶", "minecraft:barrel", new WorldPosition(x, 64, 0, DIM),
                null, true, 1, false, true, Lid.CLEAR, false);
        owner.openings().observe(box, WANT, count, tick);
    }

    private static LinkHarness link(WorldStateAuthority authority) {
        var link = new LinkHarness(authority, true);
        link.supportsExperience = true;
        return link;
    }

    @Test
    void 同角色双向交接_老箱取首次_往返不重复_后续仅补新增() throws IOException {
        try (var authority = ServerStartup.createAuthority(temp.resolve("server"), WORLD_ID);
             var server = new DocumentStore(authority.stateFile());
             var client = DocumentStore.persistent(temp.resolve("client.sqlite"));
             var bot = new DecisionExperience(server, WORLD_ID, () -> 1000L);
             var local = new DecisionExperience(client, WORLD_ID, () -> 1000L)) {
            var mine = new Situation(Activity.ACQUIRE, DIM, "minecraft:iron_ingot", "mine");
            bot.enter(PLAYER_ID);
            open(bot, 1, 8, 10);
            bot.costs().record(mine, 90, 180, false);
            bot.trips().completed(SITE, BED.cell(), 15, 650);
            bot.flush();
            local.enter(PLAYER_ID);
            local.costs().record(mine, 90, 60, true);
            open(local, 1, 0, 20);
            open(local, 2, 6, 25);
            local.trips().completed(SITE, BED.cell(), 15, 650);
            var link = link(authority);
            var sync = new ExperienceSync(true, link.router, WORLD_ID, local);
            // 常规世界同步与个人经验共用同一条连接，两个入口都必须能收齐确认。
            var shared = new WorldStateClientSync(true, link.router, client, client, WORLD_ID, () -> {});
            link.pump(now -> {
                shared.tick(now);
                sync.tick(now);
            }, 1000, 10);
            assertTrue(link.syncRequests > 0);
            assertEquals(1, link.experiencePulls);
            assertEquals(1, link.experiencePushes);
            assertEquals(2, local.costs().snapshot().size());
            assertTrue(local.costs().forecast(mine, 90).work() > 90);
            assertTrue(local.costs().forecast(mine, 90).fallback() > 0);
            assertEquals(8, local.openings().snapshot().getFirst().count());
            assertEquals(1, local.trips().snapshot().size());
            assertTrue(local.trips().estimate(SITE, BED, 30).carriedFaster());
            var delta = DecisionExperience.decode(link.lastUpload.getAsJsonObject("entry").get("payload").getAsString(), true);
            assertEquals(1, delta.openings().size());
            assertTrue(delta.trips().isEmpty());

            // 同一个包再收到一次不多记一趟，也不空转权威版本号。
            long revision = authority.currentRevision();
            ServerStartup.exchangeExperience(authority, PLAYER_ID, link.lastUpload);
            assertEquals(revision, authority.currentRevision());
            local.trips().completed(SITE, BED.cell(), 40, 300);
            link.pump(sync::tick, 2000, 20);
            assertEquals(2, link.experiencePushes);
            open(local, 3, 5, 45);
            link.router.observe(++link.tick);
            sync.flushBeforeLeave();
            link.flushLink();
            assertEquals(3, link.experiencePushes);
            bot.enter(PLAYER_ID);
            assertEquals(local.snapshot(), bot.snapshot());
            assertEquals(2, bot.trips().snapshot().size());
            assertEquals(local.openings().estimates(DIM, WANT, 50), bot.openings().estimates(DIM, WANT, 50));
            assertTrue(authority.readSince(0, WorldStateAuthority.ALL_SCOPES).entries().isEmpty());
        }
    }

    @Test
    void 分片中断不写半份_重连合并期间又开一箱_写回后再次登录无回声() throws IOException {
        try (var authority = ServerStartup.createAuthority(temp.resolve("server"), WORLD_ID);
             var server = new DocumentStore(authority.stateFile());
             var client = DocumentStore.persistent(temp.resolve("client.sqlite"));
             var bot = new DecisionExperience(server, WORLD_ID, () -> 1000L);
             var local = new DecisionExperience(client, WORLD_ID, () -> 1000L)) {
            bot.enter(PLAYER_ID);
            local.enter(PLAYER_ID);
            for (int i = 0; i < 320; i++) open(bot, i, 3, i);
            for (int i = 320; i < 480; i++) open(local, i, 4, i);
            bot.flush();
            var link = link(authority);
            var sync = new ExperienceSync(true, link.router, WORLD_ID, local);
            link.pump(sync::tick, 1000, 2);
            assertEquals(160, local.openings().snapshot().size(), "拉取还没拼完不能改本地");
            open(local, 480, 8, 480);
            for (int i = 0; i < 20 && link.experiencePushes == 0; i++) link.pump(sync::tick, 1000, 1);
            assertTrue(link.experiencePulls > 1);
            assertEquals(1, link.experiencePushes);
            assertTrue(link.lastUpload.getAsJsonObject("entry").get("chunk_count").getAsInt() > 1);
            authority.clearStagedFor(PLAYER_ID);
            bot.enter(PLAYER_ID);
            assertEquals(320, bot.openings().snapshot().size(), "半份补传不能覆盖服务端读数");
            local.flush();
            local.enter(PLAYER_ID);
            var next = link(authority);
            var resume = new ExperienceSync(true, next.router, WORLD_ID, local);
            for (int i = 0; i < 20 && next.experiencePushes == 0; i++) next.pump(resume::tick, 2000, 1);
            open(local, 481, 9, 481);
            next.pump(resume::tick, 2000, 40);
            bot.enter(PLAYER_ID);
            assertEquals(482, bot.openings().snapshot().size());
            assertEquals(local.snapshot(), bot.snapshot());
            var last = link(authority);
            last.pump(new ExperienceSync(true, last.router, WORLD_ID, local)::tick, 3000, 20);
            assertEquals(0, last.experiencePushes);
        }
    }

    @Test
    void 两端开过同一格_首读提前导致该格被淘汰时两端保留相同的五百一十二处() {
        try (var authority = ServerStartup.createAuthority(temp.resolve("server"), WORLD_ID);
             var server = new DocumentStore(authority.stateFile());
             var client = new DocumentStore(temp.resolve("client.sqlite"));
             var bot = new DecisionExperience(server, WORLD_ID, () -> 1000L);
             var local = new DecisionExperience(client, WORLD_ID, () -> 1000L)) {
            bot.enter(PLAYER_ID);
            for (int i = 0; i < 512; i++) open(bot, i, 2, 20 + i);
            bot.flush();
            local.enter(PLAYER_ID);
            // 服务端最后去的箱子，客户端很早就开过。发现新箱后应该淘汰它，留下第零格。
            open(local, 511, 0, 1);
            open(local, 512, 5, 1000);
            var link = link(authority);
            link.pump(new ExperienceSync(true, link.router, WORLD_ID, local)::tick, 1000, 40);
            bot.enter(PLAYER_ID);
            assertEquals(512, local.openings().snapshot().size());
            assertEquals(0, local.openings().snapshot().getFirst().at().x());
            assertEquals(0, bot.openings().snapshot().getFirst().at().x());
            assertEquals(local.snapshot(), bot.snapshot());
        }
    }

    @Test
    void 旧服务端与单机不发经验_拒绝跨世界和点名其他角色_坏数据不盖原件() throws IOException {
        try (var authority = ServerStartup.createAuthority(temp.resolve("server"), WORLD_ID);
             var client = new DocumentStore(temp.resolve("client.sqlite"));
             var local = new DecisionExperience(client, WORLD_ID, () -> 1000L)) {
            local.enter(PLAYER_ID);
            open(local, 1, 7, 5);
            var legacy = new LinkHarness(authority, true);
            legacy.pump(new ExperienceSync(true, legacy.router, WORLD_ID, local)::tick, 1000, 6);
            var single = link(authority);
            single.pump(new ExperienceSync(false, single.router, WORLD_ID, local)::tick, 1000, 6);
            assertEquals(0, legacy.experiencePulls + single.experiencePulls);
            assertEquals(0, legacy.experiencePushes + single.experiencePushes);
            var request = new JsonObject();
            request.addProperty("world_id", WORLD_ID);
            var entry = WorldStateSyncProtocol.encodePushItem(DecisionExperience.SCOPE, "self", false, local.snapshot().encode());
            request.add("entry", entry);
            ServerStartup.exchangeExperience(authority, PLAYER_ID, request);
            var other = new UUID(9, 9);
            entry.addProperty("key", PLAYER_ID.toString());
            assertThrows(ServerOperationException.class, () -> ServerStartup.exchangeExperience(authority, other, request));
            entry.addProperty("key", "self");
            entry.addProperty("payload", "{");
            assertThrows(ServerOperationException.class, () -> ServerStartup.exchangeExperience(authority, PLAYER_ID, request));
            request.remove("entry");
            request.addProperty("player_id", PLAYER_ID.toString());
            assertTrue(read(authority, other, request).empty());
            assertFalse(read(authority, PLAYER_ID, request).empty());
            request.addProperty("world_id", "c".repeat(64));
            assertThrows(ServerOperationException.class, () -> ServerStartup.exchangeExperience(authority, PLAYER_ID, request));
        }
    }

    private static DecisionExperience.Snapshot read(WorldStateAuthority authority, UUID player, JsonObject request) {
        JsonObject page = ServerStartup.exchangeExperience(authority, player, request).getAsJsonObject("entry");
        return DecisionExperience.decode(page.get("payload").getAsString(), true);
    }

    @Test
    void 扩展尝试双向交接_两端版本一致且旧格式整份拒绝() throws IOException {
        try (var authority = ServerStartup.createAuthority(temp.resolve("server"), WORLD_ID);
             var server = new DocumentStore(authority.stateFile());
             var client = DocumentStore.persistent(temp.resolve("client-extension.sqlite"));
             var bot = new DecisionExperience(server, WORLD_ID, () -> 1000L);
             var local = new DecisionExperience(client, WORLD_ID, () -> 1000L)) {
            var key = new AttemptKey(DIM, "gather", "dig", "hand", "0/0");
            bot.enter(PLAYER_ID);
            bot.attempts().observe(attempt("b1", key, 100));
            bot.flush();
            local.enter(PLAYER_ID);
            local.attempts().observe(attempt("l1", key, 120));
            var link = link(authority);
            var sync = new ExperienceSync(true, link.router, WORLD_ID, local);
            link.pump(sync::tick, 1000, 15);
            assertEquals(2, local.attempts().size());
            bot.enter(PLAYER_ID);
            assertEquals(local.attempts().snapshot(), bot.attempts().snapshot());
            assertEquals(3, ServerLinkSession.EXPERIENCE_VERSION);
            assertEquals(WorldStateSyncOps.EXPERIENCE_VERSION, ServerLinkSession.EXPERIENCE_VERSION);
            var old = JsonParser.parseString(local.snapshot().encode()).getAsJsonObject();
            old.addProperty("version", 2);
            old.remove("attempts");
            assertTrue(DecisionExperience.decode(old.toString(), true) == null);
            assertEquals(0, DecisionExperience.decode(old.toString(), false).attempts().size());
        }
    }

    private static ActionAttempt attempt(String id, AttemptKey key, long start) {
        return new ActionAttempt(id, "", "", key, 100, start, start, start + 7, 7, 7, 7, 0,
                CostAmount.time(7), AttemptEnd.DONE, "", true, start + 7, Map.of(), null, "", -1, "",
                Set.of());
    }
    @Test
    void 采集只记本维度坐标时重读和补传都保留两条经验() throws IOException {
        try (var authority = ServerStartup.createAuthority(temp.resolve("server"), WORLD_ID);
             var server = new DocumentStore(authority.stateFile());
             var client = DocumentStore.persistent(temp.resolve("client.sqlite"));
             var local = new DecisionExperience(client, WORLD_ID, () -> 5000L)) {
            local.enter(PLAYER_ID);
            var link = link(authority);
            var sync = new ExperienceSync(true, link.router, WORLD_ID, local);
            link.pump(sync::tick, 0, 4);
            // 眼前方块只有坐标，维度留空代表当时所在的维度。
            var key = new AttemptKey("unknown", "minecraft:netherrack", "dig", "auto", "");
            for (int i = 1; i <= 2; i++) {
                local.attempts().observe(new ActionAttempt("sample-" + i, "", "", key, 0,
                        1, 2, 5, 3, 3, 3, 0, CostAmount.time(3), AttemptEnd.BLOCKED, "empty",
                        true, 5, Map.of(), WorldPosition.here(i, 64, 2), "", -1, "", Set.of()));
            }
            var expected = local.snapshot();
            assertEquals(2, expected.attempts().size());
            link.pump(sync::tick, 1000, 10);
            assertEquals(expected, DecisionExperience.stored(expected.encode()));
            assertEquals(expected, DecisionExperience.decode(server.read(DecisionExperience.SCOPE,
                    WORLD_ID, PLAYER_ID.toString(), DecisionExperience.MAX_BYTES), true));
            assertEquals(1, link.experiencePulls);
        }
    }

    @Test
    void 旧服大份经验跨会话接着读_整份核对后才合入() throws IOException {
        try (var authority = ServerStartup.createAuthority(temp.resolve("server"), WORLD_ID);
             var server = new DocumentStore(authority.stateFile());
             var client = DocumentStore.persistent(temp.resolve("client.sqlite"));
             var local = new DecisionExperience(client, WORLD_ID, () -> 5000L)) {
            // 旧服务端把下载也记入写入预算，从零重读将永远拿不到末尾。
            var rows = new ArrayList<ActionAttempt>();
            for (int i = 0; i < 240; i++) {
                var key = new AttemptKey(DIM, "test" + i, "dig", "auto", "");
                rows.add(new ActionAttempt("row-" + i, key, 0, i, i, i + 1, 1, CostAmount.time(1),
                        AttemptEnd.BLOCKED, "x".repeat(2500)));
            }
            var saved = new DecisionExperience.Snapshot(3, List.of(), List.of(), List.of(), rows);
            server.write(DecisionExperience.SCOPE, WORLD_ID, PLAYER_ID.toString(), saved.encode(), false);
            local.enter(PLAYER_ID);
            var link = link(authority);
            var sync = new ExperienceSync(true, link.router, WORLD_ID, local);
            link.legacyExchange = true;
            for (int tick = 0; tick < 80; tick++) link.pump(sync::tick, tick * 50L, 1);
            assertEquals(240, local.snapshot().attempts().size());
            assertEquals(saved, local.snapshot());
            assertTrue(link.experiencePulls > 12 && link.experiencePulls < 24);
            assertTrue(link.greetings > 1);
            // 同样大小的文档接到支持只读下载的服务端，整个过程只需入服时的那次握手。
            var current = link(authority);
            var next = new ExperienceSync(true, current.router, WORLD_ID, local);
            current.pump(next::tick, 6000, 80);
            assertEquals(link.experiencePulls, current.experiencePulls);
            assertEquals(1, current.greetings);
            assertEquals(0, current.experiencePushes);
        }
    }
    @Test
    void 拒收增量不反复下载_有新读数时重新核对差额() {
        try (var authority = ServerStartup.createAuthority(temp.resolve("server"), WORLD_ID);
             var client = new DocumentStore(temp.resolve("client.sqlite"));
             var local = new DecisionExperience(client, WORLD_ID)) {
            local.enter(PLAYER_ID);
            open(local, 1, 1, 1);
            var link = link(authority);
            link.rejectUpload = true;
            var sync = new ExperienceSync(true, link.router, WORLD_ID, local);
            for (int i = 0; i < 30; i++) link.pump(sync::tick, i * 6000L, 2);
            assertEquals(1, link.experiencePushes);
            assertEquals(1, link.experiencePulls);
            link.rejectUpload = false;
            open(local, 2, 2, 2);
            link.pump(sync::tick, 200000, 6);
            // 之前被拒收的那条仍在本机，和新读数一起补齐。
            assertEquals(2, link.experiencePushes);
            var delta = DecisionExperience.decode(link.lastUpload.getAsJsonObject("entry").get("payload").getAsString(), true);
            assertEquals(2, delta.openings().size());
        }
    }
}
