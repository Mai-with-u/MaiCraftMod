// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.engine;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

import org.maiwithu.maicraft.behavior.acquire.engine.QuoteRound.Chosen;
import org.maiwithu.maicraft.behavior.acquire.spi.AcquisitionCost;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceQuote;

/** 只比同一批没开过的箱子。每次算到拿够或试完为止，实际只迈第一步。 */
final class ProbeRoute {
    private ProbeRoute() {}

    /** 费用按刻算，最慢一成跨过某一站时只取落进这一成的那部分。 */
    record Cost(double lower, double upper, double slowest) {
        double score() { return 0.75 * upper + 0.25 * slowest; }
    }

    static Chosen first(Chosen original, List<Chosen> choices, int attempts) {
        // 试不完同一批时，各路最后没去看的箱子不同，不能只看省了几步路。
        if (choices.size() < 2 || choices.size() > attempts) return original;
        var start = original.offer().at();
        for (Chosen choice : choices) {
            var offer = choice.offer();
            if (choice.source() != original.source() || offer.probe() == null || !offer.countUnknown()
                    || offer.at() == null || start == null || !Objects.equals(start.dimension(), offer.at().dimension())
                    || offer.cost().riskBlocks() != 0 || offer.searching()) return original;
        }
        // 沿用每次到场再挑最近一处的走法作基线。若有两份报价指向同一格，不能当成两次机会。
        if (choices.stream().map(c -> c.offer().at()).distinct().count() != choices.size()) return original;
        List<Chosen> baseline = nearest(original, choices);
        Cost old = cost(baseline);
        if (old == null) return original;
        Best best = new Best(original, old);
        compare(new ArrayList<>(), choices, best, old);
        if (best.first == original) return original;
        var offer = best.first.offer();
        String note = offer.risk() + "；按同类箱子首次开箱的经验，连着扑空的路费也算上，先试这里更省";
        return new Chosen(best.first.source(), new SourceQuote.Offer(offer.source(), offer.obtainableCount(),
                offer.cost(), note, offer.hint(), offer.searching(), offer.at(), offer.digging(), offer.visit()));
    }

    private static List<Chosen> nearest(Chosen first, List<Chosen> choices) {
        List<Chosen> path = new ArrayList<>();
        path.add(first);
        while (path.size() < choices.size()) {
            var at = path.getLast().offer().at();
            path.add(choices.stream().filter(c -> !path.contains(c))
                    .min(Comparator.comparingDouble(c -> c.offer().visit().from(at, c.offer()))).orElseThrow());
        }
        return path;
    }

    /** 只有走完所有失败分支的路线才能替换原来那条。 */
    private static final class Best {
        Chosen first;
        Cost cost;

        Best(Chosen first, Cost cost) {
            this.first = first;
            this.cost = cost;
        }
    }

    // 本次最多连续试三处，逐一比较至多六个顺序。平手不来回换路。
    private static void compare(List<Chosen> prefix, List<Chosen> choices, Best best, Cost old) {
        if (prefix.size() == choices.size()) {
            Cost next = cost(prefix);
            if (next != null && next.upper < old.lower && next.score() < best.cost.score()) {
                best.cost = next;
                best.first = prefix.getFirst();
            }
            return;
        }
        for (Chosen choice : choices) {
            if (prefix.contains(choice)) continue;
            prefix.add(choice);
            compare(prefix, choices, best, old);
            prefix.removeLast();
        }
    }

    static Cost cost(List<Chosen> path) {
        double least = 1, most = 1;
        double lower = 0, upper = 0, slowest = 0;
        SourceQuote.Offer previous = null;
        for (Chosen stop : path) {
            var offer = stop.offer();
            var probe = offer.probe();
            // 连走时按上一站到这一站的路重新算，超出范围不把这条退路当成能走。
            double blocks = previous == null ? offer.cost().total() : offer.visit().from(previous.at(), offer);
            if (!Double.isFinite(blocks)) return null;
            double ticks = blocks * AcquisitionCost.ticksPerBlock();
            lower += ticks * least;
            upper += ticks * most;
            slowest += ticks * Math.min(1, most / 0.1);
            // 前面全空必然还得走，任意一处就够则不用走。只用并集上界和交集上界，不把相邻箱子当独立抽奖。
            least = Math.max(0, least - probe.anyUpper());
            most = Math.min(most, 1 - probe.enoughLower());
            previous = offer;
        }
        return new Cost(lower, upper, slowest);
    }
}
