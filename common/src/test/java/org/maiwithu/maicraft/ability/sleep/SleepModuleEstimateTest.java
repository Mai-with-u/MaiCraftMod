// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.sleep;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;

import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.game.world.RespawnPoint;
import org.maiwithu.maicraft.behavior.survival.beds.BedCandidate;
import org.maiwithu.maicraft.behavior.survival.beds.BedScanner.BedScan;
import org.maiwithu.maicraft.kernel.ability.EstimationState;
import org.maiwithu.maicraft.kernel.ability.GoalEstimate;
import org.maiwithu.maicraft.kernel.ability.GoalEstimate.Effort;
import org.maiwithu.maicraft.kernel.goal.Goal;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.param.ParamValues;

/** 睡觉估算与实际任务选同一张床：世界里的床优先于身上带着的床，扫描没完不拿自带床冒充能就地睡。 */
class SleepModuleEstimateTest {

    private static final Goal SLEEP = Goal.of("maicraft:sleep", null, ParamValues.EMPTY);
    private static final WorldPosition HERE = WorldPosition.here(0, 64, 0);

    private static BedCandidate bed(BlockPos at, double distance) {
        return new BedCandidate(at, false, false, false, distance, false);
    }

    private static GoalEstimate made() {
        return new GoalEstimate(Effort.BLOCKED, "maicraft:sleep", "附近没羊", null, null, List.of(), false);
    }

    @Test
    void 身上有床但附近有能用的床_估的是走过去躺下() {
        BedScan scan = new BedScan(List.of(bed(new BlockPos(20, 64, 0), 20)), true);

        GoalEstimate estimate = SleepModule.estimateSleep(SLEEP, scan, Optional.of("minecraft:white_bed"),
                null, SleepModuleEstimateTest::made, HERE, null, 0, null);

        assertEquals(Effort.NEARBY, estimate.effort(), "实际会走去找世界里的床，估算不能谎称就地放床");
        assertEquals(20.0, estimate.farthestBlocks());
        assertTrue(estimate.how().contains("附近有能用的床"), estimate.how());
        assertTrue(estimate.how().contains("也可就地放下睡"), "带上另一条可选路径的代价");
        assertTrue(estimate.how().contains("重生点"), "说明新床会影响重生点");
        assertEquals(new WorldPosition(20, 64, 0, null), estimate.ending().at(),
                "睡完还在这张床边，后面的步骤从这里起算");
        assertTrue(estimate.ending().ticks() > 0, "走到床边的时间要带进后面的钟");
    }

    @Test
    void 附近没床且扫描完了_才轮到身上带着的床就地放() {
        BedScan scan = new BedScan(List.of(), true);

        GoalEstimate estimate = SleepModule.estimateSleep(SLEEP, scan, Optional.of("minecraft:white_bed"),
                null, SleepModuleEstimateTest::made, HERE, null, 0, null);

        assertEquals(Effort.READY, estimate.effort());
        assertTrue(estimate.how().contains("就地放下睡"), estimate.how());
        assertTrue(estimate.how().contains(SleepModule.RESPAWN_WARNING), "野外放床要提醒重生点变化");
        assertEquals(HERE, estimate.ending().at());
        assertEquals(8, estimate.ending().withinBlocks());
    }

    @Test
    void 附近床还没扫完_即使身上有床也说还没看完() {
        BedScan scan = new BedScan(List.of(), false);

        GoalEstimate estimate = SleepModule.estimateSleep(SLEEP, scan, Optional.of("minecraft:white_bed"),
                null, SleepModuleEstimateTest::made, HERE, null, 0, null);

        assertEquals(Effort.UNKNOWN, estimate.effort());
        assertTrue(estimate.stillLooking(), "实际任务会等扫描完再决定，不把没扫完当成没床");
    }

    @Test
    void 既没床也没带床_按备床估算() {
        BedScan scan = new BedScan(List.of(), true);

        GoalEstimate estimate = SleepModule.estimateSleep(SLEEP, scan, Optional.empty(),
                null, SleepModuleEstimateTest::made, HERE, null, 0, null);

        assertEquals(Effort.BLOCKED, estimate.effort());
        assertTrue(estimate.how().contains("要备一张"), estimate.how());
        assertTrue(estimate.how().contains(SleepModule.RESPAWN_WARNING), "备好的新床也会改绑重生点");
    }

    @Test
    void 备好床以后还要算上放床躺下的时间() {
        var prepare = new GoalEstimate(Effort.NEARBY, "床", "取羊毛再做床", 36.0, 25, List.of(), false);
        var estimate = SleepModule.estimateSleep(SLEEP, new BedScan(List.of(), true), Optional.empty(),
                null, () -> prepare, HERE, null, 0, null);
        assertEquals(25 + GoalEstimate.SECONDS_STEP, estimate.roughSeconds());
        assertEquals(HERE, estimate.ending().at(), "备床放在身边，睡完仍在附近");
    }

    @Test
    void 记住家但路线与返程没核实时只讲清未知_不编回家秒数() {
        var scan = new BedScan(List.of(), true);
        var home = WorldPosition.here(40, 64, -20);

        GoalEstimate estimate = SleepModule.estimateSleep(SLEEP, scan, Optional.of("minecraft:white_bed"),
                null, SleepModuleEstimateTest::made, HERE, home, 0, null);

        assertTrue(estimate.how().contains("回家的路线与返程还没核实"), estimate.how());
        assertTrue(estimate.how().contains("(40, 64, -20)"), estimate.how());
        assertTrue(estimate.roughSeconds() <= GoalEstimate.SECONDS_STEP, "不得按直线距离编回家秒数");
    }

    @Test
    void 远处取到的床就在取货处放下_回程不应凭空完成() {
        var there = WorldPosition.here(100, 64, 0);
        var fetched = new GoalEstimate(Effort.NEARBY, "床", "去仓库取床", 100.0, 35, List.of(), false)
                .withEnding(GoalEstimate.Ending.at(there, 700));
        var sleep = SleepModule.estimateSleep(SLEEP, new BedScan(List.of(), true), Optional.empty(),
                null, () -> fetched, HERE, null, 0, null);
        assertEquals(there, sleep.ending().at());
        assertEquals(800L, sleep.ending().ticks());
    }

    @Test
    void 备床失败时不产生就地放床的终点和耗时() {
        var sleep = SleepModule.estimateSleep(SLEEP, new BedScan(List.of(), true), Optional.empty(),
                null, SleepModuleEstimateTest::made, HERE, null, 0, null);
        assertEquals(GoalEstimate.Ending.NONE, sleep.ending());
    }

    @Test
    void 从上一处取货点选床_保留位置范围和保护条件() {
        var scan = new BedScan(List.of(bed(new BlockPos(2, 64, 0), 2), bed(new BlockPos(84, 64, 0), 84),
                new BedCandidate(new BlockPos(99, 64, 0), false, true, false, 99)), true);
        WorldPosition there = WorldPosition.here(100, 64, 0);
        var before = EstimationState.empty().advance(GoalEstimate.Ending.within(there, 4, 400));
        var sleep = SleepModule.estimateSleep(SLEEP, SleepModule.fromPreviousStep(scan, before), Optional.empty(),
                null, SleepModuleEstimateTest::made, there, null, 4, null);
        assertEquals(20.0, sleep.farthestBlocks());
        assertEquals(WorldPosition.here(84, 64, 0), sleep.ending().at());
    }

    private static RespawnPoint.Reading respawn(RespawnPoint.Source source) {
        return new RespawnPoint.Reading(RespawnPoint.Status.READ,
                new RespawnPoint.Spot(-200, 64, -200, "minecraft:overworld", source));
    }

    @Test
    void 三十格外的床不比就地放床快_两条代价照写仍按走过去估() {
        // 收床算进代价后分界约 32.3 格：30 格（夜里走床上限内）走过去来回约 14 秒，
        // 不比放床两次加收床的 15 秒慢，照旧走过去，两条代价照写。
        var scan = new BedScan(List.of(bed(new BlockPos(30, 64, 0), 30)), true);

        GoalEstimate estimate = SleepModule.estimateSleep(SLEEP, scan, Optional.of("minecraft:white_bed"),
                null, SleepModuleEstimateTest::made, HERE, null, 0, respawn(RespawnPoint.Source.WORLD_SPAWN));

        assertEquals(Effort.NEARBY, estimate.effort());
        assertEquals(30.0, estimate.farthestBlocks());
        assertTrue(estimate.how().contains("约 15 秒"), estimate.how());
        assertTrue(estimate.how().contains("约 14 秒"), estimate.how());
        assertTrue(estimate.how().contains("走过去睡不慢"), estimate.how());
        assertTrue(estimate.how().contains("重生点还在世界出生点"), estimate.how());
    }

    @Test
    void 四十格外的床_重生点没绑过_估算照任务走过去_随身床只在how里写代价() {
        // 公开睡觉的任务没有距离上限，有已知的床就走过去：估算按走过去给档位与秒数，
        // 随身床这条路的代价（含收床约 15 秒）只在 how 里说，不改结论。
        var scan = new BedScan(List.of(bed(new BlockPos(40, 64, 0), 40)), true);

        GoalEstimate estimate = SleepModule.estimateSleep(SLEEP, scan, Optional.of("minecraft:white_bed"),
                null, SleepModuleEstimateTest::made, HERE, null, 0, respawn(RespawnPoint.Source.WORLD_SPAWN));

        assertEquals(Effort.NEARBY, estimate.effort());
        assertEquals(40.0, estimate.farthestBlocks());
        assertEquals(new WorldPosition(40, 64, 0, null), estimate.ending().at(), "推演终点在那张床边");
        assertTrue(estimate.how().contains("也可就地放下睡"), estimate.how());
        assertTrue(estimate.how().contains("约 15 秒"), estimate.how());
        assertTrue(estimate.how().contains("约 19 秒"), estimate.how());
        assertTrue(estimate.how().contains("这次仍走过去睡"),
                "就地放更快也不能读成要改放床：" + estimate.how());
        assertTrue(estimate.how().contains("重生点还在世界出生点"), estimate.how());
    }

    @Test
    void 四十格外的床_重生点绑在别处_快也不换并写明需要明确意图() {
        // 重生点冲突不折秒数：就地放床更快也保持走过去，两条代价照写，换床留给明确意图。
        var scan = new BedScan(List.of(bed(new BlockPos(40, 64, 0), 40)), true);

        GoalEstimate estimate = SleepModule.estimateSleep(SLEEP, scan, Optional.of("minecraft:white_bed"),
                null, SleepModuleEstimateTest::made, HERE, null, 0, respawn(RespawnPoint.Source.BED));

        assertEquals(Effort.NEARBY, estimate.effort(), "走过去睡，不为省几秒丢重生点");
        assertEquals(40.0, estimate.farthestBlocks());
        assertTrue(estimate.how().contains("约 15 秒"), estimate.how());
        assertTrue(estimate.how().contains("约 19 秒"), estimate.how());
        assertTrue(estimate.how().contains("需要明确意图"), estimate.how());
        assertTrue(estimate.how().contains("重生点现在绑在"), estimate.how());
    }

    @Test
    void 三十二三格打平_照旧走过去睡() {
        double tieDistance = 1.5 * GoalEstimate.SECONDS_STEP * GoalEstimate.BLOCKS_PER_SECOND;
        var scan = new BedScan(List.of(bed(new BlockPos(33, 64, 0), tieDistance)), true);

        GoalEstimate estimate = SleepModule.estimateSleep(SLEEP, scan, Optional.of("minecraft:white_bed"),
                null, SleepModuleEstimateTest::made, HERE, null, 0, respawn(RespawnPoint.Source.WORLD_SPAWN));

        assertEquals(Effort.NEARBY, estimate.effort());
        assertTrue(estimate.how().contains("走过去睡不慢"), estimate.how());
    }

    @Test
    void 重生点读不到时写明读不到与原版规则的推断_不冒充读数() {
        var scan = new BedScan(List.of(), true);

        GoalEstimate estimate = SleepModule.estimateSleep(SLEEP, scan, Optional.of("minecraft:white_bed"),
                null, SleepModuleEstimateTest::made, HERE, null, 0, null);

        assertTrue(estimate.how().contains("重生点读不到"), estimate.how());
        assertTrue(estimate.how().contains("按原版规则睡下新床会把重生点设到新床"), estimate.how());
        assertTrue(estimate.how().contains("没法用读数确认"), estimate.how());
    }

    @Test
    void 估算的how写明床扑空后换下一张或改放随身床() {
        var scan = new BedScan(List.of(bed(new BlockPos(5, 64, 0), 5)), true);

        GoalEstimate withCarried = SleepModule.estimateSleep(SLEEP, scan, Optional.of("minecraft:white_bed"),
                null, SleepModuleEstimateTest::made, HERE, null, 0, respawn(RespawnPoint.Source.WORLD_SPAWN));
        assertTrue(withCarried.how().contains("没了或被占"), withCarried.how());
        assertTrue(withCarried.how().contains("换下一张"), withCarried.how());
        assertTrue(withCarried.how().contains("或改放随身床"), withCarried.how());

        GoalEstimate withoutCarried = SleepModule.estimateSleep(SLEEP, scan, Optional.empty(),
                null, SleepModuleEstimateTest::made, HERE, null, 0, respawn(RespawnPoint.Source.WORLD_SPAWN));
        assertTrue(withoutCarried.how().contains("换下一张"), withoutCarried.how());
        assertFalse(withoutCarried.how().contains("或改放随身床"), withoutCarried.how());
    }

    @Test
    void 备床落空时写明缺什么与还要走多远() {
        var prepare = new GoalEstimate(Effort.NEARBY, "床", "做床缺 2 块白色羊毛", 36.0, 25, List.of(), false);
        var estimate = SleepModule.estimateSleep(SLEEP, new BedScan(List.of(), true), Optional.empty(),
                null, () -> prepare, HERE, null, 0, respawn(RespawnPoint.Source.WORLD_SPAWN));

        assertTrue(estimate.how().contains("缺 2 块白色羊毛"), estimate.how());
        assertTrue(estimate.how().contains("最远要走约 36 格"), estimate.how());
    }
}
