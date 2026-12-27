// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.experience;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

/** 尝试记录与推进归属：只在动手后落一笔、暂停不累计、重复结算只出一份、幂等合并与关闭档。 */
class AttemptRecordingTest {
    private static final AttemptKey KEY = new AttemptKey("地面", "采集", "手挖", "手", "平原");

    @Test
    void 推进栈给祖先记包含刻给最深执行者记独占刻_同刻重复和回退序号被拒绝() {
        var clock = new WorkClock();
        clock.advance(1, "整趟", "备料");
        clock.advance(2, "整趟", "备料", "换手");
        clock.advance(900, "进食");
        clock.advance(1020, "整趟");
        clock.parallel("整趟", 40);
        assertEquals(3, clock.included("整趟"));
        assertEquals(1, clock.exclusive("整趟"));
        assertEquals(1, clock.exclusive("备料"));
        assertEquals(40, clock.parallel("整趟"));
        assertEquals(clock.included("整趟"),
                clock.exclusive("整趟") + clock.exclusive("备料") + clock.exclusive("换手"));
        assertThrows(IllegalArgumentException.class, () -> clock.advance(1020, "再次"));
        assertThrows(IllegalArgumentException.class, () -> clock.advance(1021, "重复", "重复"));
    }

    @Test
    void 未动手不记录_暂停不计时_重复结算只交一份且同编号重传不增加记录() {
        long[] now = {100};
        var history = new ActionExperience(() -> now[0], () -> {}, new ExperienceModel());
        var logged = new ArrayList<ActionAttempt>();
        var collector = new AttemptCollector(history, logged::add, () -> now[0], ExperienceMode.APPLY);
        var idle = collector.begin("", "", KEY, 100, 10);
        assertTrue(idle.finish(20, CostAmount.time(5), AttemptEnd.DONE, "").isEmpty());
        assertEquals(0, history.size());

        var tracker = collector.begin("", "", KEY, 100, 10);
        tracker.start(10);
        tracker.advance(11, true);
        tracker.advance(12, true);
        tracker.pause();
        tracker.advance(13, true);
        tracker.resume(14);
        tracker.advance(14, false);
        // 世界运行刻往前走了十刻，完成时刻和经过时长都按它算，任务调度刻只决定哪一刻算一次推进。
        now[0] = 110;
        var first = tracker.finish(20, new CostAmount(3, 2, 1, 4, Map.of("minecraft:stone", 1.0)),
                AttemptEnd.BLOCKED, "blocked");
        assertTrue(first.isPresent());
        assertTrue(tracker.finish(21, CostAmount.time(99), AttemptEnd.DONE, "").isEmpty());
        assertEquals(1, history.size());
        var saved = first.get();
        assertEquals(2, saved.activeTicks());
        assertEquals(3, saved.includedTicks());
        assertEquals(10, saved.elapsedTicks());
        assertEquals(110, saved.completedTick());
        assertEquals(100, saved.startedTick());
        assertEquals(AttemptEnd.BLOCKED, saved.end());
        assertEquals(4, saved.cost().wear(), 1e-12);
        assertFalse(history.observe(saved));
        assertThrows(IllegalArgumentException.class, () -> history.observe(new ActionAttempt(
                saved.id(), KEY, 100, 10, 10, 20, 3, CostAmount.time(99), AttemptEnd.DONE, "")));
        assertEquals(1, logged.size());
    }

    @Test
    void 主动取消与未知留档但不进训练分布_关闭档不采集不写诊断() {
        var count = new int[1];
        long[] now = {500};
        var history = new ActionExperience(() -> now[0], () -> count[0]++, new ExperienceModel());
        var collector = new AttemptCollector(history, AttemptLog.NONE, () -> now[0], ExperienceMode.OBSERVE);
        var tracker = collector.begin("", "", KEY, 200, 100);
        tracker.start(100);
        tracker.advance(101, true);
        tracker.finish(110, CostAmount.time(1), AttemptEnd.CANCELLED, "user_cancelled");
        var cancelled = history.snapshot().getFirst();
        assertTrue(cancelled.cancelled());
        assertEquals(0, history.predictNow(KEY, 200,
                List.of(new AttemptAtom(1, CostAmount.time(200), AttemptEnd.DONE))).weight(), 1e-12);
        assertEquals(1.0, history.predictNow(KEY, 200,
                List.of(new AttemptAtom(1, CostAmount.time(200), AttemptEnd.DONE))).excludedWeight(), 1e-12);
        history.observe(new ActionAttempt("kept", KEY, 200, 100, 101, 112, 1,
                CostAmount.time(5), AttemptEnd.DONE, ""));
        assertTrue(history.predictNow(KEY, 200,
                List.of(new AttemptAtom(1, CostAmount.time(200), AttemptEnd.DONE))).weight() > 0);
        assertEquals(2, count[0]);
        var off = AttemptCollector.disabled();
        assertFalse(off.enabled());
        assertFalse(off.begin("", "", KEY, 100, 1).active());
        assertTrue(off.begin("", "", KEY, 100, 1).finish(10, CostAmount.time(1),
                AttemptEnd.DONE, "").isEmpty());
    }

    @Test
    void 合并按编号去重拒绝冲突且与顺序无关_窗口按完成刻保留最近记录() {
        var runs = new ActionExperience();
        var saved = new ArrayList<ActionAttempt>();
        for (int i = 0; i < 300; i++) {
            saved.add(new ActionAttempt("id-" + i, KEY, 100, 0, i + 1, i + 2, 1,
                    CostAmount.time(10 + i), AttemptEnd.DONE, ""));
        }
        var left = new ArrayList<>(saved.subList(0, 160));
        var right = new ArrayList<>(saved.subList(160, 300));
        var merged = ActionExperience.merge(left, right);
        assertEquals(ActionExperience.MAX_PER_KEY, merged.size());
        assertEquals("id-172", merged.getFirst().id());
        assertEquals("id-299", merged.getLast().id());
        assertEquals(merged, ActionExperience.merge(right, left));
        assertEquals(merged, ActionExperience.merge(merged, merged));
        var conflict = new ActionAttempt("id-0", KEY, 100, 0, 1, 2, 1,
                CostAmount.time(999), AttemptEnd.DONE, "");
        assertThrows(IllegalArgumentException.class,
                () -> ActionExperience.merge(List.of(saved.getFirst()), List.of(conflict)));
        runs.restore(merged);
        assertEquals(merged, runs.snapshot());
        assertEquals(0, new ActionExperience().snapshot().size());
    }

    @Test
    void 回档读数同编号不同内容被拒绝_同内容重复只留一笔() {
        var runs = new ActionExperience();
        var one = new ActionAttempt("id-0", KEY, 100, 0, 1, 2, 1,
                CostAmount.time(10), AttemptEnd.DONE, "");
        var repeat = new ActionAttempt("id-0", KEY, 100, 0, 1, 2, 1,
                CostAmount.time(10), AttemptEnd.DONE, "");
        var conflict = new ActionAttempt("id-0", KEY, 100, 0, 1, 2, 1,
                CostAmount.time(999), AttemptEnd.DONE, "");
        runs.restore(List.of(one, repeat));
        assertEquals(1, runs.size());
        assertThrows(IllegalArgumentException.class, () -> runs.restore(List.of(one, conflict)));
    }

    @Test
    void 尝试记录的时间与优先级字段校验_负代价和非有限值被拒绝() {
        assertThrows(IllegalArgumentException.class, () -> new ActionAttempt("x", KEY, 100, 10, 5, 20, 1,
                CostAmount.time(1), AttemptEnd.DONE, ""));
        assertThrows(IllegalArgumentException.class, () -> new ActionAttempt("x", KEY, 100, 0, 10, 9, 1,
                CostAmount.time(1), AttemptEnd.DONE, ""));
        assertThrows(IllegalArgumentException.class, () -> new ActionAttempt("x", "", "", KEY, 100, 0, 10, 20,
                5, 1, 10, 0, CostAmount.time(1), AttemptEnd.DONE, "", true, 20, Map.of(), null, "", -1, "",
                Set.of()));
        assertThrows(IllegalArgumentException.class, () -> new CostAmount(-1, 0, 0, 0, Map.of()));
        assertThrows(IllegalArgumentException.class, () -> new CostAmount(0, 0, 0, 0,
                Map.of("minecraft:stone", -1.0)));
        assertThrows(IllegalArgumentException.class, () -> ExperienceMode.parse("maybe"));
    }
}
