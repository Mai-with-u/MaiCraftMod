// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.sleep;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;

import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.experience.ActionExperience;
import org.maiwithu.maicraft.behavior.experience.AttemptCollector;
import org.maiwithu.maicraft.behavior.experience.AttemptEnd;
import org.maiwithu.maicraft.behavior.experience.ExperienceMode;
import org.maiwithu.maicraft.behavior.experience.ExperienceModel;
import org.maiwithu.maicraft.behavior.survival.beds.BedCandidate;
import org.maiwithu.maicraft.behavior.survival.beds.BedChooser;

/** 夜休往返历史：睡得慢的床在同核对档内后退，冷启动与观察档保持原距离顺序。 */
class RestExperienceTest {
    private static final String DIM = "minecraft:overworld";
    private static final BedCandidate NEAR = new BedCandidate(new BlockPos(2, 64, 0), false, false, false, 5);
    private static final BedCandidate FAR = new BedCandidate(new BlockPos(10, 64, 0), false, false, false, 20);

    @Test
    void 同核对档内慢床被快床换到后面_冷启动保持原距离() {
        var history = new ActionExperience(() -> 1000, () -> {}, new ExperienceModel());
        var rest = new RestExperience(new AttemptCollector(history, attempt -> {}, () -> 1000,
                ExperienceMode.APPLY));
        for (int i = 0; i < 3; i++) {
            rest.begin(NEAR, DIM, 100);
            for (int tick = 0; tick < 200; tick++) rest.advance(101 + tick);
            rest.finishNow(AttemptEnd.DONE, "");
            rest.begin(FAR, DIM, 100);
            for (int tick = 0; tick < 10; tick++) rest.advance(101 + tick);
            rest.finishNow(AttemptEnd.DONE, "");
        }
        assertEquals(6, history.size());
        assertTrue(rest.preference(NEAR, DIM, 1000) > rest.preference(FAR, DIM, 1000));
        var learned = BedChooser.choose(List.of(NEAR, FAR), Set.of(), null, 100,
                bed -> rest.preference(bed, DIM, 1000));
        assertEquals(FAR, learned.orElseThrow());
        var cold = BedChooser.choose(List.of(NEAR, FAR), Set.of(), null, 100,
                bed -> Double.NaN);
        assertEquals(NEAR, cold.orElseThrow());
        var observedHistory = new ActionExperience(() -> 1000, () -> {}, new ExperienceModel());
        var frozen = new RestExperience(new AttemptCollector(observedHistory, attempt -> {}, () -> 1000,
                ExperienceMode.OBSERVE));
        assertTrue(Double.isNaN(frozen.preference(NEAR, DIM, 1000)));
        assertEquals(0, observedHistory.size());
    }
}
