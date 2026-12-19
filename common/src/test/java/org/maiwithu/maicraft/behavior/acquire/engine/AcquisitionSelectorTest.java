// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.acquire.spi.AcquisitionCost;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceQuote;

/** 挑来源：按总代价从低到高凑够数量；数量没凑够才带上一只没开过的箱子碰运气。 */
class AcquisitionSelectorTest {

    private static SourceQuote.Offer offer(String name, int count, double distance, int actions) {
        return new SourceQuote.Offer(name, count, new AcquisitionCost(distance, actions), null);
    }

    private static SourceQuote.Offer unknown(String name, double distance) {
        return new SourceQuote.Offer(name, SourceQuote.Offer.UNKNOWN_COUNT,
                new AcquisitionCost(distance, 4), "没开过", "1,2,3");
    }

    @Test
    void 按总代价从低到高排() {
        List<SourceQuote.Offer> plan = AcquisitionSelector.choose(
                List.of(offer("远的", 64, 200, 4), offer("近的", 2, 8, 2)), 66);
        assertEquals(List.of("近的", "远的"), plan.stream().map(SourceQuote.Offer::source).toList());
    }

    @Test
    void 一处能凑够时_不为了先拿便宜的一件再补十件贵的() {
        // 近的一件代价 1+4*10=41，稍远的一处十件代价 2+4*10=42；要十件直接拿第二处 42，
        // 比先拿一件再补十件（83）便宜。挑来源要找总代价最低的组合，不是见便宜就先拿。
        SourceQuote.Offer one = offer("近处一件", 1, 1, 4);
        SourceQuote.Offer ten = offer("稍远十件", 10, 2, 4);

        List<SourceQuote.Offer> plan = AcquisitionSelector.choose(List.of(one, ten), 10);

        assertEquals(List.of("稍远十件"), plan.stream().map(SourceQuote.Offer::source).toList());
    }

    @Test
    void 两处合起来才够时_挑总代价最低的那一对() {
        // A 一件代价 30、B 五件代价 30、C 四件代价 59：要五件，B 单独 30 最省，不拿 A 再补。
        SourceQuote.Offer one = offer("A", 1, 20, 1);
        SourceQuote.Offer five = offer("B", 5, 20, 1);
        SourceQuote.Offer ten = offer("C", 4, 49, 1);
        assertEquals(List.of("B"), AcquisitionSelector.choose(List.of(one, five, ten), 5).stream()
                .map(SourceQuote.Offer::source).toList());

        // 要七件：B+C 共 89 最省，不拿 A 再补。
        assertEquals(List.of("B", "C"), AcquisitionSelector.choose(List.of(one, five, ten), 7).stream()
                .map(SourceQuote.Offer::source).toList());
    }

    @Test
    void 凑够就停_不为了多余的货多跑路() {
        List<SourceQuote.Offer> plan = AcquisitionSelector.choose(
                List.of(offer("近的", 3, 8, 2), offer("远的", 64, 200, 4)), 3);
        assertEquals(List.of("近的"), plan.stream().map(SourceQuote.Offer::source).toList());
    }

    @Test
    void 明确的货不够_带上一只没开过的箱子_排在明确报价后面() {
        List<SourceQuote.Offer> plan = AcquisitionSelector.choose(
                List.of(unknown("没开过的箱子", 5), offer("近的", 1, 8, 2)), 3);
        assertEquals(List.of("近的", "没开过的箱子"), plan.stream().map(SourceQuote.Offer::source).toList());
    }

    @Test
    void 明确的货够用_没开过的箱子不参与() {
        List<SourceQuote.Offer> plan = AcquisitionSelector.choose(
                List.of(unknown("没开过的箱子", 5), offer("近的", 8, 8, 2)), 3);
        assertEquals(List.of("近的"), plan.stream().map(SourceQuote.Offer::source).toList());
    }

    @Test
    void 要等的按等多久折算_等得久的排在走几步就拿得到的后面() {
        // 网络下单要等半分钟（600 刻折 129 格），比走 60 格去箱子里拿还慢；只等五秒（100 刻折 21.5 格）就比它快。
        SourceQuote.Offer slowOrder = new SourceQuote.Offer("网络下单", 8, new AcquisitionCost(0, 3).withWait(600), null);
        SourceQuote.Offer quickOrder = new SourceQuote.Offer("网络下单", 8, new AcquisitionCost(0, 3).withWait(100), null);
        SourceQuote.Offer chest = offer("箱子", 8, 60, 4);
        assertEquals(List.of("箱子"), AcquisitionSelector.choose(List.of(slowOrder, chest), 8).stream()
                .map(SourceQuote.Offer::source).toList());
        assertEquals(List.of("网络下单"), AcquisitionSelector.choose(List.of(chest, quickOrder), 8).stream()
                .map(SourceQuote.Offer::source).toList());
        assertEquals(new AcquisitionCost(0, 3).total() + 600 * 4.3 / 20, slowOrder.cost().total(), 1e-9,
                "站着等一秒按走路一秒折算");
    }

    @Test
    void 一条报价都没有_计划为空() {
        assertTrue(AcquisitionSelector.choose(List.of(), 3).isEmpty());
    }

    @Test
    void 凑四件不能拿同一份库存两次() {
        // 最后两件比前两处合起来便宜，但不能倒过来改写凑四件时用掉的那两处。
        var offers = List.of(offer("甲", 1, 2, 0), offer("乙", 1, 3, 0), offer("丙", 2, 4, 0));
        assertEquals(offers, AcquisitionSelector.choose(offers, 4));
    }

    @Test
    void 需求再大也只按实际报价凑数() {
        var few = List.of(offer("少量", 3, 1, 0), unknown("未开过", 3));
        assertEquals(few, AcquisitionSelector.choose(few, Integer.MAX_VALUE));
        var many = List.of(offer("甲", 1_500_000_000, 2, 0), offer("乙", 1_500_000_000, 3, 0));
        assertEquals(many, AcquisitionSelector.choose(List.of(many.getFirst(), many.getLast(),
                unknown("未开过", 1)), Integer.MAX_VALUE));
    }

    @Test
    void 各处报价最多取一次_最低总代价和枚举每个组合相同() {
        var random = new Random(117);
        for (int trial = 0; trial < 500; trial++) {
            int need = 1 + random.nextInt(30);
            var offers = new ArrayList<SourceQuote.Offer>();
            for (int i = 0; i < 7; i++) {
                offers.add(offer("仓库" + i, 1 + random.nextInt(8), random.nextInt(12), 0));
            }
            // 全部加起来仍然缺货时，先尽量多拿。能凑够时，只比较凑够的方案。
            int target = Math.min(need, offers.stream().mapToInt(SourceQuote.Offer::obtainableCount).sum());
            double best = Double.POSITIVE_INFINITY;
            for (int mask = 0; mask < (1 << offers.size()); mask++) {
                int count = 0;
                double cost = 0;
                for (int i = 0; i < offers.size(); i++) {
                    if ((mask & (1 << i)) == 0) continue;
                    count += offers.get(i).obtainableCount();
                    cost += offers.get(i).cost().total();
                }
                if (count >= target) best = Math.min(best, cost);
            }
            var plan = AcquisitionSelector.choose(offers, need);
            assertEquals(plan.size(), plan.stream().distinct().count());
            assertTrue(plan.stream().mapToInt(SourceQuote.Offer::obtainableCount).sum() >= target);
            assertEquals(best, plan.stream().mapToDouble(offer -> offer.cost().total()).sum());
        }
    }
}
