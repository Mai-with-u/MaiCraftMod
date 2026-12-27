// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.machine;

import java.util.Arrays;
import java.util.List;

import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** 多机排程只让加工重叠，投料、走路、收货各有自己占用的一段。 */
class ProductionScheduleTest {
    private static final BlockPos A = BlockPos.ZERO;
    private static final BlockPos B = A.east();

    private static ProductionSchedule.Plan plan(ProductionSchedule.Work... jobs) {
        long[] free = new long[jobs.length];
        Arrays.fill(free, -1);
        return ProductionSchedule.choose(List.of(jobs), 0, free, null);
    }

    @Test
    void 独立的长活先启动_同格和依赖不重叠() {
        var shortJob = new ProductionSchedule.Work(A, 0, 10, 100, 10);
        var longJob = new ProductionSchedule.Work(B, 0, 30, 600, 25);
        var both = plan(shortJob, longJob);
        assertTrue(both.exhaustive());
        assertEquals(1, both.first());
        assertEquals(660, both.finish());
        assertEquals(775, plan(shortJob, new ProductionSchedule.Work(A, 0, 30, 600, 25)).finish());
        assertEquals(780, plan(shortJob, new ProductionSchedule.Work(B, 1, 30, 600, 25)).finish());
    }

    @Test
    void 必须守着的活不释放身体_回看看实际剩余时间() {
        var watch = new ProductionSchedule.Work(B, 0, 400, 0, 0);
        var longJob = new ProductionSchedule.Work(A, 0, 30, 600, 25);
        assertEquals(660, plan(watch, longJob).finish());
        assertEquals(765, plan(longJob, new ProductionSchedule.Work(B, 0, 700, 0, 0)).finish());
        // 已经投过料，只需等回看，不再付一次投料时间。
        var pending = ProductionSchedule.choose(List.of(watch, longJob), 0, new long[]{-1, 0}, A);
        assertEquals(1, pending.first());
        assertEquals(430, pending.finish());
    }

    @Test
    void 单子最末的长活也要有一次先开工的机会() {
        var jobs = new ProductionSchedule.Work[ProductionSchedule.MAX_JOBS];
        Arrays.setAll(jobs, i -> new ProductionSchedule.Work(A.east(i), 0, 20, 200, 20));
        // 先投最后一台，其他十五台投完收完都用不满它的加工时间。
        jobs[15] = new ProductionSchedule.Work(A.east(15), 0, 20, 3000, 20);
        assertEquals(15, plan(jobs).first());
    }

    @Test
    void 搜索有上限且只返回完整可行的顺序() {
        var jobs = new ProductionSchedule.Work[ProductionSchedule.MAX_JOBS];
        Arrays.setAll(jobs, i -> new ProductionSchedule.Work(A.east(i), 0, 1, 200, 1));
        var limited = plan(jobs);
        assertFalse(limited.exhaustive());
        assertTrue(limited.first() >= 0);
        assertTrue(limited.finish() > 200 && limited.finish() < Long.MAX_VALUE);
    }
}
