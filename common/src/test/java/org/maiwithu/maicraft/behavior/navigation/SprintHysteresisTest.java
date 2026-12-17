// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 按距离启停疾跑的迟滞判断：跟人（远了跑）与拴绳牵行（近了跑）两个方向，临界抖动不反复切。 */
class SprintHysteresisTest {

    @Test
    void farMeansSprintTurnsOnPastStartAndOffInsideStop() {
        // 跟人的方向：离目标远了跨过起步线才疾跑，回到收起线以内就收起。
        SprintHysteresis sprint = new SprintHysteresis();
        assertFalse(sprint.update(6, 8, 6, true), "没跨过起步线不疾跑");
        assertTrue(sprint.update(9, 8, 6, true), "跨过起步线放开疾跑");
        assertTrue(sprint.update(7, 8, 6, true), "还没回到收起线内，疾跑保持开着");
        assertFalse(sprint.update(5, 8, 6, true), "回到收起线以内收起疾跑");
    }

    @Test
    void nearMeansSprintTurnsOnInsideStartAndOffPastStop() {
        // 拴绳牵行的方向：随行实体凑近到起步线以内才疾跑，拉开越过收起线就收起。
        SprintHysteresis sprint = new SprintHysteresis();
        assertFalse(sprint.update(3.5, 3, 4, false), "还没凑到起步线以内不疾跑");
        assertTrue(sprint.update(2.5, 3, 4, false), "凑到起步线以内放开疾跑");
        assertTrue(sprint.update(3.5, 3, 4, false), "还没越过收起线，疾跑保持开着");
        assertFalse(sprint.update(4.2, 3, 4, false), "越过收起线收起疾跑");
    }

    @Test
    void boundaryJitterDoesNotToggleRepeatedly() {
        // 单刻在两道线之间抖动：迟滞让开关保持原样，不一刻开一刻收。
        SprintHysteresis sprint = new SprintHysteresis();
        assertTrue(sprint.update(2.0, 3, 4, false), "先凑近放开疾跑");
        for (double jitter : new double[] {3.2, 3.6, 3.2, 3.9, 3.4}) {
            assertTrue(sprint.update(jitter, 3, 4, false), "抖动在收起线以内，疾跑保持开着：" + jitter);
        }
        assertFalse(sprint.update(4.1, 3, 4, false), "越过收起线才真收起");
    }

    @Test
    void equalThresholdsBehaveLikeDirectComparison() {
        // 两道线取同一个值（跟人现状）：行为与不分状态的逐刻直判一致，行为零变化。
        SprintHysteresis sprint = new SprintHysteresis();
        double start = 6.0;
        assertFalse(sprint.update(6.0, start, start, true));
        assertTrue(sprint.update(6.1, start, start, true));
        assertFalse(sprint.update(6.0, start, start, true));
    }
}
