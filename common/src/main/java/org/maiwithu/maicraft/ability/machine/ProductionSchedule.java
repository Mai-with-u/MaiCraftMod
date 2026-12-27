// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.machine;

import java.util.List;

import net.minecraft.core.BlockPos;

import org.maiwithu.maicraft.behavior.travel.planning.TravelPlanner;

/**
 * 一张生产单的预计工期。一个人只能走一段路、投一次料或收一次货，投完的机器可以同时转。
 * 每次只执行排出来的第一件事，下一次放下手里的活时按实际读数重算。
 */
final class ProductionSchedule {
    static final int MAX_JOBS = 16;
    private static final int SEARCH_LIMIT = 2048;

    /** 前置项按单上位置各占一位。要守着的加工算进手上的活，独自加工时间填零。 */
    record Work(BlockPos cell, int after, long feed, long processing, long collect) {}

    /** 没有可立即开工的项时，下一件事是到点回看。 */
    record Plan(int first, long finish, boolean exhaustive) {}

    private final List<Work> jobs;
    private final int[] conflicts;
    private final long[] due;
    private long best = Long.MAX_VALUE;
    private int first = -1;
    private int remaining = SEARCH_LIMIT;
    private boolean truncated;

    private ProductionSchedule(List<Work> jobs, long[] waiting) {
        this.jobs = jobs;
        due = waiting.clone();
        conflicts = new int[jobs.size()];
        for (int i = 0; i < jobs.size(); i++) {
            for (int j = 0; j < jobs.size(); j++) {
                if (jobs.get(i).cell().equals(jobs.get(j).cell())) conflicts[i] |= 1 << j;
            }
        }
    }

    /** 等待中的机器给离回看还差的刻数，没开工的给负数。完成和已核实不能开工的项都从排程中拿掉。 */
    static Plan choose(List<Work> jobs, int settled, long[] waiting, BlockPos feet) {
        ProductionSchedule search = new ProductionSchedule(jobs, waiting);
        int running = 0;
        for (int i = 0; i < waiting.length; i++) if (waiting[i] >= 0) running |= 1 << i;
        search.visit(settled, running, 0, feet, -1);
        return new Plan(search.first, search.best, !search.truncated);
    }

    private void visit(int settled, int running, long time, BlockPos at, int start) {
        if (time >= best) return;
        if (remaining <= 0) {
            truncated = true;
            return;
        }
        remaining--;
        if (settled == (1 << jobs.size()) - 1) {
            first = start;
            best = time;
            return;
        }
        // 已到点先收，没活可开才等。按完成时刻跳到下一件事，不用逐刻推演。
        int ready = 0;
        int look = -1;
        long earliest = Long.MAX_VALUE;
        long lower = time;
        for (int i = 0; i < jobs.size(); i++) {
            if ((settled & (1 << i)) != 0) continue;
            Work job = jobs.get(i);
            if ((running & (1 << i)) != 0) {
                if (due[i] < earliest) {
                    earliest = due[i];
                    look = i;
                }
                lower = Math.max(lower, due[i] + job.collect());
            } else {
                if ((job.after() & ~settled) == 0 && (running & conflicts[i]) == 0) ready |= 1 << i;
                lower = Math.max(lower, time + job.feed() + job.processing() + job.collect());
            }
        }
        // 即使所有机器此刻都能投料也赶不上已有方案，就不再往下排。
        if (lower >= best) return;
        if (look >= 0 && (earliest <= time || ready == 0)) {
            Work job = jobs.get(look);
            long finish = Math.max(time, earliest) + travel(at, job.cell()) + job.collect();
            visit(settled | (1 << look), running & ~(1 << look), finish, job.cell(), start < 0 ? look : start);
            return;
        }
        for (int mask = ready; mask != 0; mask &= mask - 1) {
            // 大单的第一种开工选择不能独占全部推演。为每个余下起点保留等份，剪枝省下的可接着用。
            int reserve = start < 0 ? remaining - remaining / Integer.bitCount(mask) : 0;
            remaining -= reserve;
            int i = Integer.numberOfTrailingZeros(mask);
            Work job = jobs.get(i);
            long fed = time + travel(at, job.cell()) + job.feed();
            int next = start < 0 ? i : start;
            if (job.processing() == 0) {
                visit(settled | (1 << i), running, fed + job.collect(), job.cell(), next);
            } else {
                due[i] = fed + job.processing();
                visit(settled, running | (1 << i), fed, job.cell(), next);
                due[i] = -1;
            }
            remaining += reserve;
            if (remaining <= 0 && (mask & (mask - 1)) != 0) {
                truncated = true;
                return;
            }
        }
    }

    private static long travel(BlockPos from, BlockPos to) {
        return from == null ? 0 : TravelPlanner.walkTicks(from, to);
    }
}
