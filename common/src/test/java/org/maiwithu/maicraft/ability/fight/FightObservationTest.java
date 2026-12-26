// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.fight;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.maiwithu.maicraft.ability.fight.FightTaskTestDoubles.Moves;
import static org.maiwithu.maicraft.ability.fight.FightTaskTestDoubles.Targets;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import net.minecraft.world.entity.Entity;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.combat.CombatSenses;
import org.maiwithu.maicraft.behavior.combat.ThreatAssessment;
import org.maiwithu.maicraft.behavior.combat.WeaponChoice;
import org.maiwithu.maicraft.behavior.experience.ActionAttempt;
import org.maiwithu.maicraft.behavior.experience.ActionExperience;
import org.maiwithu.maicraft.behavior.experience.AttemptCollector;
import org.maiwithu.maicraft.behavior.experience.AttemptEnd;
import org.maiwithu.maicraft.behavior.experience.AttemptLog;
import org.maiwithu.maicraft.behavior.experience.CostPart;
import org.maiwithu.maicraft.behavior.experience.ExperienceMode;
import org.maiwithu.maicraft.behavior.experience.ExperienceModel;
import org.maiwithu.maicraft.behavior.survival.SuicideWayOut;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.task.CloseReason;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.kernel.task.TickResult;

/** 战斗旁路记录：累计掉血与箭耗不被之后的回血或捡回抹去，击败之外的安全规则保持原样。 */
class FightObservationTest {
    private record Tick(long gameTick) implements TickContext {
        @Override public PlayerContext player() { return null; }
    }
    private final Targets targets = new Targets();
    private final Moves moves = new Moves();
    private final double[] health = {20};

    private final class Senses implements CombatSenses {
        @Override public List<Threat> threats(TickContext context, double radius) { return List.of(); }
        @Override public List<Attacker> recentAttackers(TickContext context) { return List.of(); }
        @Override public CombatProfile profile(TickContext context) {
            return new CombatProfile(health[0], 10,
                    Optional.of(new WeaponChoice.Picked("minecraft:iron_sword", WeaponChoice.Weapon.MELEE)), 4);
        }
        @Override public Entity entityById(TickContext context, int entityId) { return null; }
        @Override public Optional<Threat> living(TickContext context, int entityId) {
            SeenTargets.Observed now = targets.now;
            if (entityId != 7 || now == null || now.dead()) return Optional.empty();
            return Optional.of(new Threat(7, new UUID(0, 7), "minecraft:zombie", now.x(), now.y(), now.z(),
                    now.distance(), ThreatAssessment.Kind.MELEE, false, now.visible(), false));
        }
    }

    @Test
    void 战斗掉血与箭耗按累计下降记_回血和捡回不抹掉已付出_终态只留一份() {
        long[] now = {0};
        var history = new ActionExperience(() -> now[0], () -> {}, new ExperienceModel());
        var collector = new AttemptCollector(history, AttemptLog.NONE, () -> now[0], ExperienceMode.APPLY);
        var fight = new FightTask(
                new FightInput(List.of("e1"), null, FightInput.DEFAULT_RADIUS, null, Permissions.DEFAULT),
                new Senses(), targets, moves, (target, permissions) -> Optional.empty(),
                SuicideWayOut.NONE, collector);
        targets.now = new SeenTargets.Observed(1, 64, 1, 1.5, false);
        moves.arrows = 5;
        fight.start(new Tick(0));
        for (long t = 0; t < 12; t++) {
            now[0] = t;
            if (t == 3) health[0] = 15;
            if (t == 5) moves.arrows = 3;
            if (t == 7) health[0] = 20;
            if (t == 9) targets.now = new SeenTargets.Observed(1, 64, 1, 1.5, true);
            if (fight.tick(new Tick(t)) instanceof TickResult.Finished finished) {
                assertEquals("DONE", finished.result().status().name(), finished.result().summary());
                break;
            }
        }
        assertEquals(1, history.size(), "一次战斗只留一条确认记录");
        ActionAttempt row = history.snapshot().getFirst();
        assertEquals(AttemptEnd.DONE, row.end());
        assertEquals("named_fight", row.key().task());
        assertEquals(5.0, row.cost().hp(), 1e-9, "之后回满血也不能把掉过的 5 点血抹成零");
        assertEquals(2.0, row.cost().items().get("minecraft:arrow"), 1e-9);
        assertTrue(row.unobserved().containsAll(List.of(CostPart.HUNGER, CostPart.WEAR, CostPart.ITEMS)));
        fight.close(CloseReason.CANCELLED);
        assertEquals(1, history.size(), "重复收场不再交第二份");
    }
}
