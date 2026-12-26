// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import org.maiwithu.maicraft.behavior.experience.ActionAttempt;
import org.maiwithu.maicraft.behavior.experience.ActionCosts;
import org.maiwithu.maicraft.behavior.experience.ActionCosts.Activity;
import org.maiwithu.maicraft.behavior.experience.ActionCosts.Situation;
import org.maiwithu.maicraft.behavior.experience.ActionExperience;
import org.maiwithu.maicraft.behavior.experience.AttemptEnd;
import org.maiwithu.maicraft.behavior.experience.AttemptKey;
import org.maiwithu.maicraft.behavior.experience.AttemptLog;
import org.maiwithu.maicraft.behavior.experience.CostAmount;
import org.maiwithu.maicraft.behavior.experience.ExperienceMode;
import org.maiwithu.maicraft.behavior.experience.ExperienceModel;
import org.maiwithu.maicraft.kernel.storage.DocumentStore;

/** 运行档位覆盖报价入口：关闭不写扩展样本也不删旧读数，观察只留档不改报价，正式档才消费联合预测。 */
class DecisionCostModeTest {
    private static final String WORLD = "a".repeat(64);
    private static final String SCOPE = "decision-experience";
    private static final UUID PLAYER = new UUID(1, 2);
    private static final String DIM = "minecraft:overworld";
    private static final long NOW = 500_000;
    private static final Situation TRIP = new Situation(Activity.TRAVEL, DIM, "road", "walk");
    private static final Situation DIG = new Situation(Activity.ACQUIRE, DIM, "minecraft:stone", "MINE/hand");
    private static final double LEGACY = 100 * Math.pow(4, .25);
    @TempDir Path directory;

    private DocumentStore open(String name) {
        return DocumentStore.persistent(directory.resolve(name));
    }

    @Test
    void 三档同记一笔出行_关闭不写扩展观察只留档正式档才改报价() {
        for (ExperienceMode mode : ExperienceMode.values()) {
            try (var store = open(mode.name() + ".sqlite");
                 var exp = new DecisionExperience(store, WORLD, () -> NOW, mode, AttemptLog.NONE)) {
                exp.enter(PLAYER);
                exp.costs().record(TRIP, 100, 400, false);
                assertEquals(1, exp.costs().snapshot().size(), "旧倍率样本三档都照常积累");
                var quote = exp.costs().forecast(TRIP, 100);
                switch (mode) {
                    case OFF -> {
                        assertEquals(0, exp.attempts().size(), "关闭档不写扩展尝试");
                        assertEquals(LEGACY, quote.total(), 1e-9);
                    }
                    case OBSERVE -> {
                        assertEquals(1, exp.attempts().size(), "观察档只留样本");
                        assertEquals(LEGACY, quote.total(), 1e-9, "观察档输出与关闭档一致");
                    }
                    case APPLY -> {
                        assertEquals(1, exp.attempts().size());
                        assertEquals(175.0, quote.total(), 1e-9, "正式档按联合预测计价");
                    }
                }
                exp.flush();
            }
            // 重进同一份存档：档位口径与样本仍然一致，关闭档没有偷偷留下扩展记录。
            try (var store = open(mode.name() + ".sqlite");
                 var again = new DecisionExperience(store, WORLD, () -> NOW, mode, AttemptLog.NONE)) {
                again.enter(PLAYER);
                int expected = mode == ExperienceMode.OFF ? 0 : 1;
                assertEquals(expected, again.attempts().size());
                assertEquals(1, again.costs().snapshot().size());
                double total = again.costs().forecast(TRIP, 100).total();
                assertEquals(mode == ExperienceMode.APPLY ? 175.0 : LEGACY, total, 1e-9);
            }
        }
    }

    @Test
    void 旧档只有旧倍率记录时_新增无关扩展样本不冲掉旧预测() throws IOException {
        try (var store = open("legacy.sqlite");
             var seed = new DecisionExperience(store, WORLD, () -> NOW, ExperienceMode.OFF, AttemptLog.NONE)) {
            seed.enter(PLAYER);
            seed.costs().record(TRIP, 100, 400, false);
            seed.flush();
        }
        try (var store = open("legacy.sqlite")) {
            // 模拟只有旧两组读数和旧倍率样本的存档：去掉扩展尝试并按旧版本号写回。
            var saved = JsonParser.parseString(store.read(SCOPE, WORLD, PLAYER.toString(), 2 * 1024 * 1024))
                    .getAsJsonObject();
            saved.remove("attempts");
            saved.addProperty("version", 2);
            store.write(SCOPE, WORLD, PLAYER.toString(), saved.toString(), false);
            try (var exp = new DecisionExperience(store, WORLD, () -> NOW, ExperienceMode.APPLY, AttemptLog.NONE)) {
                exp.enter(PLAYER);
                assertEquals(0, exp.attempts().size());
                assertEquals(LEGACY, exp.costs().forecast(TRIP, 100).total(), 1e-9, "旧倍率学习照常可用");
                // 另一类动作的新读数进入联合窗口，但这一类动作没有匹配样本，旧预测必须保留。
                exp.costs().record(DIG, 50, 100, false);
                assertEquals(1, exp.attempts().size());
                assertEquals(LEGACY, exp.costs().forecast(TRIP, 100).total(), 1e-9,
                        "无关领域的新样本不能把旧倍率预测冲回原价");
                assertTrue(exp.costs().forecast(DIG, 50).total() != 50, "有匹配读数的领域才用联合预测");
            }
        }
    }

    @Test
    void 关闭档记录不改写已有扩展历史_也不清除未来刻读数() {
        var history = new ActionExperience(() -> NOW, () -> {}, new ExperienceModel());
        var future = new ActionAttempt("future", "", "",
                new AttemptKey(DIM, "TRAVEL/road", "walk", "legacy", ""), 100, 600_000, 600_000, 600_100,
                10, 10, 10, 0, CostAmount.time(10), AttemptEnd.DONE, "", true, 600_100, Map.of(), null,
                "", -1, "", Set.of());
        history.observe(future);
        var costs = new ActionCosts(() -> NOW, () -> {}, history, ExperienceMode.OFF);
        costs.record(TRIP, 100, 400, false);
        assertEquals(List.of(future), history.snapshot(), "关闭档不删也不写扩展窗口");
        assertEquals(1, costs.snapshot().size(), "旧倍率样本照常积累");
        assertEquals(LEGACY, costs.forecast(TRIP, 100).total(), 1e-9);
    }

    @Test
    void 关闭档接收同步不把对端扩展尝试落盘_本地读数照常保存() {
        var row = new ActionAttempt("remote", "", "",
                new AttemptKey(DIM, "TRAVEL/road", "walk", "legacy", ""), 100, 1, 1, 500,
                10, 10, 10, 0, CostAmount.time(10), AttemptEnd.DONE, "", true, 500, Map.of(), null,
                "", -1, "", Set.of());
        try (var store = open("sync-off.sqlite");
             var local = new DecisionExperience(store, WORLD, () -> NOW, ExperienceMode.OFF, AttemptLog.NONE)) {
            local.enter(PLAYER);
            local.accept(new DecisionExperience.Snapshot(3, List.of(), List.of(), List.of(), List.of(row)));
            assertEquals(0, local.attempts().size(), "关闭档不能通过同步入口落扩展尝试");
            assertEquals(0, local.changes(), "只有被拒的扩展尝试时不触发保存");
            local.costs().record(TRIP, 100, 400, false);
            assertEquals(1, local.costs().snapshot().size());
            local.flush();
        }
        try (var store = open("sync-off.sqlite");
             var again = new DecisionExperience(store, WORLD, () -> NOW, ExperienceMode.OFF, AttemptLog.NONE)) {
            again.enter(PLAYER);
            assertEquals(0, again.attempts().size());
            assertEquals(1, again.costs().snapshot().size());
        }
    }
}
