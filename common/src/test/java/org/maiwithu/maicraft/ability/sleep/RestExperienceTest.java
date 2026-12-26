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
import org.maiwithu.maicraft.behavior.survival.beds.RestCosts;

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

    private static RestExperience rest(ActionExperience history, long now) {
        return new RestExperience(new AttemptCollector(history, attempt -> {}, () -> now,
                ExperienceMode.APPLY));
    }

    private static void record(RestExperience rest, BedCandidate bed, int ticks, AttemptEnd end, String why) {
        rest.begin(bed, DIM, 100);
        for (int tick = 0; tick < ticks; tick++) rest.advance(101 + tick);
        rest.finishNow(end, why);
    }

    @Test
    void 稳定走完的近床胜过很快受阻的远床_年龄衰减后也不反转() {
        var near = new BedCandidate(new BlockPos(2, 64, 0), false, false, false, 2);
        var far = new BedCandidate(new BlockPos(30, 64, 0), false, false, false, 30);
        long now = 600;
        var history = new ActionExperience(() -> now, () -> {}, new ExperienceModel());
        var rest = rest(history, now);
        for (int i = 0; i < 10; i++) {
            record(rest, near, 20, AttemptEnd.DONE, "");
            record(rest, far, 1, AttemptEnd.BLOCKED, "unreachable");
        }
        for (long query : new long[] {now, now + 24_000, now + 500_000}) {
            assertTrue(rest.preference(near, DIM, query) < rest.preference(far, DIM, query),
                    "远床受阻花的刻少，但还要再去一次，不能因此胜出：查询刻 " + query);
            assertEquals(near, BedChooser.choose(List.of(near, far), Set.of(), null, 32,
                    bed -> rest.preference(bed, DIM, query)).orElseThrow());
        }
    }

    @Test
    void 确实快捷又可靠的远床仍能胜过慢近床() {
        var near = new BedCandidate(new BlockPos(2, 64, 0), false, false, false, 2);
        var far = new BedCandidate(new BlockPos(30, 64, 0), false, false, false, 30);
        long now = 600;
        var history = new ActionExperience(() -> now, () -> {}, new ExperienceModel());
        var rest = rest(history, now);
        for (int i = 0; i < 10; i++) {
            record(rest, near, 200, AttemptEnd.DONE, "");
            record(rest, far, 10, AttemptEnd.DONE, "");
        }
        assertTrue(rest.preference(near, DIM, now) > rest.preference(far, DIM, now));
        assertEquals(far, BedChooser.choose(List.of(near, far), Set.of(), null, 32,
                bed -> rest.preference(bed, DIM, now)).orElseThrow());
    }

    @Test
    void 完整往返原价按当前起点与路况给_换原价会按比例缩放成功耗时并留档() {
        long[] now = {5000};
        var history = new ActionExperience(() -> now[0], () -> {}, new ExperienceModel());
        var rest = new RestExperience(new AttemptCollector(history, attempt -> {}, () -> now[0],
                ExperienceMode.APPLY));
        var bed = new BedCandidate(new BlockPos(10, 64, 0), false, false, false, 10);
        for (int i = 0; i < 3; i++) {
            rest.begin(bed, DIM, 100, new RestCosts(200, true));
            for (int tick = 0; tick < 100; tick++) rest.advance(101 + tick);
            now[0] += 10;
            rest.finishNow(AttemptEnd.DONE, "");
        }
        assertEquals(200.0, history.snapshot().getFirst().rawTicks(), 1e-9);
        long query = now[0] + 10;
        double nearStart = rest.preference(bed, DIM, query, new RestCosts(200, true));
        double fartherStart = rest.preference(bed, DIM, query, new RestCosts(400, true));
        assertTrue(nearStart < fartherStart, "出发点更远时同一段实绩不能还算成原来那么快");
        rest.begin(bed, DIM, 100);
        for (int tick = 0; tick < 3; tick++) rest.advance(101 + tick);
        now[0] += 10;
        rest.finishNow(AttemptEnd.DONE, "");
        assertEquals(RestCosts.direct(bed).roundTripTicks(), history.snapshot().getLast().rawTicks(), 1e-9,
                "未给路况实绩时按当前直线往返定价");
    }
}
