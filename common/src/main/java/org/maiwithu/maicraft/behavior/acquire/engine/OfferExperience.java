// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.engine;

import java.util.List;
import java.util.ArrayList;

import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceContext;
import org.maiwithu.maicraft.behavior.experience.AttemptAtom;
import org.maiwithu.maicraft.behavior.experience.AttemptCollector;
import org.maiwithu.maicraft.behavior.experience.AttemptEnd;
import org.maiwithu.maicraft.behavior.experience.CostAmount;
import org.maiwithu.maicraft.behavior.experience.ResourcePrices;
import org.maiwithu.maicraft.behavior.experience.ShadowRanking;

/** 同一轮来源报价里，用已确认的联合尝试重排同批合法候选；不增删候选，也不改许可与范围筛选。 */
final class OfferExperience {
    private static final String SEPARATOR = "\u0000";

    private OfferExperience() {}

    static QuoteRound.Sorted reorder(AttemptCollector attempts, ItemRequest request, SourceContext context,
                                    long gameTick, int stillNeeded, QuoteRound.Sorted sorted) {
        if (!attempts.mode().applies() || sorted.candidates().size() != 1
                || attempts.history().size() == 0) {
            return sorted;
        }
        var goal = new ShadowRanking.Goal(ResourcePrices.timeOnly(), 0, 0, 0, 0, .9, 0);
        List<QuoteRound.Chosen> ranked = ShadowRanking.reorder(attempts.history(), gameTick,
                sorted.considered(), chosen -> key(chosen),
                chosen -> {
                    double raw = Math.max(1, chosen.offer().cost().expectedTicks());
                    return new ShadowRanking.Candidate(key(chosen),
                            AcquisitionAttempt.key(chosen.source(), request, context, chosen.offer()), raw,
                            List.of(new AttemptAtom(1, CostAmount.time(raw), AttemptEnd.DONE)));
                }, goal);
        if (ranked.equals(sorted.considered())) return sorted;
        boolean knownEnough = sorted.considered().stream().filter(c -> !c.offer().countUnknown())
                .mapToLong(c -> c.offer().obtainableCount()).sum() >= stillNeeded;
        List<QuoteRound.Chosen> plan = new ArrayList<>();
        int covered = 0;
        for (QuoteRound.Chosen chosen : ranked) {
            if (knownEnough && chosen.offer().countUnknown()) continue;
            plan.add(chosen);
            if (!chosen.offer().countUnknown()) covered += chosen.offer().obtainableCount();
            if (covered >= stillNeeded) break;
        }
        if (plan.isEmpty()) return sorted;
        if (!knownEnough && plan.stream().noneMatch(c -> c.offer().countUnknown())) {
            ranked.stream().filter(c -> c.offer().countUnknown()).findFirst().ifPresent(plan::add);
        }
        return new QuoteRound.Sorted(plan, sorted.refusals(), sorted.considered());
    }

    private static String key(QuoteRound.Chosen chosen) {
        return chosen.offer().source() + SEPARATOR + chosen.offer().hint();
    }
}
