// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.experience;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;

import org.junit.jupiter.api.Test;

/** 跨夜复用、有限库存顺路收益、生产并行、竞争结局和边际补回成本的固定例。 */
class LongTermValueTest {
    private static final List<LongTermValue.Demand> FUTURE = List.of(
            new LongTermValue.Demand(.6, new int[] {3, 3}),
            new LongTermValue.Demand(.4, new int[] {0, 0}));

    @Test
    void 跨夜复用按联合条件概率累积_无法回收则未来归零() {
        assertEquals(-120, LongTermValue.nights(420, 540, 240, new double[0], 1), 1e-9);
        assertEquals(120, LongTermValue.nights(420, 540, 240, new double[] {.8}, 1), 1e-9);
        assertEquals(-120, LongTermValue.nights(420, 540, 240, new double[] {0, 1}, 1), 1e-9);
        assertThrows(IllegalArgumentException.class,
                () -> LongTermValue.nights(1, 2, 3, new double[] {1.1}, 1));
    }

    @Test
    void 顺路收益按互斥需求轨迹与有限库存抵扣_整趟路费只在缺口清零时省下() {
        assertEquals(56, LongTermValue.detour(FUTURE, 3, 200, 20, 90, 10, 1), 1e-9);
        assertEquals(-76, LongTermValue.detour(FUTURE, 2, 200, 20, 90, 10, 1), 1e-9);
        assertEquals(-100, LongTermValue.detour(FUTURE, 0, 200, 20, 90, 10, 1), 1e-9);
        assertThrows(IllegalArgumentException.class,
                () -> LongTermValue.detour(List.of(new LongTermValue.Demand(.5, new int[] {1})),
                        1, 1, 1, 0, 0, 1));
    }

    @Test
    void 生产并行取两者较大_投料与收货不重叠() {
        assertEquals(655, LongTermValue.production(30, 600, 400, 25));
        assertEquals(755, LongTermValue.production(30, 600, 700, 25));
        assertEquals(150, LongTermValue.production(30, 50, 90, 30));
        assertThrows(IllegalArgumentException.class, () -> LongTermValue.production(-1, 1, 1, 1));
    }

    @Test
    void 竞争风险先结算再移出风险集_到期给出限制平均等待() {
        var events = List.of(new LongTermValue.Observation(10, false, true),
                new LongTermValue.Observation(10, true, false),
                new LongTermValue.Observation(20, false, false),
                new LongTermValue.Observation(30, false, true));
        var horizon = LongTermValue.competing(events, 20);
        assertEquals(.25, horizon.done(), 1e-12);
        assertEquals(.375, horizon.failed(), 1e-12);
        assertEquals(.375, horizon.pending(), 1e-12);
        assertEquals(17.5, horizon.restrictedMean(), 1e-12);
        assertEquals(.625, LongTermValue.competing(events, 30).done(), 1e-12);
        assertThrows(IllegalArgumentException.class,
                () -> LongTermValue.competing(List.of(new LongTermValue.Observation(10, true, false)), 11));
    }

    @Test
    void 边际补回成本用同一份需求的库存前后差_非法输入拒绝() {
        assertEquals(40, LongTermValue.marginalReplenish(60, 100), 1e-12);
        assertEquals(0, LongTermValue.marginalReplenish(60, 60), 1e-12);
        assertThrows(IllegalArgumentException.class, () -> LongTermValue.marginalReplenish(Double.NaN, 1));
        assertThrows(IllegalArgumentException.class, () -> new LongTermValue.Demand(0.5, new int[] {-1}));
        assertThrows(IllegalArgumentException.class, () -> new LongTermValue.Observation(-1, false, false));
    }
}
