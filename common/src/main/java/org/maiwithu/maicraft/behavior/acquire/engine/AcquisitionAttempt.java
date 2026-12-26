// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.engine;

import org.maiwithu.maicraft.behavior.acquire.spi.AcquireVia;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemSource;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceContext;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceQuote;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceQuote.Offer;
import org.maiwithu.maicraft.behavior.experience.ActionCosts;
import org.maiwithu.maicraft.behavior.experience.ActionCosts.Activity;
import org.maiwithu.maicraft.behavior.experience.ActionCosts.Situation;
import org.maiwithu.maicraft.behavior.experience.AttemptKey;
import org.maiwithu.maicraft.game.interaction.DigTool;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;

/** 从实际接下一个来源到清点收获。换路后重新计时，不把下一条路的成功花费也算进白跑。 */
final class AcquisitionAttempt {
    private final Situation situation;
    private final AttemptKey key;
    private final int expected;
    private int elapsed;
    private int own;

    AcquisitionAttempt(ItemSource source, ItemRequest request, SourceContext context, Offer offer) {
        situation = situation(source, request, context, offer);
        key = key(source, request, context, offer);
        expected = offer.cost().expectedTicks();
    }

    AttemptKey key() {
        return key;
    }

    int expectedTicks() {
        return expected;
    }

    int ownTicks() {
        return own;
    }

    int elapsedTicks() {
        return elapsed;
    }

    void advanced(boolean child) {
        elapsed++;
        if (!child) own++;
    }

    void finish(ActionCosts costs, boolean failed, boolean gained, boolean emptyProbe) {
        // 失败但有进货不能算白跑。未知箱子的扑空已经在连续开箱的风险里算过。
        if (failed && gained || emptyProbe) return;
        costs.record(situation, expected, gained ? own : elapsed, !gained);
    }

    static SourceQuote price(ActionCosts costs, ItemSource source, ItemRequest request,
                             SourceContext context, SourceQuote quote) {
        if (quote instanceof Offer offer) return adjusted(costs, source, request, context, offer);
        if (quote instanceof SourceQuote.Offers many) {
            return new SourceQuote.Offers(many.offers().stream()
                    .map(offer -> adjusted(costs, source, request, context, offer)).toList());
        }
        return quote;
    }

    private static Offer adjusted(ActionCosts costs, ItemSource source, ItemRequest request,
                                  SourceContext context, Offer offer) {
        int raw = offer.cost().expectedTicks();
        // 联合窗口用这份报价自己的匹配键（工具、地点、来源做法）查，旧倍率仍按情境查。
        var estimate = costs.forecast(situation(source, request, context, offer), raw,
                key(source, request, context, offer));
        if (estimate.work() == raw && estimate.fallback() == 0) return offer;
        return new Offer(offer.source(), offer.obtainableCount(),
                offer.cost().measured(estimate.work(), estimate.fallback()), offer.risk(),
                offer.hint(), offer.searching(), offer.at(), offer.digging(), offer.visit());
    }

    private static Situation situation(ItemSource source, ItemRequest request, SourceContext context, Offer offer) {
        String method = source.via().name() + (offer.searching() ? "/search" : offer.countUnknown() ? "/probe" : "/known");
        if (offer.digging() != null) method += "/" + offer.digging().blockType();
        if (source.via().equals(AcquireVia.MINE) && context.digTool() != null) {
            method += context.digTool() instanceof DigTool.Item item ? "/" + item.itemId() : "/hand";
        }
        return new Situation(Activity.ACQUIRE, context.characterAt().dimension(), request.wanted().specifier(), method);
    }

    static AttemptKey key(ItemSource source, ItemRequest request, SourceContext context, Offer offer) {
        WorldPosition at = context.characterAt();
        String dimension = at == null || at.dimension() == null || at.dimension().isBlank()
                ? "unknown" : at.dimension();
        String method = source.via().name() + (offer.searching() ? "/search" : offer.countUnknown() ? "/probe" : "/known")
                + (offer.digging() == null ? "" : "/" + offer.digging().blockType());
        String equipment = context.digTool() instanceof DigTool.Item item ? item.itemId()
                : context.digTool() == null ? "none" : "tool";
        String area = offer.at() != null
                ? offer.at().x() + "/" + offer.at().y() + "/" + offer.at().z()
                : at == null ? "" : Math.floorDiv(at.x(), 64) + "/" + Math.floorDiv(at.z(), 64);
        return new AttemptKey(dimension, request.wanted().specifier(), method, equipment, area);
    }
}
