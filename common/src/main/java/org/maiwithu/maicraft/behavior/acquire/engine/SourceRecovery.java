// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.engine;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.maiwithu.maicraft.behavior.acquire.spi.AcquisitionCost;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceContext;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceQuote;
import org.maiwithu.maicraft.behavior.experience.AttemptCollector;
import org.maiwithu.maicraft.behavior.experience.RecoveryChoices;

/**
 * 取货只剩一件时的失败恢复图：当前缺口、工具条件与同批合法来源是可见状态，
 * 每个来源的已确认成功率与已付代价取自真实来源尝试；某个来源受阻后转入其余来源的恢复路径。
 * 只比较整条路径的均值与最差尾部；未知箱、查找型报价、连走报价、证据不足或预算耗尽都保留原挑路。
 */
final class SourceRecovery {
    private SourceRecovery() {}

    static List<QuoteRound.Chosen> refine(AttemptCollector attempts, ItemRequest request, SourceContext context,
                                          QuoteRound.Sorted sorted, int stillNeeded) {
        return refine(attempts, request, context, sorted, stillNeeded, RecoveryChoices.BUDGET);
    }

    static List<QuoteRound.Chosen> refine(AttemptCollector attempts, ItemRequest request, SourceContext context,
                                          QuoteRound.Sorted sorted, int stillNeeded, int budget) {
        List<QuoteRound.Chosen> original = sorted.candidates();
        if (!attempts.mode().applies() || stillNeeded != 1 || sorted.considered().size() < 2) return original;
        if (original.isEmpty() || sorted.considered().size() > RecoveryChoices.LIMIT) return original;
        List<QuoteRound.Chosen> legal = new ArrayList<>();
        Set<String> keys = new HashSet<>();
        for (QuoteRound.Chosen chosen : sorted.considered()) {
            SourceQuote.Offer offer = chosen.offer();
            if (offer.countUnknown() || offer.searching() || offer.probe() != null || offer.visit() != null
                    || offer.obtainableCount() < 1) return original;
            if (!keys.add(QuoteRound.offerKey(offer))) return original;
            legal.add(chosen);
        }
        // 原方案排最前，恢复代价相同时沿用它，避免来源的注册顺序抢走原优先级。
        if (!legal.remove(original.getFirst())) return original;
        legal.addFirst(original.getFirst());
        var choices = new ArrayList<RecoveryChoices.Choice>();
        for (var candidate : legal) {
            var offer = candidate.offer();
            var cost = offer.cost();
            double extra = (cost.riskBlocks() + cost.shortfallBlocks()) * AcquisitionCost.ticksPerBlock();
            choices.add(new RecoveryChoices.Choice(AcquisitionAttempt.key(candidate.source(), request, context, offer),
                    Math.max(1, cost.expectedTicks()), extra));
        }
        int first = RecoveryChoices.first(attempts, choices, budget);
        return first == 0 ? original : List.of(legal.get(first));
    }
}
