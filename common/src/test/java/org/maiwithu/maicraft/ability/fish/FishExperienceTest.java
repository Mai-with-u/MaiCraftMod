// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.fish;

import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.experience.ActionExperience;
import org.maiwithu.maicraft.behavior.experience.AttemptCollector;
import org.maiwithu.maicraft.behavior.experience.AttemptEnd;
import org.maiwithu.maicraft.behavior.experience.ExperienceMode;
import org.maiwithu.maicraft.behavior.experience.ExperienceModel;

/** 钓鱼经历：慢钓位评分更高，冷启动与观察档不给评分。 */
class FishExperienceTest {
    private static final String DIM = "minecraft:overworld";
    private static final BlockPos SLOW = new BlockPos(2, 64, 0);
    private static final BlockPos FAST = new BlockPos(10, 64, 0);

    @Test
    void 慢钓位评分更高_冷启动与观察档保留无评分() {
        var history = new ActionExperience(() -> 1000, () -> {}, new ExperienceModel());
        var experience = new FishExperience(new AttemptCollector(history, attempt -> {}, () -> 1000,
                ExperienceMode.APPLY));
        assertTrue(Double.isNaN(experience.preference(SLOW, DIM, 1000)));
        record(experience, SLOW, 80);
        record(experience, FAST, 5);
        assertTrue(experience.preference(SLOW, DIM, 1000) > experience.preference(FAST, DIM, 1000));
        var observed = new FishExperience(new AttemptCollector(history, attempt -> {}, () -> 1000,
                ExperienceMode.OBSERVE));
        assertTrue(Double.isNaN(observed.preference(SLOW, DIM, 1000)));
    }

    private static void record(FishExperience experience, BlockPos stance, int ticks) {
        experience.begin(stance, DIM, 100);
        for (int tick = 0; tick < ticks; tick++) experience.advance(101 + tick);
        experience.finish(AttemptEnd.DONE, "");
    }
}
