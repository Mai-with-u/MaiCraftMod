// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.sleep;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

import net.minecraft.core.BlockPos;

import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.survival.beds.BedCandidate;
import org.maiwithu.maicraft.behavior.survival.beds.BedScanner;
import org.maiwithu.maicraft.game.world.RespawnPoint;
import org.maiwithu.maicraft.kernel.ability.GoalEstimate;
import org.maiwithu.maicraft.kernel.goal.Goal;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.param.ParamValues;

import static org.maiwithu.maicraft.ability.sleep.SleepTaskTestDoubles.FakeScanner;
import static org.maiwithu.maicraft.ability.sleep.SleepTaskTestDoubles.StubApproaches;
import static org.maiwithu.maicraft.ability.sleep.SleepTaskTestDoubles.StubObtain;
import static org.maiwithu.maicraft.ability.sleep.SleepTaskTestDoubles.StubPlacer;
import static org.maiwithu.maicraft.ability.sleep.SleepTaskTestDoubles.StubUsesBeds;
import static org.maiwithu.maicraft.ability.sleep.SleepTaskTestDoubles.nightRest;
import static org.maiwithu.maicraft.ability.sleep.SleepTaskTestDoubles.runTicks;

/**
 * 夜休选床与估算同源：已知的床与随身床之间按「睡醒回到站位」的总耗时取更快的，
 * 重生点冲突不折秒数——快也不换，就地放床留给明确意图。
 */
class NightRestBedChoiceTest {

    private static final BlockPos BED = new BlockPos(30, 64, 0);
    private static final Goal SLEEP = Goal.of("maicraft:sleep", null, ParamValues.EMPTY);

    private static Supplier<RespawnPoint.Reading> respawn(RespawnPoint.Source source) {
        return () -> new RespawnPoint.Reading(RespawnPoint.Status.READ,
                new RespawnPoint.Spot(-500, 64, -500, "minecraft:overworld", source));
    }

    private static GoalEstimate noBed() {
        return new GoalEstimate(GoalEstimate.Effort.BLOCKED, "maicraft:sleep", "附近没羊", null, null,
                List.of(), false);
    }

    @Test
    void 三十格外的床且重生点没绑过_夜休就地放随身床_估算给出同一条路() {
        // 分界：放床按失手重放一次算约 10 秒，走 30 格再走回约 14 秒，随身床严格更快才换。
        FakeScanner scanner = new FakeScanner();
        scanner.offer(new BedScanner.BedScan(
                List.of(new BedCandidate(BED, false, false, false, 30)), true));
        StubPlacer placer = new StubPlacer();
        BlockPos placedHead = new BlockPos(1, 64, 1);
        placer.offer(placedHead);
        StubApproaches approaches = new StubApproaches();
        StubUsesBeds usesBeds = new StubUsesBeds();
        Supplier<RespawnPoint.Reading> worldSpawn = respawn(RespawnPoint.Source.WORLD_SPAWN);
        NightRestTask rest = nightRest(scanner, placer, new StubObtain(), approaches, usesBeds,
                () -> Optional.of("minecraft:white_bed"), moment -> true, worldSpawn);
        assertNull(runTicks(rest, 20), "睡着了就在床上等天亮");
        assertEquals(List.of(placedHead), usesBeds.clicked, "就地放随身床睡");
        assertFalse(approaches.targets.contains(BED), "三十格外的床不去，走近的是刚放下的床");
        // 同一现场估算给出同一条路：effort ready，how 写两条代价与取舍。
        GoalEstimate estimate = SleepModule.estimateSleep(SLEEP,
                new BedScanner.BedScan(List.of(new BedCandidate(BED, false, false, false, 30)), true),
                Optional.of("minecraft:white_bed"), null, NightRestBedChoiceTest::noBed,
                WorldPosition.here(0, 64, 0), null, 0, worldSpawn.get());
        assertEquals(GoalEstimate.Effort.READY, estimate.effort());
        assertTrue(estimate.how().contains("就地放更快"), estimate.how());
        assertTrue(estimate.how().contains("约 10 秒"), estimate.how());
        assertTrue(estimate.how().contains("约 14 秒"), estimate.how());
    }

    @Test
    void 重生点绑在别处时_就地放床更快也不换_照旧走去已知的床() {
        // 重生点冲突不折秒数：就地放床会把绑着的重生点改丢时，快也不换；这笔账记进试过的办法。
        FakeScanner scanner = new FakeScanner();
        scanner.offer(new BedScanner.BedScan(
                List.of(new BedCandidate(BED, false, false, false, 30)), true));
        StubPlacer placer = new StubPlacer();
        placer.offer(new BlockPos(1, 64, 1));
        StubApproaches approaches = new StubApproaches();
        StubUsesBeds usesBeds = new StubUsesBeds();
        NightRestTask rest = nightRest(scanner, placer, new StubObtain(), approaches, usesBeds,
                () -> Optional.of("minecraft:white_bed"), moment -> true, respawn(RespawnPoint.Source.BED));
        assertNull(runTicks(rest, 20), "睡下了就在床上等天亮");
        assertEquals(List.of(BED), usesBeds.clicked, "走去已知的床");
        assertTrue(approaches.targets.contains(BED), "夜休出发去那张床");
        // 同一现场估算同样保持走去睡，并写明换床需要明确意图。
        GoalEstimate estimate = SleepModule.estimateSleep(SLEEP,
                new BedScanner.BedScan(List.of(new BedCandidate(BED, false, false, false, 30)), true),
                Optional.of("minecraft:white_bed"), null, NightRestBedChoiceTest::noBed,
                WorldPosition.here(0, 64, 0), null, 0, respawn(RespawnPoint.Source.BED).get());
        assertEquals(GoalEstimate.Effort.NEARBY, estimate.effort());
        assertTrue(estimate.how().contains("需要明确意图"), estimate.how());
    }

    @Test
    void 五格内的床照旧走过去睡() {
        FakeScanner scanner = new FakeScanner();
        scanner.offer(new BedScanner.BedScan(
                List.of(new BedCandidate(new BlockPos(5, 64, 0), false, false, false, 5)), true));
        StubPlacer placer = new StubPlacer();
        placer.offer(new BlockPos(1, 64, 1));
        StubApproaches approaches = new StubApproaches();
        StubUsesBeds usesBeds = new StubUsesBeds();
        NightRestTask rest = nightRest(scanner, placer, new StubObtain(), approaches, usesBeds,
                () -> Optional.of("minecraft:white_bed"), moment -> true, respawn(RespawnPoint.Source.WORLD_SPAWN));
        assertNull(runTicks(rest, 20), "睡下了就在床上等天亮");
        assertEquals(List.of(new BlockPos(5, 64, 0)), usesBeds.clicked, "近床走过去睡，不放随身床");
        assertTrue(approaches.targets.contains(new BlockPos(5, 64, 0)));
    }
}
