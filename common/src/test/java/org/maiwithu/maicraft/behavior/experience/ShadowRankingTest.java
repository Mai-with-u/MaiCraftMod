// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.experience;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

/** 影子排名只读同批既有候选，冷启动保留原序，有证据后按联合风险评分稳定重排。 */
class ShadowRankingTest {
    private static final AttemptKey KEY_A = new AttemptKey("地面", "获取", "箱子", "手", "平原");
    private static final AttemptKey KEY_B = new AttemptKey("地面", "获取", "合成", "手", "平原");

    private static ShadowRanking.Candidate candidate(String id, AttemptKey key, double raw,
                                                     AttemptAtom... baseline) {
        return new ShadowRanking.Candidate(id, key, raw, List.of(baseline));
    }

    private static ShadowRanking.Candidate done(String id, AttemptKey key, double raw) {
        return candidate(id, key, raw, new AttemptAtom(1, CostAmount.time(raw), AttemptEnd.DONE));
    }

    private static ShadowRanking.Goal goal(double risk) {
        return new ShadowRanking.Goal(ResourcePrices.timeOnly(), 0, 0, 1000, 0, .9, risk);
    }

    private static ActionAttempt sample(String id, AttemptKey key, double raw, double ticks, long completed) {
        return new ActionAttempt(id, key, raw, 0, completed - 10, completed, 10,
                CostAmount.time(ticks), AttemptEnd.DONE, "");
    }

    @Test
    void 冷启动没有证据时保持原序_即使基线报价不同也不擅自重排() {
        var history = new ActionExperience();
        var ranking = ShadowRanking.rank(history, 1000,
                List.of(done("a", KEY_A, 90), done("b", KEY_B, 40)), goal(.3));
        assertEquals(List.of("a", "b"), ranking.original().stream().map(ShadowRanking.Scored::id).toList());
        assertEquals(ranking.original(), ranking.shadow());
        assertFalse(ranking.changed());
    }

    @Test
    void 有证据后慢候选降位_同分沿原序_影子结果不改历史() {
        var history = new ActionExperience();
        history.observe(sample("old", KEY_A, 60, 300, 100));
        int before = history.size();
        var ranking = ShadowRanking.rank(history, 24_100,
                List.of(done("a", KEY_A, 60), done("b", KEY_B, 60)), goal(0));
        assertEquals(List.of("a", "b"), ranking.original().stream().map(ShadowRanking.Scored::id).toList());
        assertEquals(List.of("b", "a"), ranking.shadow().stream().map(ShadowRanking.Scored::id).toList());
        assertTrue(ranking.changed());
        assertEquals(before, history.size());
        assertEquals(0, ranking.shadow().getFirst().weight(), 1e-12);
        assertEquals(0, ranking.shadow().getFirst().matched());
        assertEquals(.5, ranking.original().getFirst().weight(), 1e-12);
    }

    @Test
    void 只有部分候选有证据时未试过的按先验比较_慢尝试不会挡住未试候选() {
        var history = new ActionExperience();
        history.observe(sample("old", KEY_A, 60, 300, 100));
        var partial = ShadowRanking.rank(history, 24_100,
                List.of(done("a", KEY_A, 60), done("b", KEY_B, 60)), goal(0));
        assertEquals(List.of("b", "a"), partial.shadow().stream().map(ShadowRanking.Scored::id).toList());
        assertTrue(partial.changed());
        assertTrue(partial.original().getFirst().weight() > 0);
        assertEquals(0, partial.original().getLast().weight(), 1e-12);
    }

    @Test
    void 尾部风险权重改变排序_同值并列保持原优先级() {
        var history = new ActionExperience();
        history.observe(sample("old", KEY_A, 60, 30, 100));
        var risky = candidate("risky", KEY_A, 60,
                new AttemptAtom(.9, CostAmount.time(30), AttemptEnd.DONE),
                new AttemptAtom(.1, CostAmount.time(180), AttemptEnd.BLOCKED));
        var steady = done("steady", KEY_B, 60);
        var noRisk = ShadowRanking.rank(history, 1000, List.of(risky, steady), goal(0));
        assertEquals("risky", noRisk.original().getFirst().id());
        assertEquals("risky", noRisk.shadow().getFirst().id());
        var withRisk = ShadowRanking.rank(history, 1000, List.of(risky, steady), goal(.3));
        assertEquals("steady", withRisk.shadow().getFirst().id());
        assertTrue(withRisk.changed());
        var tie = ShadowRanking.rank(history, 1000,
                List.of(done("a", KEY_B, 60), done("b", KEY_B, 60)), goal(.3));
        assertEquals(List.of("a", "b"), tie.shadow().stream().map(ShadowRanking.Scored::id).toList());
        assertFalse(tie.changed());
    }

    @Test
    void 候选为空或缺基线被拒绝() {
        var history = new ActionExperience();
        assertThrows(IllegalArgumentException.class, () -> ShadowRanking.rank(history, 0, List.of(), goal(0)));
        assertThrows(IllegalArgumentException.class,
                () -> new ShadowRanking.Candidate("x", KEY_A, 10, List.of()));
        assertThrows(IllegalArgumentException.class,
                () -> new ShadowRanking.Goal(ResourcePrices.timeOnly(), 0, 0, 0, 0, 1, 0));
        var ranking = ShadowRanking.rank(history, 0, List.of(done("a", KEY_A, 10)), goal(0));
        assertEquals(1, ranking.original().size());
        assertFalse(ranking.changed());
    }
}
