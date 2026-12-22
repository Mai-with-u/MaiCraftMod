// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.experience;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import org.junit.jupiter.api.Test;

/** 联合经验分布：硬匹配、区域折扣、衰减、规模缩放、先验收缩、未裁定单列与离散尾部。 */
class ExperienceModelTest {
    private static final AttemptKey KEY = new AttemptKey("地面", "放置", "侧面", "手", "山");
    private static final AttemptKey OTHER_AREA = new AttemptKey("地面", "放置", "侧面", "手", "海");
    private static final AttemptKey OTHER_DIMENSION = new AttemptKey("下界", "放置", "侧面", "手", "山");

    private static ActionAttempt attempt(String id, long completed, AttemptKey key, double raw,
                                         double ticks, AttemptEnd end) {
        return new ActionAttempt(id, key, raw, 0, completed - 10, completed, 10,
                CostAmount.time(ticks), end, end == AttemptEnd.DONE ? "" : end.name());
    }

    private static ActionAttempt attempt(String id, long completed, AttemptKey key, double raw,
                                         CostAmount cost, AttemptEnd end) {
        return new ActionAttempt(id, key, raw, 0, completed - 10, completed, 10, cost, end,
                end == AttemptEnd.DONE ? "" : end.name());
    }

    @Test
    void 硬条件与区域折扣_时间衰减与先验收缩决定权重和有效样本量() {
        var prior = List.of(new AttemptAtom(1, CostAmount.time(100), AttemptEnd.DONE));
        var old = attempt("1", 100, KEY, 100, 200, AttemptEnd.DONE);
        var later = attempt("2", 24_100, KEY, 100, 400, AttemptEnd.BLOCKED);
        var wrong = attempt("3", 100, OTHER_DIMENSION, 100, 400, AttemptEnd.BLOCKED);
        var cancel = attempt("4", 100, KEY, 100, 400, AttemptEnd.CANCELLED);
        var view = new ExperienceModel().predict(KEY, 24_100, 100, prior,
                List.of(old, later, old, wrong, cancel));
        assertEquals(0.5, view.weight(), 1e-12);
        assertEquals(0.5, view.excludedWeight(), 1e-12);
        assertEquals(1, view.effective(), 1e-12);
        assertEquals(400 / 3.5, view.meanTicks(), 1e-9);
        assertEquals(0, view.failure(), 1e-12);
        assertEquals(200, view.quantile(.9), 1e-12);
        assertEquals(1, view.matched());
    }

    @Test
    void 其他区域按折扣计权_规模超出范围不参与_冷启动原样返回基线() {
        var prior = List.of(new AttemptAtom(1, CostAmount.time(100), AttemptEnd.DONE));
        var old = attempt("1", 100, KEY, 100, 200, AttemptEnd.DONE);
        var model = new ExperienceModel();
        assertEquals(0.1, model.predict(OTHER_AREA, 24_100, 100, prior, List.of(old)).weight(), 1e-12);
        assertEquals(0, model.predict(KEY, 24_100, 301, prior, List.of(old)).weight(), 1e-12);
        var cold = model.predict(KEY, 50, 100, prior, List.of());
        assertEquals(0, cold.weight(), 1e-12);
        assertEquals(100, cold.meanTicks(), 1e-12);
        var later = attempt("2", 24_100, KEY, 100, 400, AttemptEnd.BLOCKED);
        assertEquals(0.5 / 3.5, model.predict(KEY, 48_100, 100, prior, List.of(later)).failure(), 1e-12);
        assertEquals(0.5, model.predict(KEY, 48_100, 100, prior, List.of(later)).weight(), 1e-12);
    }

    @Test
    void 成功耗时按规模缩放而失败已付不缩放_联合损耗保持在同一原子上() {
        var prior = List.of(new AttemptAtom(1, CostAmount.time(100), AttemptEnd.DONE));
        var loss = new CostAmount(30, 6, 2, 4, Map.of("minecraft:oak_log", 1.0));
        var success = attempt("1", 10, KEY, 100, loss, AttemptEnd.DONE);
        var blocked = attempt("2", 10, KEY, 100,
                new CostAmount(70, 2, 0, 1, Map.of()), AttemptEnd.BLOCKED);
        var view = new ExperienceModel(24_000, 3, 0.2, 0.5, 2)
                .predict(KEY, 24_010, 200, prior, List.of(success, blocked));
        assertEquals(.5, view.weight(), 1e-12);
        var scaled = view.atoms().stream()
                .filter(a -> a.end() == AttemptEnd.DONE && a.cost().hp() == 6).findFirst().orElseThrow();
        assertEquals(60, scaled.cost().ticks(), 1e-12);
        assertEquals(6, scaled.cost().hp(), 1e-12);
        assertEquals(1, scaled.cost().items().get("minecraft:oak_log"), 1e-12);
        var failed = view.atoms().stream().filter(a -> a.end() == AttemptEnd.BLOCKED).findFirst().orElseThrow();
        assertEquals(70, failed.cost().ticks(), 1e-12);
        assertEquals(.25 / 3.5, view.probability(AttemptEnd.BLOCKED), 1e-12);
    }

    @Test
    void 未来刻和未完成刻的样本不参与预测_取消与未知只计排除权重() {
        var prior = List.of(new AttemptAtom(1, CostAmount.time(100), AttemptEnd.DONE));
        var old = attempt("1", 100, KEY, 100, 200, AttemptEnd.DONE);
        var model = new ExperienceModel();
        assertEquals(100, model.predict(KEY, 100, 100, prior, List.of(old)).meanTicks(), 1e-12);
        var unknown = attempt("2", 100, KEY, 100, 400, AttemptEnd.UNKNOWN);
        var view = model.predict(KEY, 24_100, 100, prior, List.of(unknown));
        assertEquals(0, view.weight(), 1e-12);
        assertEquals(0.5, view.excludedWeight(), 1e-12);
        assertEquals(0, view.matched());
        assertEquals(100, model.predict(KEY, 24_100, 100, prior,
                List.of(attempt("3", 24_100, KEY, 100, 400, AttemptEnd.BLOCKED))).meanTicks(), 1e-12);
        var unattributed = new ActionAttempt("4", "", "", KEY, 100, 0, 90, 100, 1, 1, 10, 0,
                CostAmount.time(400), AttemptEnd.DONE, "", false, 100, Map.of(), null, "", -1, "",
                Set.of(CostPart.ITEMS));
        var unrecorded = new ActionAttempt("5", "", "", KEY, 100, 0, 90, 100, 1, 1, 10, 0,
                CostAmount.time(400), AttemptEnd.DONE, "", true, 100, Map.of(), null, "", -1, "",
                Set.of(CostPart.ITEMS));
        var mixed = model.predict(KEY, 200, 100, prior, List.of(unattributed, unrecorded));
        double fresh = Math.pow(.5, 100.0 / 24_000);
        assertEquals(fresh, mixed.weight(), 1e-12);
        assertEquals(fresh, mixed.excludedWeight(), 1e-12);
        assertEquals(1, mixed.matched());
    }

    @Test
    void 多资源代价与残余损失一起评分_风险权重介于均值与尾部之间() {
        var prices = new ResourcePrices(30, 10, 1, Map.of("minecraft:oak_log", 5.0));
        var prior = List.of(new AttemptAtom(1, CostAmount.time(60), AttemptEnd.DONE));
        var success = attempt("1", 100, KEY, 100, CostAmount.time(60), AttemptEnd.DONE);
        var death = attempt("2", 110, KEY, 100,
                new CostAmount(20, 6, 1, 8, Map.of()), AttemptEnd.DIED);
        var model = new ExperienceModel(24_000, 3, 0.2, 0.5, 2);
        var view = model.predict(KEY, 24_000, 100, prior, List.of(success, death));
        var loss = new RecoveryPlanner.Goal(prices, 600, 3000, 900, 0, .9, 0)
                .loss(new RecoveryPlanner.Path(.05, new CostAmount(20, 2, 1, 3,
                        Map.of("minecraft:oak_log", 1.0)), AttemptEnd.DIED));
        assertEquals(3098, loss, 1e-9);
        double tail = view.tailLoss(.9, prices, 600, 3000);
        double mean = view.expectedCost(prices) + 600 * (view.failure() - view.probability(AttemptEnd.DIED))
                + 3000 * view.probability(AttemptEnd.DIED);
        double score = view.score(.9, .3, prices, 600, 3000);
        assertTrue(mean <= score + 1e-8 && score <= tail + 1e-8);
    }

    @Test
    void 离散尾部只取跨过分位点的那部分概率且与顺序无关() {
        var rng = new Random(81377);
        for (int n = 0; n < 1000; n++) {
            var values = new ArrayList<Integer>();
            for (int i = 0; i < 20; i++) values.add(rng.nextInt(3000));
            double tail = CostView.tail(values, value -> .05, Integer::doubleValue, .9);
            Collections.sort(values);
            assertEquals((values.get(18) + values.get(19)) / 2.0, tail, 1e-7);
            assertEquals(tail, CostView.tail(values.reversed(), value -> .05, Integer::doubleValue, .9), 1e-9);
        }
        var events = List.of(new AttemptAtom(.05, CostAmount.time(3098), AttemptEnd.DIED),
                new AttemptAtom(.95, CostAmount.time(20), AttemptEnd.DONE));
        assertEquals(1559, CostView.tail(events, AttemptAtom::probability, a -> a.cost().ticks(), .9), 1e-9);
    }

    @Test
    void 非法输入被拒绝() {
        assertThrows(IllegalArgumentException.class, () -> new CostView(
                List.of(new AttemptAtom(.8, CostAmount.time(100), AttemptEnd.DONE)), 0, 0, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new AttemptAtom(0,
                CostAmount.time(100), AttemptEnd.DONE));
        assertThrows(IllegalArgumentException.class, () -> CostAmount.time(Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> new AttemptAtom(.5,
                CostAmount.time(10), AttemptEnd.UNKNOWN));
        assertThrows(IllegalArgumentException.class, () -> new AttemptKey("", "t", "m", "e", "a"));
        assertThrows(IllegalArgumentException.class, () -> new ExperienceModel().predict(KEY, 10, 0,
                List.of(new AttemptAtom(1, CostAmount.time(1), AttemptEnd.DONE)), List.of()));
        assertThrows(IllegalArgumentException.class, () -> new ResourcePrices(-1, 0, 0, Map.of()));
    }
}
