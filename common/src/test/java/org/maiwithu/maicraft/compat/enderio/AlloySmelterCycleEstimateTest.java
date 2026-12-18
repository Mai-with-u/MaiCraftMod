// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.enderio;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Optional;

import org.junit.jupiter.api.Test;

/**
 * 等待周期估算：合金配方按能量除以每刻耗电、熔炼按每件 1500 µI 乘件数，
 * 钳在 2 秒到 1 分钟之间，读不到按 10 秒。
 */
class AlloySmelterCycleEstimateTest {

    @Test
    void 合金配方按能量除以每刻耗电() {
        assertEquals(10, AlloySmelterCycleEstimate.seconds(Optional.of(20_000L), false, 1, Optional.of(2_000)));
        assertEquals(45, AlloySmelterCycleEstimate.seconds(Optional.of(90_000L), false, 1, Optional.of(2_000)));
        // 除不尽向上取整，回头看不早到。
        assertEquals(4, AlloySmelterCycleEstimate.seconds(Optional.of(7_000L), false, 1, Optional.of(2_000)));
    }

    @Test
    void 熔炼按每件1500微爱乘件数() {
        assertEquals(4, AlloySmelterCycleEstimate.seconds(Optional.empty(), true, 2, Optional.of(750)),
                "两件 3000 µI，每刻 750，要 4 秒");
        assertEquals(16, AlloySmelterCycleEstimate.seconds(Optional.empty(), true, 8, Optional.of(750)));
    }

    @Test
    void 太短钳到2秒_太长钳到1分钟() {
        assertEquals(AlloySmelterCycleEstimate.MIN_SECONDS, AlloySmelterCycleEstimate.seconds(Optional.of(40L), false, 1, Optional.of(40)));
        assertEquals(AlloySmelterCycleEstimate.MAX_SECONDS, AlloySmelterCycleEstimate.seconds(Optional.of(20_000L), false, 1, Optional.of(40)),
                "20000/40 要 500 秒，钳到 1 分钟");
        assertEquals(AlloySmelterCycleEstimate.MAX_SECONDS,
                AlloySmelterCycleEstimate.seconds(Optional.empty(), true, 64, Optional.of(40)), "64 件熔炼也钳到 1 分钟");
    }

    @Test
    void 能量或耗电读不到按10秒() {
        assertEquals(AlloySmelterCycleEstimate.DEFAULT_SECONDS, AlloySmelterCycleEstimate.seconds(Optional.empty(), false, 1, Optional.of(2_000)));
        assertEquals(AlloySmelterCycleEstimate.DEFAULT_SECONDS, AlloySmelterCycleEstimate.seconds(Optional.of(20_000L), false, 1, Optional.of(0)));
        assertEquals(AlloySmelterCycleEstimate.DEFAULT_SECONDS, AlloySmelterCycleEstimate.seconds(Optional.empty(), false, 1, Optional.empty()));
    }
}
