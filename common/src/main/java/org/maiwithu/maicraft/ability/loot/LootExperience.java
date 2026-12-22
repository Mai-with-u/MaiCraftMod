// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.loot;

import java.util.List;

import org.maiwithu.maicraft.behavior.acquire.spi.AcquisitionCost;
import org.maiwithu.maicraft.behavior.experience.AttemptAtom;
import org.maiwithu.maicraft.behavior.experience.AttemptCollector;
import org.maiwithu.maicraft.behavior.experience.AttemptEnd;
import org.maiwithu.maicraft.behavior.experience.AttemptKey;
import org.maiwithu.maicraft.behavior.experience.AttemptRun;
import org.maiwithu.maicraft.behavior.experience.CostAmount;
import org.maiwithu.maicraft.behavior.experience.CostPart;
import org.maiwithu.maicraft.behavior.experience.CostView;
import org.maiwithu.maicraft.behavior.experience.ExperienceScore;
import org.maiwithu.maicraft.behavior.experience.ResourcePrices;
import org.maiwithu.maicraft.behavior.experience.ShadowRanking;
import org.maiwithu.maicraft.behavior.inventory.containers.LootContainerChooser;

/** 搜刮容器的历史观测：按真实开箱动作记成功、失败与取消，同价值档内按预计耗时重排。 */
final class LootExperience {
    private final AttemptCollector attempts;
    private final AttemptRun run;

    LootExperience(AttemptCollector attempts) {
        this.attempts = attempts;
        this.run = new AttemptRun(attempts);
    }

    long now() {
        return attempts.history().now();
    }

    double preference(LootContainerChooser.Entry entry, long asOf) {
        double raw = raw(entry);
        return ExperienceScore.timePreference(attempts, key(entry), raw, asOf);
    }

    void advance(LootContainerChooser.Entry entry, long gameTick) {
        if (!run.active()) {
            run.begin(key(entry), raw(entry), gameTick);
            run.markUnobserved(CostPart.HP, CostPart.HUNGER, CostPart.WEAR, CostPart.ITEMS);
        }
        run.advance(gameTick);
    }

    void finish(long gameTick, AttemptEnd end, String why) {
        run.finish(gameTick, end, why);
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
