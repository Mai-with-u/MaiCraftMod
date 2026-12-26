// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.fish;

import net.minecraft.core.BlockPos;

import org.maiwithu.maicraft.behavior.experience.AttemptCollector;
import org.maiwithu.maicraft.behavior.experience.AttemptEnd;
import org.maiwithu.maicraft.behavior.experience.AttemptKey;
import org.maiwithu.maicraft.behavior.experience.AttemptRun;
import org.maiwithu.maicraft.behavior.experience.CostPart;
import org.maiwithu.maicraft.behavior.experience.ExperienceScore;

/** 钓鱼经历：只计从抛竿确认到收获结算的真实推进刻，按站位与落点选择同批钓位。 */
final class FishExperience {
    private final AttemptCollector attempts;
    private final AttemptRun run;

    FishExperience(AttemptCollector attempts) {
        this.attempts = attempts;
        this.run = new AttemptRun(attempts);
    }

    double preference(BlockPos stance, String dimension, long asOf) {
        return ExperienceScore.timePreference(attempts, key(stance, dimension), 1, asOf);
    }

    /** 当前世界运行刻；钓位排序按它看经历年龄，不把任务调度刻当存档时间。 */
    long now() {
        return attempts.now();
    }

    void begin(BlockPos stance, String dimension, long gameTick) {
        if (stance == null) return;
        run.begin(key(stance, dimension), 1, gameTick);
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

    private static AttemptKey key(BlockPos stance, String dimension) {
        String area = stance.getX() + "/" + stance.getY() + "/" + stance.getZ();
        return new AttemptKey(dimension == null || dimension.isBlank() ? "unknown" : dimension,
                "fish", "cast", "rod", area);
    }
}
