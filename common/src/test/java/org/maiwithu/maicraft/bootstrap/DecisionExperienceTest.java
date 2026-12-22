// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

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

import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.spi.WantedItem;
import org.maiwithu.maicraft.behavior.inventory.containers.ContainerChooser.Candidate;
import org.maiwithu.maicraft.behavior.inventory.containers.ContainerChooser.Lid;
import org.maiwithu.maicraft.behavior.survival.beds.BedCandidate;
import org.maiwithu.maicraft.behavior.survival.beds.RestCosts;
import org.maiwithu.maicraft.behavior.experience.ActionAttempt;
import org.maiwithu.maicraft.behavior.experience.AttemptEnd;
import org.maiwithu.maicraft.behavior.experience.AttemptKey;
import org.maiwithu.maicraft.behavior.experience.AttemptLog;
import org.maiwithu.maicraft.behavior.experience.CostAmount;
import org.maiwithu.maicraft.behavior.experience.ExperienceMode;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.storage.DocumentStore;
import org.maiwithu.maicraft.server.WorldStateAuthority;

/** 每次重开真实文档库，核对世界重进后用于开箱和选床的读数。 */
class DecisionExperienceTest {
    private static final String WORLD = "a".repeat(64);
    private static final String SCOPE = "decision-experience";
    private static final UUID PLAYER = new UUID(1, 2);
    private static final String DIM = "minecraft:overworld";
    private static final WorldPosition SITE = new WorldPosition(-10, 64, 0, DIM);
    private static final BedCandidate BED = new BedCandidate(new BlockPos(20, 64, 0), false, false, false, 30);
    private static final String TYPE = "minecraft:barrel";
    private static final ItemRequest WANT = new ItemRequest(WantedItem.ofTag("minecraft:logs"), 6, "做木板");
    @TempDir Path directory;

    private DocumentStore open() {
        return DocumentStore.persistent(directory.resolve(DocumentStore.FILE_NAME));
    }

    private static Candidate box(int x) {
        return new Candidate("木桶", TYPE, new WorldPosition(x, 64, -3, DIM), null, true, 1,
                false, true, Lid.CLEAR, false);
    }

    private void learn(long tick) {
        try (var store = open(); var first = new DecisionExperience(store, WORLD)) {
            first.enter(PLAYER);
            first.openings().observe(box(1), WANT, 4, tick);
            first.openings().observe(box(2), WANT, 0, tick);
            first.trips().completed(SITE, BED.cell(), tick, 500);
        }
    }

    @Test
    void 再进世界按真实年龄比较选床和开箱_旧位置不重复计票_只估算不重写() throws IOException {
        long tick = 2_500_000_000L;
        learn(tick);
        try (var store = open(); var next = new DecisionExperience(store, WORLD)) {
            long revision = store.currentRevision();
            next.enter(PLAYER);
            var history = next.openings();
            assertEquals(2, history.snapshot().size());
            history.observe(box(1), WANT, 60, tick + 5);
            assertEquals(4, history.snapshot().getFirst().count());
            var enough = history.estimates(DIM, WANT.just(4), tick).get(TYPE);
            assertTrue(enough.enoughLower() > history.estimates(DIM, WANT, tick).get(TYPE).enoughLower());
            assertTrue(enough.enoughLower() > history.estimates(DIM, WANT.just(4), tick + 24000).get(TYPE).enoughLower());
            assertTrue(history.estimates("minecraft:the_end", WANT, tick).isEmpty());
            var trips = next.trips();
            assertFalse(RestCosts.direct(BED).carriedFaster());
            assertTrue(trips.estimate(SITE, BED, tick).carriedFaster());
            assertEquals((RestCosts.direct(BED).roundTripTicks() + 250) / 1.5,
                    trips.estimate(SITE, BED, tick + 24000).roundTripTicks(), 1e-8);
            assertFalse(trips.estimate(SITE, BED, tick + 240000).carriedFaster());
            next.flush();
            assertEquals(revision, store.currentRevision());
        }
    }

    @Test
    void 交接刷盘可读_同库切换角色或存档没有彼此经验_无身份不落盘() throws IOException {
        assertFalse(WorldStateAuthority.ALL_SCOPES.contains(SCOPE));
        try (var store = open(); var session = new DecisionExperience(store, WORLD)) {
            session.enter(PLAYER);
            session.openings().observe(box(1), WANT, 5, 1);
            session.flush();
            try (var second = open(); var next = new DecisionExperience(second, WORLD)) {
                next.enter(PLAYER);
                assertEquals(5, next.openings().snapshot().getFirst().count());
            }
            session.enter(new UUID(3, 4));
            assertTrue(session.openings().snapshot().isEmpty());
            session.trips().completed(SITE, BED.cell(), 20, 550);
            session.enter(PLAYER);
            assertTrue(session.trips().snapshot().isEmpty());
            assertEquals(1, session.openings().snapshot().size());
            session.enter(null);
            session.openings().observe(box(2), WANT, 8, 50);
            session.enter(PLAYER);
            assertEquals(1, session.openings().snapshot().size());
            assertEquals(2, store.keys(SCOPE, WORLD).size());
            try (var other = new DecisionExperience(store, "b".repeat(64))) {
                other.enter(PLAYER);
                assertTrue(other.openings().snapshot().isEmpty());
            }
        }
    }

    @Test
    void 回档后未来读数不参加判断_同格重新开箱不会被旧读数挡住() {
        learn(900);
        try (var store = open(); var session = new DecisionExperience(store, WORLD)) {
            session.enter(PLAYER);
            assertTrue(session.openings().estimates(DIM, WANT, 40).isEmpty());
            assertFalse(session.trips().estimate(SITE, BED, 40).observed());
            session.openings().observe(box(1), WANT, 20, 41);
            session.trips().completed(SITE, BED.cell(), 43, 100);
        }
        try (var store = open(); var next = new DecisionExperience(store, WORLD)) {
            next.enter(PLAYER);
            assertEquals(1, next.openings().snapshot().size());
            assertEquals(20, next.openings().snapshot().getFirst().count());
            assertEquals(1, next.trips().snapshot().size());
            assertFalse(next.trips().estimate(SITE, BED, 900).carriedFaster());
        }
    }

    @Test
    void 只跳过损坏样本_缺件数不当成扑空_未知版本不覆盖() throws IOException {
        learn(30);
        try (var store = open()) {
            var saved = JsonParser.parseString(store.read(SCOPE, WORLD, PLAYER.toString(), 8192)).getAsJsonObject();
            var openings = saved.getAsJsonArray("openings");
            openings.get(0).getAsJsonObject().remove("count");
            var overflow = openings.get(1).deepCopy().getAsJsonObject();
            overflow.addProperty("count", 4294967297L);
            openings.add(overflow);
            openings.add(new JsonObject());
            store.write(SCOPE, WORLD, PLAYER.toString(), saved.toString(), false);
            try (var next = new DecisionExperience(store, WORLD)) {
                next.enter(PLAYER);
                assertEquals(1, next.openings().snapshot().size());
                assertEquals(2, next.openings().snapshot().getFirst().at().x());
                assertTrue(next.trips().estimate(SITE, BED, 30).observed());
            }
            saved.addProperty("version", 4);
            store.write(SCOPE, WORLD, PLAYER.toString(), saved.toString(), false);
            try (var next = new DecisionExperience(store, WORLD)) {
                next.enter(PLAYER);
                assertTrue(next.trips().snapshot().isEmpty());
                next.trips().completed(SITE, BED.cell(), 40, 100);
            }
            assertEquals(saved.toString(), store.read(SCOPE, WORLD, PLAYER.toString(), 8192));
        }
    }

    @Test
    void 读不到整份时不以空白覆盖_下次唤醒可重新读取() throws IOException {
        learn(25);
        try (var store = open(); var session = new DecisionExperience(store, WORLD)) {
            String valid = store.read(SCOPE, WORLD, PLAYER.toString(), 8192);
            // 超出读取预算与数据库读失败一样，暂时不能确定存档里原来有什么。
            String unreadable = "x".repeat(2 * 1024 * 1024 + 1);
            store.write(SCOPE, WORLD, PLAYER.toString(), unreadable, false);
            session.enter(PLAYER);
            session.openings().observe(box(3), WANT, 15, 39);
            session.flush();
            assertEquals(unreadable, store.read(SCOPE, WORLD, PLAYER.toString(), unreadable.length()));
            store.write(SCOPE, WORLD, PLAYER.toString(), valid, false);
            session.enter(PLAYER);
            assertEquals(2, session.openings().snapshot().size());
            assertTrue(session.trips().estimate(SITE, BED, 40).observed());
        }
    }

    @Test
    void 只有开箱和往返的存档可继续学习() throws IOException {
        learn(30);
        try (var store = open(); var next = new DecisionExperience(store, WORLD)) {
            var saved = JsonParser.parseString(store.read(SCOPE, WORLD, PLAYER.toString(), 8192)).getAsJsonObject();
            saved.remove("costs");
            saved.addProperty("version", 1);
            store.write(SCOPE, WORLD, PLAYER.toString(), saved.toString(), false);
            next.enter(PLAYER);
            assertTrue(next.available());
            assertEquals(2, next.openings().snapshot().size());
            assertEquals(1, next.trips().snapshot().size());
            assertTrue(next.costs().snapshot().isEmpty());
        }
    }

    @Test
    void 整份损坏后从新观察恢复_频繁开箱和走路只保留最近的读数() throws IOException {
        try (var store = open(); var session = new DecisionExperience(store, WORLD)) {
            store.write(SCOPE, WORLD, PLAYER.toString(), "{", false);
            session.enter(PLAYER);
            for (int i = 1; i <= 520; i++) session.openings().observe(box(i), WANT, i, i);
            for (int i = 1; i <= 72; i++) session.trips().completed(SITE, BED.cell(), 520 + i, i);
        }
        try (var store = open(); var next = new DecisionExperience(store, WORLD)) {
            next.enter(PLAYER);
            assertEquals(512, next.openings().snapshot().size());
            assertEquals(9, next.openings().snapshot().getFirst().count());
            assertEquals(520, next.openings().snapshot().getLast().count());
            assertEquals(64, next.trips().snapshot().size());
            assertEquals(9, next.trips().snapshot().getFirst().walking());
            assertEquals(72, next.trips().snapshot().getLast().walking());
        }
    }

    @Test
    void 扩展尝试随角色进出隔离_关闭档不采集也不写诊断() throws IOException {
        long[] now = {100};
        var logged = new ArrayList<ActionAttempt>();
        var key = new AttemptKey(DIM, "gather", "dig", "hand", "0/0");
        try (var store = open(); var exp = new DecisionExperience(store, WORLD, () -> now[0],
                ExperienceMode.APPLY, logged::add)) {
            exp.enter(PLAYER);
            var tracker = exp.collector().begin("", "", key, 10, 100);
            tracker.start(100);
            tracker.advance(101, true);
            tracker.finish(105, CostAmount.time(5), AttemptEnd.DONE, "");
            assertEquals(1, exp.attempts().size());
            assertEquals(1, logged.size());
            exp.enter(new UUID(3, 4));
            assertEquals(0, exp.attempts().size());
        }
        try (var store = open(); var off = new DecisionExperience(store, WORLD, () -> now[0],
                ExperienceMode.OFF, logged::add)) {
            off.enter(PLAYER);
            assertFalse(off.collector().enabled());
            var tracker = off.collector().begin("", "", key, 10, 100);
            tracker.start(100);
            tracker.advance(101, true);
            assertTrue(tracker.finish(105, CostAmount.time(5), AttemptEnd.DONE, "").isEmpty());
            assertEquals(1, off.attempts().size());
            assertEquals(1, logged.size());
        }
    }

    @Test
    void 扩展尝试随存档恢复_旧版两组读数仍可读且不补造尝试() throws IOException {
        long[] now = {100};
        var key = new AttemptKey(DIM, "gather", "dig", "hand", "0/0");
        var attempt = new ActionAttempt("try-1", "", "", key, 10, 100, 100, 105, 5, 5, 5, 0,
                CostAmount.time(5), AttemptEnd.DONE, "", true, 105, Map.of(), null, "", -1, "",
                Set.of());
        try (var store = open(); var exp = new DecisionExperience(store, WORLD, () -> now[0],
                ExperienceMode.APPLY, AttemptLog.NONE)) {
            exp.enter(PLAYER);
            assertTrue(exp.attempts().observe(attempt));
            exp.openings().observe(box(1), WANT, 4, 10);
            exp.trips().completed(SITE, BED.cell(), 15, 500);
            exp.flush();
        }
        try (var store = open(); var next = new DecisionExperience(store, WORLD, () -> now[0])) {
            next.enter(PLAYER);
            assertEquals(List.of(attempt), next.attempts().snapshot());
        }
        try (var store = open()) {
            var saved = JsonParser.parseString(store.read(SCOPE, WORLD, PLAYER.toString(), 8192)).getAsJsonObject();
            saved.remove("attempts");
            saved.addProperty("version", 2);
            store.write(SCOPE, WORLD, PLAYER.toString(), saved.toString(), false);
            try (var legacy = new DecisionExperience(store, WORLD, () -> now[0])) {
                legacy.enter(PLAYER);
                assertTrue(legacy.attempts().snapshot().isEmpty());
                assertEquals(1, legacy.openings().snapshot().size());
                assertEquals(1, legacy.trips().snapshot().size());
            }
        }
    }
}
