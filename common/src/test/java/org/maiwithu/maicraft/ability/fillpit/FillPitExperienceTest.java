// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.fillpit;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.experience.ActionExperience;
import org.maiwithu.maicraft.behavior.experience.AttemptCollector;
import org.maiwithu.maicraft.behavior.experience.AttemptEnd;
import org.maiwithu.maicraft.behavior.experience.ExperienceMode;
import org.maiwithu.maicraft.behavior.experience.ExperienceModel;
import org.maiwithu.maicraft.behavior.perception.CampPits;

/** 填坑经历：慢坑在同批候选中后排，冷启动与观察档保持原扫描顺序。 */
class FillPitExperienceTest {
    private static final String DIM = "minecraft:overworld";
    private static final CampPits.Pit NEAR = new CampPits.Pit(new BlockPos(0, 62, 0), 64, 2, 1,
            List.of(new BlockPos(0, 62, 0)));
    private static final CampPits.Pit FAR = new CampPits.Pit(new BlockPos(8, 62, 0), 64, 2, 1,
            List.of(new BlockPos(8, 62, 0)));

    @Test
    void 同批坑按确认填坑耗时重排_冷启动与观察档保持原序() {
        var history = new ActionExperience(() -> 1000, () -> {}, new ExperienceModel());
        var experience = new FillPitExperience(new AttemptCollector(history, attempt -> {}, () -> 1000,
                ExperienceMode.APPLY));
        assertEquals(List.of(NEAR, FAR), experience.order(List.of(NEAR, FAR), DIM, 1000));
        record(experience, NEAR, 80);
        record(experience, FAR, 5);
        assertTrueScoreOrder(experience);
        assertEquals(List.of(NEAR, FAR), new FillPitExperience(new AttemptCollector(history, attempt -> {},
                () -> 1000, ExperienceMode.OBSERVE)).order(List.of(NEAR, FAR), DIM, 1000));
    }

    private static void assertTrueScoreOrder(FillPitExperience experience) {
        assertEquals(List.of(FAR, NEAR), experience.order(List.of(NEAR, FAR), DIM, 1000));
    }

    private static void record(FillPitExperience experience, CampPits.Pit pit, int ticks) {
        experience.begin(pit, DIM, 100);
        for (int tick = 0; tick < ticks; tick++) experience.advance(101 + tick);
        experience.finish(AttemptEnd.DONE, "");
    }
}
