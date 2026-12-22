// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.engine;

import java.util.Map;
import java.util.Objects;

import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemSource;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceContext;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceQuote;
import org.maiwithu.maicraft.behavior.experience.AttemptCollector;
import org.maiwithu.maicraft.behavior.experience.AttemptEnd;
import org.maiwithu.maicraft.behavior.experience.AttemptTracker;
import org.maiwithu.maicraft.behavior.experience.CostAmount;
import org.maiwithu.maicraft.behavior.experience.CostPart;
import org.maiwithu.maicraft.kernel.result.Problem;

/**
 * 一次拿东西来源动作的扩展观测：真实推进才计时，独占与包含分开累计，
 * 换路后另开一笔；成功、部分到手、确认失败、留炉继续和取消分别结算，且只交出一份记录。
 */
final class AcquisitionObservation {
    private final AttemptCollector attempts;
    private AttemptTracker tracker;
    private ItemRequest request;
    private long lastTick = -1;
    private int includedTicks;
    private int exclusiveTicks;

    AcquisitionObservation(AttemptCollector attempts) {
        this.attempts = Objects.requireNonNull(attempts);
    }

    void begin(ItemSource source, ItemRequest request, SourceContext context, SourceQuote.Offer offer,
               long gameTick, AcquisitionObservation parent) {
        this.request = request;
        includedTicks = 0;
        exclusiveTicks = 0;
        lastTick = -1;
        tracker = attempts.begin(parent == null ? "" : parent.currentId(),
                parent == null ? "" : parent.currentChainId(),
                AcquisitionAttempt.key(source, request, context, offer),
                offer.cost().expectedTicks(), gameTick);
        if (tracker.active()) tracker.unknown(CostPart.HP, CostPart.HUNGER, CostPart.WEAR, CostPart.ITEMS);
    }

    void advance(long gameTick, boolean exclusive) {
        lastTick = gameTick;
        includedTicks++;
        if (exclusive) exclusiveTicks++;
        if (tracker != null) tracker.advance(gameTick, exclusive);
    }

    String currentId() {
        return tracker == null ? "" : tracker.id();
    }

    String currentChainId() {
        return tracker == null ? "" : tracker.chainId();
    }

    void done(long gameTick, int carried, int carriedAtStart, long target, boolean emptyUnknown) {
        boolean gained = carried > carriedAtStart;
        AttemptEnd outcome = gained ? AttemptEnd.DONE : emptyUnknown ? AttemptEnd.EMPTY : AttemptEnd.BLOCKED;
        finish(gameTick, carried, target, outcome, gained ? "" : "no_gain",
                gained ? exclusiveTicks : includedTicks);
    }

    void failed(long gameTick, int carried, int carriedAtStart, long target, boolean emptyUnknown,
                Problem.Kind kind) {
        String failure = emptyUnknown && kind == Problem.Kind.NOT_FOUND ? "empty_chest" : kind.name();
        finish(gameTick, carried, target, emptyUnknown ? AttemptEnd.EMPTY : AttemptEnd.BLOCKED,
                failure, includedTicks);
    }

    void leftCooking(int carried, long target) {
        finish(lastTick, carried, target, AttemptEnd.UNKNOWN, "left_cooking", includedTicks);
    }

    void cancelled(int carried, long target) {
        finish(lastTick, carried, target, AttemptEnd.CANCELLED, "cancelled", includedTicks);
    }

    private void finish(long gameTick, int carried, long target, AttemptEnd outcome, String failure,
                        int costTicks) {
        if (tracker == null) return;
        int missing = (int) Math.max(0, target - carried);
        if (missing > 0) tracker.remaining(Map.of(request.wanted().specifier(), (double) missing));
        tracker.finish(Math.max(gameTick, 0), CostAmount.time(Math.max(0, costTicks)), outcome, failure);
        tracker = null;
    }
}
