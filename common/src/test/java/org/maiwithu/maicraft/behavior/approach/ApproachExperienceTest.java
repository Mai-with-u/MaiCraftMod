// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.approach;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.experience.ActionExperience;
import org.maiwithu.maicraft.behavior.experience.AttemptAtom;
import org.maiwithu.maicraft.behavior.experience.AttemptCollector;
import org.maiwithu.maicraft.behavior.experience.AttemptEnd;
import org.maiwithu.maicraft.behavior.experience.CostAmount;
import org.maiwithu.maicraft.behavior.experience.ExperienceMode;
import org.maiwithu.maicraft.behavior.experience.ExperienceModel;

/** 靠近站位的历史观测：站位经验只在同安全档内重排，并记录真实经过的走位尝试。 */
class ApproachExperienceTest {
    private static final String DIM = "minecraft:overworld";
    private final StubWorld world = new StubWorld();
    private final StubWalkCost walking = new StubWalkCost();
    private final StubGuarded guarded = new StubGuarded();
    private final ApproachTarget target = ApproachTarget.ofBlock(new BlockPos(3, 64, 0));

    @Test
    void 同档内慢站位被快站位换到后面_冷启动与观察档保持原序() {
        var legacy = StandSpots.find(target, StandSpotsTestDoubles.REACH, world, walking, guarded);
        assertTrue(legacy.spots().size() >= 2);
        StandSpot slow = legacy.spots().get(0);
        StandSpot fast = legacy.spots().get(1);
        var history = new ActionExperience(() -> 2000, () -> {}, new ExperienceModel());
        var attempts = new AttemptCollector(history, attempt -> {}, () -> 2000, ExperienceMode.APPLY);
        var experience = new ApproachExperience(attempts);
        for (int i = 0; i < 3; i++) {
            experience.begin(target, slow, DIM, 100);
            for (int tick = 0; tick < 200; tick++) experience.advance(101 + tick);
            experience.finish(301, AttemptEnd.DONE, "");
            experience.begin(target, fast, DIM, 100);
            for (int tick = 0; tick < 10; tick++) experience.advance(101 + tick);
            experience.finish(111, AttemptEnd.DONE, "");
        }
        assertEquals(6, history.size());
        assertTrue(experience.preference(target, slow, DIM, 2000)
                > experience.preference(target, fast, DIM, 2000));
        var learned = StandSpots.find(target, StandSpotsTestDoubles.REACH, world, walking, guarded,
                spot -> experience.preference(target, spot, DIM, 2000));
        assertTrue(learned.spots().indexOf(fast) < learned.spots().indexOf(slow));
        assertEquals(legacy.spots().getFirst(), StandSpots.find(target, StandSpotsTestDoubles.REACH, world,
                walking, guarded, spot -> Double.NaN).spots().getFirst());

        var observed = new ActionExperience(() -> 2000, () -> {}, new ExperienceModel());
        var frozen = new ApproachExperience(new AttemptCollector(observed, attempt -> {}, () -> 2000,
                ExperienceMode.OBSERVE));
        assertEquals(Double.NaN, frozen.preference(target, slow, DIM, 2000), 0);
        assertFalse(frozen.preference(target, fast, DIM, 2000) > 0);
        assertEquals(0, observed.size());
    }

    @Test
    void 失败和取消分别留档不把未确认当作达成() {
        var history = new ActionExperience(() -> 1000, () -> {}, new ExperienceModel());
        var experience = new ApproachExperience(new AttemptCollector(history, attempt -> {}, () -> 1000,
                ExperienceMode.APPLY));
        experience.begin(target, new StandSpot(new BlockPos(2, 64, 0), 2), DIM, 100);
        experience.advance(101);
        experience.finish(102, AttemptEnd.BLOCKED, "够不着");
        experience.begin(target, new StandSpot(new BlockPos(3, 64, 1), 2), DIM, 100);
        experience.advance(101);
        experience.cancelled();
        var ends = history.snapshot().stream().map(attempt -> attempt.end()).toList();
        assertEquals(2, ends.size());
        assertTrue(ends.containsAll(List.of(AttemptEnd.BLOCKED, AttemptEnd.CANCELLED)));
        double failure = history.predictIncludingNow(ApproachExperience.key(target, new StandSpot(new BlockPos(2, 64, 0), 2),
                DIM), ApproachExperience.raw(new StandSpot(new BlockPos(2, 64, 0), 2)),
                List.of(new AttemptAtom(1, CostAmount.time(1), AttemptEnd.DONE)), 1000).failure();
        assertTrue(failure > 0 && failure < 1, "失败证据要进入未达成概率：" + failure);
    }
}
