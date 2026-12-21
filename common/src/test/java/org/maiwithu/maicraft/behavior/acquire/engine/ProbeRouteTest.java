// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.acquire.FakeBackpack;
import org.maiwithu.maicraft.behavior.acquire.ScriptedSource;
import org.maiwithu.maicraft.behavior.acquire.engine.QuoteRound.Chosen;
import org.maiwithu.maicraft.behavior.acquire.spi.AcquireVia;
import org.maiwithu.maicraft.behavior.acquire.spi.AcquisitionCost;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceQuote;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;

/** 箱子里有多少只在打开后才知道，挑路时只给同类经验。 */
class ProbeRouteTest {
    private final ScriptedSource boxes = new ScriptedSource("箱子", AcquireVia.CONTAINER, new FakeBackpack(36));

    private Chosen box(int x, double enough, double any) {
        var offer = new SourceQuote.Offer("箱子", -1, new AcquisitionCost(Math.abs(x), 4), "没看过", "" + x)
                .at(WorldPosition.here(x, 64, 0)).withProbe(new SourceQuote.Probe(enough, any, 64));
        return new Chosen(boxes, offer);
    }

    @Test
    void 从上一站计路且完全相关时两处都扑空的上界不会相乘() {
        var cost = ProbeRoute.cost(List.of(box(5, .95, .98), box(10, .95, .98), box(-10, .2, .8)));
        double ticks = AcquisitionCost.ticksPerBlock();
        assertEquals(45 + .05 * (45 + 60), cost.upper() / ticks, 1e-8);
        assertEquals(45 + .5 * (45 + 60), cost.slowest() / ticks, 1e-8);
        assertEquals(45 + .02 * 45, cost.lower() / ticks, 1e-8);
    }

    @Test
    void 只在同批都能试且平均与慢尾都省时才改第一站() {
        var near = box(2, 0, .05);
        var far = box(10, .95, 1);
        var choices = List.of(near, far);
        var result = QuoteRound.sort(List.of(new QuoteRound.Answered(boxes,
                new SourceQuote.Offers(List.of(near.offer(), far.offer())))), 1, null, Set.of());
        assertEquals(far.offer().at(), result.candidates().getFirst().offer().at());
        assertTrue(result.candidates().getFirst().offer().countUnknown());
        assertEquals(near, ProbeRoute.first(near, choices, 1));
        assertEquals(near, ProbeRoute.first(near, List.of(near, box(-63, 1, 1)), 2));
        assertEquals(near, ProbeRoute.first(near, List.of(near, box(10, 0, 1)), 2));
    }

    @Test
    void 平均省一点但最慢一成走得太远时不换() {
        var near = box(1, .5, .5);
        var far = box(15, .8, .8);
        var old = ProbeRoute.cost(List.of(near, far));
        var next = ProbeRoute.cost(List.of(far, near));
        assertTrue(next.upper() < old.lower());
        assertTrue(next.score() > old.score());
        assertEquals(near, ProbeRoute.first(near, List.of(near, far), 2));
    }
}
