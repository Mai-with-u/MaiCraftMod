// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

import net.minecraft.core.BlockPos;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.phys.Vec3;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * 方块看得见结论表：静止时按错峰刻复用结论、眼位明显挪动立即清空重算、同刻两路查询共用
 * 一遍清扫，上一刻整刻没再问到的格子开表时撤下。
 */
class BlockVisibilityTableTest {

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static final BlockPos A = new BlockPos(1, 64, 2);
    private static final BlockPos B = new BlockPos(4, 64, 9);
    private static final Vec3 EYE = new Vec3(0.5, 65.6, 0.5);

    private static Predicate<BlockPos> counting(AtomicInteger checks, boolean result) {
        return pos -> {
            checks.incrementAndGet();
            return result;
        };
    }

    @Test
    void stationaryReusesVisibilityUntilStaggeredRefresh() {
        BlockVisibilityTable table = new BlockVisibilityTable();
        AtomicInteger checks = new AtomicInteger();

        for (long tick = 0; tick < 10; tick++) {
            table.beginTick(null, tick, EYE);
            assertTrue(table.visible(A, counting(checks, true)));
            assertFalse(table.visible(B, counting(checks, false)));
        }
        // 静止 10 刻内每个方块仅首刻算 1 次与到错峰刻重算 1 次，共计 4 次而非 20 次。
        assertEquals(4, checks.get());
        assertEquals(2, table.cachedCount());
    }

    @Test
    void eyeMovementAndDroppedCellsClearCachedVisibilityImmediately() {
        BlockVisibilityTable table = new BlockVisibilityTable();
        AtomicInteger checks = new AtomicInteger();

        table.beginTick(null, 10L, new Vec3(0.0, 65.6, 0.0));
        assertTrue(table.visible(A, counting(checks, true)));
        assertTrue(table.visible(B, counting(checks, true)));
        assertEquals(2, checks.get());

        // 眼位不动且下一刻不再查询 B：B 的条目留着等到下一次开清扫才撤（缺勤整刻才撤），结论照常读。
        table.beginTick(null, 11L, new Vec3(0.05, 65.6, 0.0));
        assertTrue(table.visible(A, counting(checks, true)));
        assertEquals(2, table.cachedCount());
        assertEquals(2, checks.get());

        // 眼位明显移动(>0.2 格)立即清空并在下一次查询重算。
        table.beginTick(null, 12L, new Vec3(0.5, 65.6, 0.0));
        assertFalse(table.visible(A, counting(checks, false)));
        assertEquals(3, checks.get());
    }

    @Test
    void secondQuerySameTickSharesOneSweep() {
        // 设施与告示牌两路查询共用一张表：同一刻的第二路沿用已开的清扫，不把第一路的标记当过期撤掉。
        // 与只开一遍清扫的对照表比：结论同起同落，重算次数一致。
        BlockVisibilityTable once = new BlockVisibilityTable();
        BlockVisibilityTable twice = new BlockVisibilityTable();
        AtomicInteger onceChecks = new AtomicInteger();
        AtomicInteger twiceChecks = new AtomicInteger();

        once.beginTick(null, 10L, EYE);
        assertTrue(once.visible(A, counting(onceChecks, true)));
        twice.beginTick(null, 10L, EYE);
        assertTrue(twice.visible(A, counting(twiceChecks, true)));
        twice.beginTick(null, 10L, EYE);

        once.beginTick(null, 11L, EYE);
        twice.beginTick(null, 11L, EYE);
        assertEquals(once.visible(A, counting(onceChecks, true)),
                twice.visible(A, counting(twiceChecks, true)), "同刻两路查询共用一遍清扫，结论同起同落");
        assertEquals(onceChecks.get(), twiceChecks.get(), "共用清扫后第二刻的重算次数一致");
    }

    @Test
    void cellsMissedForAFullSweepAreDroppedOnTheNextBegin() {
        BlockVisibilityTable table = new BlockVisibilityTable();
        AtomicInteger checks = new AtomicInteger();

        table.beginTick(null, 10L, EYE);
        assertTrue(table.visible(A, counting(checks, true)));
        assertEquals(1, checks.get());

        // 下一刻没再问：条目保留一刻，表外还能读到结论。
        table.beginTick(null, 12L, EYE);
        assertEquals(1, table.cachedCount(), "缺勤一刻不撤条目");

        // 连续缺勤：再开清扫时撤下，下次问重算。
        table.beginTick(null, 14L, EYE);
        assertEquals(0, table.cachedCount(), "整刻没再问到才撤下");
        assertFalse(table.visible(A, counting(checks, false)));
        assertEquals(2, checks.get(), "撤下后当刻现算");
    }
}
