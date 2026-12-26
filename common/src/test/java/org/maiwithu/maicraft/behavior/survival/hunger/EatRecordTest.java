// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.survival.hunger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.experience.ActionAttempt;
import org.maiwithu.maicraft.behavior.experience.ActionExperience;
import org.maiwithu.maicraft.behavior.experience.AttemptCollector;
import org.maiwithu.maicraft.behavior.experience.AttemptEnd;
import org.maiwithu.maicraft.behavior.experience.AttemptLog;
import org.maiwithu.maicraft.behavior.experience.ExperienceMode;
import org.maiwithu.maicraft.behavior.experience.ExperienceModel;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.kernel.task.TickResult;

/** 吃饭旁路记录：吃上一口记达成与实际刻数，临时任务结果不改主任务，也不假装观察到饱食度细节。 */
class EatRecordTest {
    private static final class Ticks implements TickContext {
        long tick;
        @Override public long gameTick() { return tick; }
        @Override public PlayerContext player() { return null; }
    }

    @Test
    void 找面包两百刻后吃四十刻只把四十刻归给进食() {
        Ticks ticks = new Ticks();
        var history = new ActionExperience(() -> ticks.tick, () -> {}, new ExperienceModel());
        var collector = new AttemptCollector(history, AttemptLog.NONE, () -> ticks.tick, ExperienceMode.APPLY);
        var empty = new HungerNeed.Facts(3, false, 0);
        var carrying = new HungerNeed.Facts(3, true, 0);
        var full = new HungerNeed.Facts(18, false, 5);
        // 在最后一刻才取到面包，再过四十刻才确认吃完。
        int[] elapsed = {0};
        HungerNeed.ReadsFacts reader = ctx -> elapsed[0] < 200 ? empty : elapsed[0] < 240 ? carrying : full;
        var moves = new EatSoonTask.FoodMoves() {
            @Override public Action eating(HungerNeed.Facts facts) {
                return elapsed[0] < 200 ? null : until(240);
            }
            @Override public Action fetching(long budgetTicks) { return until(200); }
            private Action until(int end) {
                return new Action() {
                    @Override public ActionStatus tick(TickContext ctx) {
                        return ++elapsed[0] == end ? ActionStatus.done() : ActionStatus.running();
                    }
                    @Override public String describe() { return "找吃的再吃"; }
                };
            }
        };
        var task = new EatSoonTask(moves, reader, (kind, message) -> {}, empty, new HungerBout(),
                EatSoonTask.DEFAULT_FETCH_BUDGET_TICKS, collector);
        task.start(ticks);
        for (ticks.tick = 1; ticks.tick <= 260; ticks.tick++) {
            if (task.tick(ticks) instanceof TickResult.Finished) break;
        }
        assertEquals(240, elapsed[0]);
        assertEquals(1, history.size());
        assertEquals(40, history.snapshot().getFirst().cost().ticks());
    }

    @Test
    void 吃上一口按真实推进记一份达成_回血不抹去之前战斗掉血_两者分开记() {
        var history = new ActionExperience(() -> 10L, () -> {}, new ExperienceModel());
        var collector = new AttemptCollector(history, AttemptLog.NONE, () -> 10L, ExperienceMode.APPLY);
        HungerNeed.Facts hungry = new HungerNeed.Facts(3, true, 0);
        HungerNeed.Facts full = new HungerNeed.Facts(18, false, 5);
        HungerNeed.ReadsFacts reader = new HungerNeed.ReadsFacts() {
            private int reads;
            @Override public HungerNeed.Facts read(TickContext context) {
                return reads++ == 0 ? hungry : full;
            }
        };
        EatSoonTask.FoodMoves moves = new EatSoonTask.FoodMoves() {
            @Override public Action eating(HungerNeed.Facts facts) {
                return new Action() {
                    @Override public ActionStatus tick(TickContext context) { return ActionStatus.done(); }
                    @Override public String describe() { return "吃一口"; }
                };
            }
            @Override public Action fetching(long budgetTicks) { return null; }
        };
        var task = new EatSoonTask(moves, reader, (kind, message) -> {}, hungry, new HungerBout(),
                EatSoonTask.DEFAULT_FETCH_BUDGET_TICKS, collector);
        Ticks ticks = new Ticks();
        task.start(ticks);
        for (int i = 0; i < 10; i++) {
            ticks.tick = i;
            if (task.tick(ticks) instanceof TickResult.Finished) break;
        }
        assertEquals(1, history.size());
        ActionAttempt row = history.snapshot().getFirst();
        assertEquals(AttemptEnd.DONE, row.end());
        assertEquals("eat", row.key().task());
        assertTrue(row.cost().ticks() > 0);
    }
}
