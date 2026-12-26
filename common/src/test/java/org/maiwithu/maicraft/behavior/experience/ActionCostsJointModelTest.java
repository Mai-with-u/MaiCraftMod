// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.experience;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.experience.ActionCosts.Activity;
import org.maiwithu.maicraft.behavior.experience.ActionCosts.Situation;

/** 旧代价记录接入联合经验后的预测：冷启动不变，有实测后按同一批确认样本分离成功耗时与失败损失。 */
class ActionCostsJointModelTest {
    private static final Situation SIT = new Situation(Activity.ACQUIRE, "地面", "铁", "挖矿");

    @Test
    void 冷启动保持原估算_有成功和失败经历后分别进入成功耗时与失败损失() {
        long[] now = {100};
        var history = new ActionExperience(() -> now[0], () -> {}, new ExperienceModel());
        var costs = new ActionCosts(() -> now[0], () -> {}, history);
        assertEquals(new ActionCosts.Forecast(100, 0), costs.forecast(SIT, 100));
        costs.record(SIT, 100, 300, false);
        assertTrue(costs.forecast(SIT, 100).work() > 100);
        assertEquals(0, costs.forecast(SIT, 100).fallback(), 1e-12);
        now[0] = 500;
        costs.record(SIT, 100, 40, true);
        assertTrue(costs.forecast(SIT, 100).fallback() > 0);
        assertEquals(2, history.size());
        var legacy = new ActionCosts(() -> now[0], () -> {});
        legacy.record(SIT, 100, 300, false);
        assertTrue(costs.forecast(SIT, 100).work() != legacy.forecast(SIT, 100).work());
    }

    @Test
    void 一半失败时只给失败分支补重做时间() {
        // 三份成功先验与三次各耗十刻的失败等重。成功要一百刻，失败后重新做成要一百一十刻。
        var history = new ActionExperience();
        var costs = new ActionCosts(() -> 1000, () -> {}, history);
        var key = new AttemptKey("地面", "铁", "挖矿", "镐", "");
        for (int i = 0; i < 3; i++) {
            history.observe(new ActionAttempt("失败" + i, key, 100, 990, 990, 1000, 10,
                    CostAmount.time(10), AttemptEnd.BLOCKED, "受阻"));
        }
        var quote = costs.forecast(SIT, 100, key);
        assertEquals(100, quote.work(), 1e-9);
        assertEquals(5, quote.fallback(), 1e-9);
        assertEquals(105, quote.total(), 1e-9);
    }

    @Test
    void 回档后晚于当前刻的联合读数不再影响预测() {
        long[] now = {1000};
        var history = new ActionExperience(() -> now[0], () -> {}, new ExperienceModel());
        var costs = new ActionCosts(() -> now[0], () -> {}, history);
        costs.record(SIT, 100, 300, false);
        assertTrue(costs.forecast(SIT, 100).work() > 100);
        now[0] = 500;
        costs.record(SIT, 100, 90, false);
        assertTrue(history.snapshot().stream().allMatch(row -> row.completedTick() <= 500));
        assertEquals(1, history.size());
        assertTrue(costs.forecast(SIT, 100).work() > 90);
    }
}
