// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.experience;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

/** 同一身体推进归属与世界运行刻：同刻多层只记最深独占，完成时刻只认世界运行刻。 */
class ExperienceAttributionTest {
    private static final AttemptKey DIG = new AttemptKey("minecraft:overworld", "gather", "dig", "hand", "0/0");
    private static final AttemptKey WALK = new AttemptKey("minecraft:overworld", "approach", "walk", "feet", "0/0");

    @Test
    void 同刻嵌套两层只给最深执行者记一次独占_同刻重复认领也只算一次() {
        var history = new ActionExperience(() -> 5000, () -> {}, new ExperienceModel());
        var collector = new AttemptCollector(history, AttemptLog.NONE, () -> 5000, ExperienceMode.APPLY);
        var parent = new AttemptRun(collector);
        var child = new AttemptRun(collector);
        parent.begin(DIG, 10, 500);
        child.begin(WALK, 10, 500);
        parent.advance(500);
        child.advance(500);
        child.advance(500);
        parent.finishNow(AttemptEnd.DONE, "");
        child.finishNow(AttemptEnd.DONE, "");
        var rows = history.snapshot();
        // 出表后只在历史里保留快照，长时间在线也不为每个已结束的编号永久留一份计时。
        for (var row : rows) {
            assertEquals(0, collector.included(row.id()));
            assertEquals(0, collector.exclusive(row.id()));
        }
        assertEquals(2, rows.size());
        var outer = rows.stream().filter(row -> row.key().equals(DIG)).findFirst().orElseThrow();
        var inner = rows.stream().filter(row -> row.key().equals(WALK)).findFirst().orElseThrow();
        assertEquals(1, outer.includedTicks());
        assertEquals(0, outer.activeTicks());
        assertEquals(1, inner.includedTicks());
        assertEquals(1, inner.activeTicks());
        assertEquals(1, rows.stream().mapToLong(ActionAttempt::activeTicks).sum());
        assertEquals(1, outer.cost().ticks(), 1e-12);
        assertEquals(1, inner.cost().ticks(), 1e-12);
    }

    @Test
    void 只有外层在等原版确认时只记包含刻不冒充动手() {
        var history = new ActionExperience(() -> 900, () -> {}, new ExperienceModel());
        var collector = new AttemptCollector(history, AttemptLog.NONE, () -> 900, ExperienceMode.APPLY);
        var tracker = collector.begin("", "", DIG, 10, 10);
        tracker.start(10);
        tracker.advance(11, false);
        tracker.finish(12, CostAmount.time(1), AttemptEnd.UNKNOWN, "waiting");
        var row = history.snapshot().getFirst();
        assertEquals(1, row.includedTicks());
        assertEquals(0, row.activeTicks());
    }

    @Test
    void 存档时间取世界运行刻_开服调度刻只用来区分本刻推进() {
        long[] world = {500_000};
        var history = new ActionExperience(() -> world[0], () -> {}, new ExperienceModel());
        var collector = new AttemptCollector(history, AttemptLog.NONE, () -> world[0], ExperienceMode.APPLY);
        // 服务端刚开服：任务调度刻只有 500 出头，存档里的世界已运行到五十万刻。
        var run = new AttemptRun(collector);
        run.begin(DIG, 100, 500);
        run.advance(500);
        world[0] = 500_001;
        run.advance(501);
        world[0] = 500_002;
        run.finish(502, AttemptEnd.DONE, "");
        var row = history.snapshot().getFirst();
        assertEquals(500_000, row.decisionTick());
        assertEquals(500_000, row.startedTick());
        assertEquals(500_002, row.completedTick());
        assertEquals(2, row.activeTicks());
        assertEquals(2, row.includedTicks());
        assertEquals(2, row.elapsedTicks());
        var baseline = List.of(new AttemptAtom(1, CostAmount.time(100), AttemptEnd.DONE));
        // 预测按世界刻判断年龄：刚确认的样本立刻可用，回档到它之前则不算未来。
        assertTrue(history.predict(DIG, 100, baseline, 500_003).weight() > 0);
        assertEquals(0, history.predict(DIG, 100, baseline, 500_000).weight(), 1e-12);
    }

    @Test
    void 重启换端与回档不改旧完成刻_合并与窗口按完成刻保留() {
        var old = new ActionAttempt("a", "", "", DIG, 100, 499_000, 499_000, 499_500, 500, 500, 500, 0,
                CostAmount.time(500), AttemptEnd.DONE, "", true, 499_500, Map.of(), null, "", -1,
                "", Set.of());
        var next = new ActionAttempt("b", "", "", DIG, 100, 500_000, 500_000, 500_100, 100, 100, 100, 0,
                CostAmount.time(100), AttemptEnd.DONE, "", true, 500_100, Map.of(), null, "", -1,
                "", Set.of());
        // 客户端与服务端各自按世界运行刻记下同一趟，调度刻不同也不影响合并后的顺序与去重。
        var merged = ActionExperience.merge(List.of(old), List.of(next));
        assertEquals(List.of(old, next), merged);
        assertEquals(merged, ActionExperience.merge(List.of(next), List.of(old)));
        var history = new ActionExperience(() -> 500_200, () -> {}, new ExperienceModel());
        history.restore(merged);
        assertEquals(499_500, history.snapshot().getFirst().completedTick());
        var baseline = List.of(new AttemptAtom(1, CostAmount.time(100), AttemptEnd.DONE));
        // 回档到 b 还没发生的时刻，a 仍能参与预测，b 作为未来读数被排除。
        var view = history.predict(DIG, 100, baseline, 499_700);
        assertEquals(1, view.matched());
        assertEquals(Math.pow(.5, 200.0 / 24_000), view.weight(), 1e-12);
        // 旧样本原样读入，不重定年。
        assertEquals(499_000, history.snapshot().getFirst().decisionTick());
    }
}
