// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.experience;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.experience.ActionCosts.Activity;
import org.maiwithu.maicraft.behavior.experience.ActionCosts.Situation;

/** 用原始刻数核对成功倍率和白跑损失，读档、重复合并都不能多算一趟。 */
class ActionCostsTest {
    private long tick;
    private final ActionCosts costs = new ActionCosts(() -> tick, () -> {});
    private final Situation mine = new Situation(Activity.ACQUIRE, "地面", "铁", "挖矿");

    @Test
    void 成功和回退分开_按新旧与规模加权_回档不借用未来经验() {
        costs.record(mine, 100, 200, false);
        costs.record(mine, 100, 80, true);
        var estimate = costs.forecast(mine, 100);
        assertEquals(100 * Math.pow(2, .25), estimate.work(), .001);
        assertEquals(16, estimate.fallback(), .001);
        assertEquals(10, costs.forecast(mine, 200).fallback(), .001);
        tick = 24000;
        assertEquals(10, costs.forecast(mine, 100).fallback(), .001);
        costs.record(mine, 100, 1, false);
        tick = 0;
        assertEquals(estimate, costs.forecast(mine, 100));
        assertEquals(100, costs.forecast(new Situation(Activity.ACQUIRE, "下界", "铁", "挖矿"), 100).total());
    }

    @Test
    void 一次卡死不支配报价_做工具记录不会被矿挤走() {
        var tool = new Situation(Activity.TOOL, "地面", "镐", "备工具");
        costs.record(tool, 120, 10000, false);
        assertTrue(costs.forecast(tool, 120).total() < 180);
        for (tick = 1; tick <= 300; tick++) costs.record(mine, 120, 60, false);
        var saved = costs.snapshot();
        assertEquals(257, saved.size());
        assertEquals(saved, ActionCosts.merge(saved, saved.reversed()));
        assertEquals(saved, ActionCosts.merge(List.of(), saved));
        assertEquals(60, costs.forecast(mine, 120).work(), 1);
    }
}
