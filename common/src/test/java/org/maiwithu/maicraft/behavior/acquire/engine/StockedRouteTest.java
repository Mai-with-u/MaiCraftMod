// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;

import org.maiwithu.maicraft.behavior.acquire.FakeBackpack;
import org.maiwithu.maicraft.behavior.acquire.ScriptedSource;
import org.maiwithu.maicraft.behavior.acquire.engine.QuoteRound.Chosen;
import org.maiwithu.maicraft.behavior.acquire.spi.AcquisitionCost;
import org.maiwithu.maicraft.behavior.acquire.spi.AcquireVia;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceQuote;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;

/** 用小规模穷举核对选箱、走法和提前取够。直取与逐站走都以拿够这次新增件数为终点。 */
class StockedRouteTest {
    private final ScriptedSource source = new ScriptedSource("木箱", AcquireVia.CONTAINER, new FakeBackpack(36));

    private Chosen stop(int x, int count, double reach) {
        return new Chosen(source, new SourceQuote.Offer("木箱", count, new AcquisitionCost(Math.abs(x), 4),
                null, "" + x).at(WorldPosition.here(x, 64, 0)).withVisit(reach, null));
    }

    private Chosen direct(int count, double price) {
        return new Chosen(source, new SourceQuote.Offer("直接拿", count, new AcquisitionCost(0, 0, price), null));
    }

    @Test
    void 同侧只走到最远一处_异侧要走回头路_到第二站也按愿意走多远来算() {
        var first = stop(40, 6, 128);
        var same = stop(50, 4, 128);
        var other = stop(-50, 4, 128);
        var one = direct(10, 150);
        assertEquals(List.of(first, same), StockedRoute.choose(List.of(one), List.of(one, first, same), 10));
        assertEquals(List.of(one), StockedRoute.choose(List.of(first, other), List.of(one, first, other), 10));
        var costly = direct(10, 250);
        assertEquals(List.of(first, other), StockedRoute.choose(List.of(costly), List.of(costly, first, other), 10));
        assertEquals(List.of(costly), StockedRoute.choose(List.of(costly),
                List.of(costly, stop(40, 6, 64), stop(-50, 4, 64)), 10));
    }

    @Test
    void 同一箱与疑似大箱两半不靠相加胜出_同价或超出规模保留原计划() {
        var old = List.of(direct(10, 130));
        var a = stop(10, 5, 64);
        for (int x : List.of(10, 11, 50)) {
            assertSame(old, StockedRoute.choose(old, List.of(a, stop(x, 5, 64), old.getFirst()), 10));
        }
        List<Chosen> many = new ArrayList<>();
        for (int i = 0; i < 9; i++) many.add(stop(i * 3, 5, 64));
        many.add(old.getFirst());
        assertSame(old, StockedRoute.choose(old, many, 10));
    }

    @Test
    void 不同数量与位置逐一对照所有走法() {
        var random = new Random(5721);
        for (int trial = 0; trial < 300; trial++) {
            int need = 2 + random.nextInt(16);
            var one = direct(need, 50 + random.nextInt(420));
            List<Chosen> choices = new ArrayList<>();
            for (int i = 1; i <= 6; i++) {
                int x = (i * 10 + random.nextInt(5)) * (random.nextBoolean() ? 1 : -1);
                choices.add(stop(x, 1 + random.nextInt(6), 128));
            }
            double expected = Math.min(one.offer().cost().total(), enumerate(choices, need, 0));
            choices.add(one);
            var path = StockedRoute.choose(List.of(one), choices, need);
            int here = 0;
            double paid = 0;
            for (Chosen choice : path) {
                if (choice == one) paid += choice.offer().cost().total();
                else {
                    paid += Math.abs(here - choice.offer().at().x()) + 40;
                    here = choice.offer().at().x();
                }
                need -= Math.min(need, choice.offer().obtainableCount());
            }
            assertEquals(0, need);
            assertEquals(expected, paid, .00001, "第 " + trial + " 处现场");
        }
    }

    // 穷举剩余每个可能的下一站，独立按坐标差算出真实要走的路。
    private double enumerate(List<Chosen> choices, int need, int from) {
        if (need <= 0) return 0;
        double best = Double.POSITIVE_INFINITY;
        for (Chosen next : choices) {
            var left = new ArrayList<>(choices);
            left.remove(next);
            int to = next.offer().at().x();
            best = Math.min(best, Math.abs(to - from) + 40
                    + enumerate(left, need - next.offer().obtainableCount(), to));
        }
        return best;
    }
}
