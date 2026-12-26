// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.sleep;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.maiwithu.maicraft.ability.sleep.SleepTaskTestDoubles.FakeScanner;
import static org.maiwithu.maicraft.ability.sleep.SleepTaskTestDoubles.Scripted;
import static org.maiwithu.maicraft.ability.sleep.SleepTaskTestDoubles.StubApproaches;
import static org.maiwithu.maicraft.ability.sleep.SleepTaskTestDoubles.StubObtain;
import static org.maiwithu.maicraft.ability.sleep.SleepTaskTestDoubles.StubPlacer;
import static org.maiwithu.maicraft.ability.sleep.SleepTaskTestDoubles.StubUsesBeds;

import java.util.HashSet;
import java.util.List;
import java.util.Optional;

import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.experience.ActionAttempt;
import org.maiwithu.maicraft.behavior.experience.ActionExperience;
import org.maiwithu.maicraft.behavior.experience.AttemptAtom;
import org.maiwithu.maicraft.behavior.experience.AttemptCollector;
import org.maiwithu.maicraft.behavior.experience.AttemptEnd;
import org.maiwithu.maicraft.behavior.experience.CostAmount;
import org.maiwithu.maicraft.behavior.experience.ExperienceMode;
import org.maiwithu.maicraft.behavior.experience.ExperienceModel;
import org.maiwithu.maicraft.behavior.survival.beds.BedCandidate;
import org.maiwithu.maicraft.behavior.survival.beds.BedScanner;
import org.maiwithu.maicraft.behavior.survival.beds.BedTrips;
import org.maiwithu.maicraft.behavior.survival.beds.RestCosts;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.CloseReason;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.kernel.task.TickResult;

/** 夜休任务链上的经验记账：换床先结清旧床再记新床，天亮跳过与睡完收尾不冒充成功。 */
class NightRestExperienceTest {
    private static final BlockPos BED_A = new BlockPos(4, 64, 2);
    private static final BlockPos BED_B = new BlockPos(9, 64, 7);

    /** 每 tick 推进一刻的上下文替身；不提供角色对象，专注任务链与经验记账。 */
    private static final class AdvancingTick implements TickContext {
        private long tick;

        @Override public long gameTick() {
            return tick;
        }

        @Override public PlayerContext player() {
            return null;
        }

        long next() {
            tick++;
            return tick;
        }
    }

    private static NightRestTask nightRest(FakeScanner scanner, StubApproaches approaches, StubUsesBeds usesBeds,
                                           AttemptCollector attempts, BedTrips trips,
                                           NightRestTask.ReadsSleepWindow window) {
        return new NightRestTask(new SleepInput(null, Permissions.DEFAULT), scanner, new StubPlacer(),
                new StubObtain(), approaches, usesBeds, () -> null, Optional::empty,
                (cell, permissions) -> Optional.empty(), place -> Optional.empty(), moment -> false,
                window, new HashSet<>(), new NightRestReports(() -> 1), () -> null, null, trips, attempts);
    }

    @Test
    void 换床先结清旧床尝试再记新床_旧床受阻新床完整睡完各记一笔() {
        var clock = new AdvancingTick();
        long[] now = {0};
        var history = new ActionExperience(() -> now[0], () -> {}, new ExperienceModel());
        var collector = new AttemptCollector(history, attempt -> {}, () -> now[0], ExperienceMode.APPLY);
        FakeScanner scanner = new FakeScanner();
        var first = new BedCandidate(BED_A, false, false, false, 4);
        var second = new BedCandidate(BED_B, false, false, false, 9);
        scanner.offer(new BedScanner.BedScan(List.of(first), true));
        scanner.offer(new BedScanner.BedScan(List.of(first, second), true));
        StubApproaches approaches = new StubApproaches();
        StubUsesBeds usesBeds = new StubUsesBeds();
        usesBeds.offer(new Scripted(ActionStatus.failed(
                Problem.of(Problem.Kind.REFUSED_BY_GAME, "这张床已被占用", null))));
        // 两张床都点过之后才天亮，模拟这一夜睡成后醒来；否则任务会按"夜里被叫醒"回床再睡。
        NightRestTask rest = nightRest(scanner, approaches, usesBeds, collector, new BedTrips(),
                moment -> usesBeds.clicked.size() < 2);
        TaskResult result = runWithClock(rest, clock, now, 300);
        assertEquals(TaskResult.Status.DONE, result.status(), result.summary());
        List<ActionAttempt> rows = history.snapshot();
        assertEquals(2, rows.size(), "旧床与新床各一笔，不把新床成功记到旧床名下");
        ActionAttempt oldBed = rows.stream().filter(row -> row.key().area().endsWith(cell(BED_A))).findFirst()
                .orElseThrow();
        ActionAttempt newBed = rows.stream().filter(row -> row.key().area().endsWith(cell(BED_B))).findFirst()
                .orElseThrow();
        assertEquals(AttemptEnd.BLOCKED, oldBed.end());
        assertEquals("switched_bed", oldBed.failure());
        assertEquals(AttemptEnd.DONE, newBed.end());
        assertEquals(RestCosts.direct(first).roundTripTicks(), oldBed.rawTicks(), 1e-6,
                "旧床原价按当前直线往返给，不是固定 1");
        assertTrue(newBed.completedTick() >= oldBed.completedTick());
    }

    private static TaskResult runWithClock(NightRestTask task, AdvancingTick clock, long[] now, int maxTicks) {
        task.start(clock);
        for (int i = 0; i < maxTicks; i++) {
            clock.next();
            now[0] = clock.gameTick();
            TickResult result = task.tick(clock);
            if (result instanceof TickResult.Finished finished) return finished.result();
        }
        throw new AssertionError("夜休任务没有在限定刻内收场：" + task.describe() + " " + task.currentProgress());
    }

    private static String cell(BlockPos pos) {
        return pos.getX() + "/" + pos.getY() + "/" + pos.getZ();
    }

    @Test
    void 天亮前没睡上收场不算完整成功_仍留下取消记录不进训练() {
        var clock = new AdvancingTick();
        long[] now = {0};
        var history = new ActionExperience(() -> now[0], () -> {}, new ExperienceModel());
        FakeScanner scanner = new FakeScanner();
        scanner.offer(new BedScanner.BedScan(
                List.of(new BedCandidate(BED_A, false, false, false, 4)), true));
        NightRestTask rest = nightRest(scanner, new StubApproaches(), new StubUsesBeds(),
                new AttemptCollector(history, attempt -> {}, () -> now[0], ExperienceMode.APPLY),
                new BedTrips(), moment -> false);
        TaskResult result = runWithClock(rest, clock, now, 20);
        assertEquals(TaskResult.Status.DONE, result.status());
        var row = history.snapshot().getFirst();
        assertEquals(AttemptEnd.CANCELLED, row.end(), "天亮没睡上不能记成完整成功");
        assertEquals("night_completed_externally", row.failure());
        assertEquals(0, history.predictNow(row.key(), row.rawTicks(),
                List.of(new AttemptAtom(1, CostAmount.time(row.rawTicks()), AttemptEnd.DONE))).weight(), 1e-12);
    }

    @Test
    void 睡成了但收尾没做完记受阻_不把半趟算成完整往返() {
        var clock = new AdvancingTick();
        long[] now = {0};
        var history = new ActionExperience(() -> now[0], () -> {}, new ExperienceModel());
        FakeScanner scanner = new FakeScanner();
        scanner.offer(new BedScanner.BedScan(
                List.of(new BedCandidate(BED_A, false, false, false, 4)), true));
        var collector = new AttemptCollector(history, attempt -> {}, () -> now[0], ExperienceMode.APPLY);
        NightRestTask rest = nightRest(scanner, new StubApproaches(), new StubUsesBeds(), collector,
                new BedTrips(), moment -> true);
        rest.start(clock);
        // 走到床边并躺下，此时整趟尝试还开着。
        for (int i = 0; i < 6; i++) {
            clock.next();
            now[0] = clock.gameTick();
            rest.tick(clock);
        }
        assertEquals(0, history.size());
        rest.onSettled(TaskResult.builder(TaskResult.Status.PARTIAL, "醒来后收尾没做完").build(),
                CloseReason.FINISHED);
        var row = history.snapshot().getFirst();
        assertEquals(AttemptEnd.BLOCKED, row.end(), "睡成但没回到现场不是完整往返");
    }
}
