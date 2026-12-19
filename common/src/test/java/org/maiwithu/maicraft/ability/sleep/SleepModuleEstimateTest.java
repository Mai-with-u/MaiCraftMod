// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.sleep;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;

import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.survival.beds.BedCandidate;
import org.maiwithu.maicraft.behavior.survival.beds.BedScanner.BedScan;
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
                null, SleepModuleEstimateTest::made, HERE, null);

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
                null, SleepModuleEstimateTest::made, HERE, null);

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
                null, SleepModuleEstimateTest::made, HERE, null);

        assertEquals(Effort.UNKNOWN, estimate.effort());
        assertTrue(estimate.stillLooking(), "实际任务会等扫描完再决定，不把没扫完当成没床");
    }

    @Test
    void 既没床也没带床_按备床估算() {
        BedScan scan = new BedScan(List.of(), true);

        GoalEstimate estimate = SleepModule.estimateSleep(SLEEP, scan, Optional.empty(),
                null, SleepModuleEstimateTest::made, HERE, null);

        assertEquals(Effort.BLOCKED, estimate.effort());
        assertTrue(estimate.how().contains("要备一张"), estimate.how());
        assertTrue(estimate.how().contains(SleepModule.RESPAWN_WARNING), "备好的新床也会改绑重生点");
    }

    @Test
    void 备好床以后还要算上放床躺下的时间() {
        var prepare = new GoalEstimate(Effort.NEARBY, "床", "取羊毛再做床", 36.0, 25, List.of(), false);
        var estimate = SleepModule.estimateSleep(SLEEP, new BedScan(List.of(), true), Optional.empty(),
                null, () -> prepare, HERE, null);
        assertEquals(25 + GoalEstimate.SECONDS_STEP, estimate.roughSeconds());
        assertEquals(HERE, estimate.ending().at(), "备床放在身边，睡完仍在附近");
    }

    @Test
    void 记住家但路线与返程没核实时只讲清未知_不编回家秒数() {
        var scan = new BedScan(List.of(), true);
        var home = WorldPosition.here(40, 64, -20);

        GoalEstimate estimate = SleepModule.estimateSleep(SLEEP, scan, Optional.of("minecraft:white_bed"),
                null, SleepModuleEstimateTest::made, HERE, home);

        assertTrue(estimate.how().contains("回家的路线与返程还没核实"), estimate.how());
        assertTrue(estimate.how().contains("(40, 64, -20)"), estimate.how());
        assertTrue(estimate.roughSeconds() <= GoalEstimate.SECONDS_STEP, "不得按直线距离编回家秒数");
    }
}
