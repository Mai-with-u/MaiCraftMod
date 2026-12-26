// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.enchant;

import java.util.Comparator;
import java.util.List;

import net.minecraft.core.BlockPos;

import org.maiwithu.maicraft.behavior.experience.AttemptCollector;
import org.maiwithu.maicraft.behavior.experience.AttemptEnd;
import org.maiwithu.maicraft.behavior.experience.AttemptKey;
import org.maiwithu.maicraft.behavior.experience.AttemptRun;
import org.maiwithu.maicraft.behavior.experience.CostPart;
import org.maiwithu.maicraft.behavior.experience.ExperienceScore;

/** 附魔台界面工作的经历：只计界面里真实推进的刻，按台子与目标物品同批重排候选台。 */
final class EnchantExperience {
    private final AttemptCollector attempts;
    private final AttemptRun run;

    EnchantExperience(AttemptCollector attempts) {
        this.attempts = attempts;
        this.run = new AttemptRun(attempts);
    }

    List<BlockPos> order(List<BlockPos> hits, String item, int tier, String dimension, long asOf) {
        if (!attempts.mode().applies() || asOf < 0 || attempts.history().size() == 0 || hits.size() < 2) return hits;
        Comparator<BlockPos> byScore = Comparator.comparingDouble(pos -> score(pos, item, tier, dimension, asOf));
        if (hits.stream().anyMatch(pos -> Double.isNaN(score(pos, item, tier, dimension, asOf)))) return hits;
        return hits.stream().sorted(byScore).toList();
    }

    /** 当前世界运行刻；附魔台排序按它看经历年龄，不把任务调度刻当存档时间。 */
    long now() {
        return attempts.now();
    }

    void begin(BlockPos table, String item, int tier, String dimension, long gameTick) {
        if (table == null) return;
        run.begin(key(table, item, tier, dimension), tier, gameTick);
        run.markUnobserved(CostPart.HP, CostPart.HUNGER, CostPart.WEAR, CostPart.ITEMS);
    }

    boolean active() {
        return run.active();
    }

    void advance(long gameTick) {
        run.advance(gameTick);
    }

    void finish(AttemptEnd end, String why) {
        run.finishNow(end, why);
    }

    private double score(BlockPos table, String item, int tier, String dimension, long asOf) {
        return ExperienceScore.timePreference(attempts, key(table, item, tier, dimension), tier, asOf);
    }

    private static AttemptKey key(BlockPos table, String item, int tier, String dimension) {
        String area = table.getX() + "/" + table.getY() + "/" + table.getZ();
        return new AttemptKey(dimension == null || dimension.isBlank() ? "unknown" : dimension,
                "enchant/" + tier, "menu_work", item == null ? "" : item, area);
    }
}
