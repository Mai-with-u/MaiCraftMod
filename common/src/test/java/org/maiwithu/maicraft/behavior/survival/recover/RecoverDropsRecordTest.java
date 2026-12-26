// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.survival.recover;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;

import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.experience.ActionAttempt;
import org.maiwithu.maicraft.behavior.experience.ActionExperience;
import org.maiwithu.maicraft.behavior.experience.AttemptCollector;
import org.maiwithu.maicraft.behavior.experience.AttemptEnd;
import org.maiwithu.maicraft.behavior.experience.AttemptLog;
import org.maiwithu.maicraft.behavior.experience.ExperienceMode;
import org.maiwithu.maicraft.behavior.experience.ExperienceModel;
import org.maiwithu.maicraft.behavior.inventory.drops.PicksUpDrops;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.kernel.task.TickResult;

/** 回去捡东西的旁路记录：跑回、捡完、过期中止各记一笔确认终态，不改路线与拾取规则。 */
class RecoverDropsRecordTest {
    private static final LostItemsNeed.Death DEATH = new LostItemsNeed.Death(10, 64, 10, "minecraft:overworld", 0, 3);

    private static final class Ticks implements TickContext {
        long tick = -1;
        @Override public long gameTick() { return tick; }
        @Override public PlayerContext player() { return null; }
    }

    private static RecoverDropsTask.Moves moves() {
        return new RecoverDropsTask.Moves() {
            @Override public Action runTo(double x, double y, double z) {
                return new Action() {
                    @Override public ActionStatus tick(TickContext context) { return ActionStatus.done(); }
                    @Override public String describe() { return "跑回"; }
                };
            }
            @Override public PicksUpDrops drops() {
                return new PicksUpDrops() {
                    @Override public Set<Integer> nearby() { return Set.of(); }
                    @Override public Action pickUpNewSince(Set<Integer> before) {
                        return new Action() {
                            @Override public ActionStatus tick(TickContext context) { return ActionStatus.done(); }
                            @Override public String describe() { return "捡起"; }
                        };
                    }
                };
            }
            @Override public double[] selfPosition(TickContext context) { return new double[] {10, 64, 10}; }
            @Override public int carriedStacks(TickContext context) { return 3; }
        };
    }

    private static ActionAttempt run(ActionExperience history, RecoverDropsTask attempts, Ticks ticks) {
        RecoverDropsTask task = attempts;
        task.start(ticks);
        for (int i = 0; i < 20; i++) {
            ticks.tick = i;
            if (task.tick(ticks) instanceof TickResult.Finished) break;
        }
        return history.snapshot().getFirst();
    }

    @Test
    void 捡完记达成_过期记受阻_同一趟只留一份() {
        long[] now = {0};
        var history = new ActionExperience(() -> now[0], () -> {}, new ExperienceModel());
        var collector = new AttemptCollector(history, AttemptLog.NONE, () -> now[0], ExperienceMode.APPLY);
        var done = run(history, new RecoverDropsTask(DEATH, 1000, moves(), collector), new Ticks());
        assertEquals(AttemptEnd.DONE, done.end());
        assertEquals("recover_drops", done.key().task());
        assertTrue(done.key().area().contains("10/64/10"));
        assertTrue(done.cost().ticks() > 0);
        var second = new ActionExperience(() -> 0L, () -> {}, new ExperienceModel());
        var secondCollector = new AttemptCollector(second, AttemptLog.NONE, () -> 0L, ExperienceMode.APPLY);
        var expired = run(second, new RecoverDropsTask(DEATH, 1, moves(), secondCollector), new Ticks());
        assertEquals(AttemptEnd.BLOCKED, expired.end(), "东西快消失就收场，不能记成完整找回");
        assertEquals(1, second.size());
    }
}
