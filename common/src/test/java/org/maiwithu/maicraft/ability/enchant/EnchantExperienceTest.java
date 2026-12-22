// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.enchant;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.experience.ActionExperience;
import org.maiwithu.maicraft.behavior.experience.AttemptCollector;
import org.maiwithu.maicraft.behavior.experience.AttemptEnd;
import org.maiwithu.maicraft.behavior.experience.ExperienceMode;
import org.maiwithu.maicraft.behavior.experience.ExperienceModel;

/** 附魔台工作经历：慢台同批后排，冷启动与观察档保持原扫描顺序。 */
class EnchantExperienceTest {
    private static final String DIM = "minecraft:overworld";
    private static final BlockPos NEAR = new BlockPos(2, 64, 0);
    private static final BlockPos FAR = new BlockPos(10, 64, 0);

    @Test
    void 同批台按确认界面耗时重排_冷启动与观察档保持原序() {
        var history = new ActionExperience(() -> 1000, () -> {}, new ExperienceModel());
        var experience = new EnchantExperience(new AttemptCollector(history, attempt -> {}, () -> 1000,
                ExperienceMode.APPLY));
        assertEquals(List.of(NEAR, FAR), experience.order(List.of(NEAR, FAR), "minecraft:diamond_pickaxe", 3,
                DIM, 1000));
        record(experience, NEAR, 80);
        record(experience, FAR, 5);
        assertEquals(List.of(FAR, NEAR), experience.order(List.of(NEAR, FAR), "minecraft:diamond_pickaxe", 3,
                DIM, 1000));
        var observed = new EnchantExperience(new AttemptCollector(history, attempt -> {}, () -> 1000,
                ExperienceMode.OBSERVE));
        assertEquals(List.of(NEAR, FAR), observed.order(List.of(NEAR, FAR), "minecraft:diamond_pickaxe", 3,
                DIM, 1000));
    }

    private static void record(EnchantExperience experience, BlockPos table, int ticks) {
        experience.begin(table, "minecraft:diamond_pickaxe", 3, DIM, 100);
        for (int tick = 0; tick < ticks; tick++) experience.advance(101 + tick);
        experience.finish(AttemptEnd.DONE, "");
    }
}
