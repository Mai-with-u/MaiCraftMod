// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.sleep;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;

import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;

import org.maiwithu.maicraft.ability.sleep.SleepTaskTestDoubles.FakeScanner;
import org.maiwithu.maicraft.ability.sleep.SleepTaskTestDoubles.Placed;
import org.maiwithu.maicraft.ability.sleep.SleepTaskTestDoubles.Scripted;
import org.maiwithu.maicraft.ability.sleep.SleepTaskTestDoubles.StubApproaches;
import org.maiwithu.maicraft.ability.sleep.SleepTaskTestDoubles.StubObtain;
import org.maiwithu.maicraft.ability.sleep.SleepTaskTestDoubles.StubUsesBeds;
import org.maiwithu.maicraft.behavior.experience.ActionExperience;
import org.maiwithu.maicraft.behavior.experience.AttemptCollector;
import org.maiwithu.maicraft.behavior.experience.AttemptEnd;
import org.maiwithu.maicraft.behavior.experience.AttemptLog;
import org.maiwithu.maicraft.behavior.experience.ExperienceMode;
import org.maiwithu.maicraft.behavior.survival.beds.BedCandidate;
import org.maiwithu.maicraft.behavior.survival.beds.BedScanner.BedScan;
import org.maiwithu.maicraft.behavior.survival.beds.BedTrips;
import org.maiwithu.maicraft.behavior.survival.beds.PlacesBed;
import org.maiwithu.maicraft.behavior.survival.beds.RestCosts;
import org.maiwithu.maicraft.game.world.RespawnPoint;
import org.maiwithu.maicraft.kernel.ability.GoalEstimate;
import org.maiwithu.maicraft.kernel.goal.Goal;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.param.ParamValues;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.kernel.task.TickResult;

/** 连续在同一处干活时，第一夜实际走的路会影响第二夜的选床，等天亮不计路费。 */
class RepeatedNightTest {
    private static final WorldPosition SITE = WorldPosition.here(0, 64, 0);
    private static final BlockPos LOCAL = new BlockPos(1, 64, 0);
    private static final BedCandidate BED = new BedCandidate(new BlockPos(30, 64, 0), false, false, false, 30);
    private static final BedScan SCAN = new BedScan(List.of(BED), true);
    private AttemptCollector observations = AttemptCollector.disabled();
    private boolean recover;
    private BedTrips trips = new BedTrips();
    private final List<BlockPos> slept = new ArrayList<>();

    private static RespawnPoint.Reading spawn(RespawnPoint.Source source) {
        return new RespawnPoint.Reading(RespawnPoint.Status.READ,
                new RespawnPoint.Spot(10, 64, 10, "minecraft:overworld", source));
    }

    private TaskResult rest(int walking, boolean returnFails, RespawnPoint.Source spawn, PlacesBed placer) {
        var scanner = new FakeScanner();
        scanner.offer(SCAN);
        scanner.offer(SCAN);
        var approaches = new StubApproaches();
        var steps = new ActionStatus[walking];
        for (int i = 0; i < walking - 1; i++) steps[i] = ActionStatus.progressed();
        steps[walking - 1] = ActionStatus.done();
        approaches.offer(new Scripted(steps));
        if (returnFails) approaches.offer(new Scripted(ActionStatus.failed(
                Problem.of(Problem.Kind.UNREACHABLE, "回去的路断了"))));
        var uses = new StubUsesBeds();
        var task = new NightRestTask(new SleepInput(null, Permissions.DEFAULT), scanner, placer,
                new StubObtain(), approaches, uses, () -> null, () -> Optional.of("minecraft:white_bed"),
                (cell, permission) -> recover ? Optional.of(new Scripted(ActionStatus.done())) : Optional.empty(),
                name -> Optional.empty(), tick -> false,
                tick -> uses.clicked.isEmpty(), new HashSet<>(), new NightRestReports(() -> 1),
                () -> spawn(spawn), null, trips, observations) {
            @Override protected List<BlockPos> readPlacedBedCells(BlockPos bed, TickContext context) {
                return List.of(bed);
            }
            @Override protected WorldPosition drySpot(TickContext context) { return SITE; }
        };
        long start = slept.size() * 12000L;
        task.start(TickContext.of(start, null));
        for (int i = 1; i < 1000; i++) {
            if (task.tick(TickContext.of(start + i, null)) instanceof TickResult.Finished done) {
                slept.addAll(uses.clicked);
                return done.result();
            }
        }
        throw new AssertionError("一夜没收尾");
    }

    @Test
    void 连续估算到睡觉这步时前面经过的时间只算一次() {
        // 离线步骤刻已包含前面备料的一天，不能把同一天再从绕路经验里扣掉。
        assertEquals(24100, SleepModule.arrivalTick(-1, 24100, 24000));
        // 服务端刚重启只跑了百刻，存档本身已运行十天。推演抵达时，经验又老了一天。
        assertEquals(264000, SleepModule.arrivalTick(240000, 24100, 24000));
    }

    @Test
    void 上晚绕路睡成再回工地_次晚有随身床才改选_旧绑定不拿时间抵() {
        PlacesBed place = ignored -> Optional.of(new Placed(LOCAL));
        rest(450, false, RespawnPoint.Source.WORLD_SPAWN, place);
        assertEquals((RestCosts.direct(BED).roundTripTicks() + 451) / 2,
                trips.estimate(SITE, BED, 500).roundTripTicks(), .03);
        // 重新进世界后只有存下来的往返记录，仍应避开绕路，同时尊重已有重生点。
        var saved = trips.snapshot();
        trips = new BedTrips();
        trips.restore(saved);
        rest(1, false, RespawnPoint.Source.WORLD_SPAWN, place);
        rest(1, false, RespawnPoint.Source.BED, place);
        assertEquals(List.of(BED.cell(), LOCAL, BED.cell()), slept);
        assertFalse(trips.estimate(WorldPosition.here(5, 64, 0), BED, 12000).observed());
        assertFalse(trips.estimate(SITE, BED, 480000).carriedFaster());
    }

    @Test
    void 上晚确实放收了随身床_下晚回同工地才用这份代价_重生点仍优先() {
        var history = new ActionExperience();
        observations = new AttemptCollector(history, AttemptLog.NONE, () -> 100, ExperienceMode.APPLY);
        var place = (PlacesBed) ignored -> Optional.of(new Placed(LOCAL));
        // 第一晚走已知路线要绕远，放下、走近、收起、回工地各一刻，等天亮不算。
        trips.completed(SITE, BED.cell(), 0, 800);
        recover = true;
        rest(1, false, RespawnPoint.Source.WORLD_SPAWN, place);
        var row = history.snapshot().getFirst();
        assertTrue(row.key().method().startsWith("carried/"));
        assertEquals(AttemptEnd.DONE, row.end());
        assertEquals(4, row.cost().ticks());
        // 清掉走远路的经历，三十格直线原本比放收先验便宜，同工地这次靠实测改选。
        trips = new BedTrips();
        var cold = RestCosts.direct(BED);
        assertFalse(cold.carriedFaster());
        assertTrue(RestExperience.compare(observations, SITE, 101, cold).carriedFaster());
        assertFalse(RestExperience.compare(observations, WorldPosition.here(5, 64, 0), 101, cold).carriedFaster());
        rest(1, false, RespawnPoint.Source.WORLD_SPAWN, place);
        rest(1, false, RespawnPoint.Source.BED, place);
        observations = new AttemptCollector(history, AttemptLog.NONE, () -> 100, ExperienceMode.OBSERVE);
        rest(1, false, RespawnPoint.Source.WORLD_SPAWN, place);
        assertEquals(List.of(LOCAL, LOCAL, BED.cell(), BED.cell()), slept);
    }

    @Test
    void 没看到收回的床不能当成成功放收() {
        var history = new ActionExperience();
        observations = new AttemptCollector(history, AttemptLog.NONE, () -> 100, ExperienceMode.APPLY);
        trips.completed(SITE, BED.cell(), 0, 800);
        rest(1, false, RespawnPoint.Source.WORLD_SPAWN, ignored -> Optional.of(new Placed(LOCAL)));
        assertEquals(AttemptEnd.UNKNOWN, history.snapshot().getFirst().end());
        assertEquals(RestCosts.CARRIED_TICKS,
                RestExperience.compare(observations, SITE, 101, RestCosts.direct(BED)).carriedTicks());
    }

    @Test
    void 回不来不学习成功往返() {
        rest(450, true, RespawnPoint.Source.WORLD_SPAWN, ignored -> Optional.of(new Placed(LOCAL)));
        assertFalse(trips.estimate(SITE, BED, 12000).observed());
    }

    /** 没有放床空间和已经点过没确认必须分开。 */
    private record NoSpace(boolean beforeClick) implements PlacesBed.BedPlacement {
        @Override public BlockPos placedHead() { return null; }
        @Override public String describe() { return "放床"; }
        @Override public ActionStatus tick(TickContext context) {
            return ActionStatus.failed(Problem.of(Problem.Kind.UNREACHABLE, "放床位置够不着"));
        }
    }

    @Test
    void 没地方放才换回已知床_点过没确认不能再点() {
        trips.completed(SITE, BED.cell(), 0, 800);
        rest(1, false, RespawnPoint.Source.WORLD_SPAWN, ignored -> Optional.of(new NoSpace(true)));
        assertEquals(List.of(BED.cell()), slept);
        var failed = rest(1, false, RespawnPoint.Source.WORLD_SPAWN, ignored -> Optional.of(new NoSpace(false)));
        assertEquals(TaskResult.Status.FAILED, failed.status());
        assertEquals(List.of(BED.cell()), slept);
    }

    @Test
    void 跨夜备床含带回工地的路_不虚构已备好_公开睡觉终点仍是已知床() {
        var goal = Goal.of("maicraft:sleep", null, ParamValues.EMPTY);
        var far = new BedCandidate(new BlockPos(43, 64, 0), false, false, false, 43);
        var scan = new BedScan(List.of(far), true);
        var made = new GoalEstimate(GoalEstimate.Effort.READY, "床", "手里有羊毛", null, 5, List.of(), false,
                false, GoalEstimate.Ending.at(WorldPosition.here(-43, 64, 0), 100));
        // 每晚省五秒，五秒制作加十秒带回来，第三晚打平。
        var estimate = SleepModule.estimateSleep(goal, scan, Optional.empty(), null, () -> made,
                SITE, null, 0, spawn(RespawnPoint.Source.BED));
        assertTrue(estimate.how().contains("两晚合计仍未省时"), estimate.how());
        assertTrue(estimate.how().contains("至少 4 晚"), estimate.how());
        assertTrue(estimate.how().contains("首晚共约 30 秒"), estimate.how());
        assertTrue(estimate.how().contains("需要明确意图"));
        assertEquals(WorldPosition.here(43, 64, 0), estimate.ending().at());
        assertEquals(260, estimate.ending().ticks());
        assertTrue(estimate.stockChanges().isEmpty());
    }

    @Test
    void 备床扑空不编晚数_近床不额外问价() {
        var goal = Goal.of("maicraft:sleep", null, ParamValues.EMPTY);
        trips.completed(SITE, BED.cell(), 0, 700);
        var estimate = SleepModule.estimateSleep(goal, SCAN, Optional.empty(), null,
                () -> GoalEstimate.unknown("床", "没看见羊"), SITE, null, 0, null, trips, 10);
        assertTrue(estimate.how().contains("没看见羊"), estimate.how());
        assertFalse(estimate.how().contains("晚才省时"));
        SleepModule.estimateSleep(goal, SCAN, Optional.empty(), null,
                () -> { throw new AssertionError("放收就比往返慢，无需问价"); }, SITE, null, 0, null);
    }
}
