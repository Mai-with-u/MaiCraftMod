// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.loot;

import java.util.List;

import org.maiwithu.maicraft.behavior.acquire.spi.AcquisitionCost;
import org.maiwithu.maicraft.behavior.experience.AttemptAtom;
import org.maiwithu.maicraft.behavior.experience.AttemptCollector;
import org.maiwithu.maicraft.behavior.experience.AttemptEnd;
import org.maiwithu.maicraft.behavior.experience.AttemptKey;
import org.maiwithu.maicraft.behavior.experience.AttemptTracker;
import org.maiwithu.maicraft.behavior.experience.CostAmount;
import org.maiwithu.maicraft.behavior.experience.CostPart;
import org.maiwithu.maicraft.behavior.experience.CostView;
import org.maiwithu.maicraft.behavior.experience.ResourcePrices;
import org.maiwithu.maicraft.behavior.experience.ShadowRanking;
import org.maiwithu.maicraft.behavior.inventory.containers.LootContainerChooser;

/** 搜刮容器的历史观测：按真实开箱动作记成功、失败与取消，同价值档内按预计耗时重排。 */
final class LootExperience {
    private static final ShadowRanking.Goal GOAL =
            new ShadowRanking.Goal(ResourcePrices.timeOnly(), 0, 0, 0, 0, .9, 0);

    private final AttemptCollector attempts;
    private AttemptTracker tracker;
    private int ticks;
    private long lastTick = -1;

    LootExperience(AttemptCollector attempts) {
        this.attempts = attempts;
    }

    long now() {
        return attempts.history().now();
    }

    double preference(LootContainerChooser.Entry entry, long asOf) {
        if (!attempts.mode().applies() || asOf < 0 || attempts.history().size() == 0) return Double.NaN;
        double raw = raw(entry);
        var prior = List.of(new AttemptAtom(1, CostAmount.time(raw), AttemptEnd.DONE));
        CostView view = attempts.predict(key(entry), raw, prior, asOf);
        return view.weight() <= 0 ? Double.NaN : ShadowRanking.scored(view, GOAL);
    }

    void advance(LootContainerChooser.Entry entry, long gameTick) {
        if (tracker == null) {
            ticks = 0;
            lastTick = gameTick;
            tracker = attempts.begin("", "", key(entry), raw(entry), gameTick);
            if (tracker.active()) tracker.unknown(CostPart.HP, CostPart.HUNGER, CostPart.WEAR, CostPart.ITEMS);
        }
        lastTick = gameTick;
        if (tracker.active()) {
            ticks++;
            tracker.advance(gameTick, true);
        }
    }

    void finish(long gameTick, AttemptEnd end, String why) {
        if (tracker == null) return;
        tracker.finish(Math.max(gameTick, lastTick), CostAmount.time(ticks), end, why == null ? "" : why);
        tracker = null;
    }

    void finishRound(long gameTick, boolean done, String why) {
        finish(gameTick, done ? AttemptEnd.DONE : AttemptEnd.BLOCKED, why);
    }

    static AttemptKey key(LootContainerChooser.Entry entry) {
        var at = entry.container().at();
        String dimension = at == null || at.dimension() == null || at.dimension().isBlank()
                ? "unknown" : at.dimension();
        String area = at == null ? "" : at.x() + "/" + at.y() + "/" + at.z();
        String method = entry.digLidFirst() ? "dig_lid" : "open";
        return new AttemptKey(dimension, "loot", method, "hand", area);
    }

    static double raw(LootContainerChooser.Entry entry) {
        return Math.max(1, entry.container().walkCost() * AcquisitionCost.ticksPerBlock());
    }
}
