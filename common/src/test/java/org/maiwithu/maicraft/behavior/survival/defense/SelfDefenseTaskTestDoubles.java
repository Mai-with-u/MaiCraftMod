// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.survival.defense;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.UUID;
import java.util.function.Supplier;

import net.minecraft.world.entity.Entity;
import org.maiwithu.maicraft.behavior.combat.BattleMoves;
import org.maiwithu.maicraft.behavior.combat.CombatSenses;
import org.maiwithu.maicraft.behavior.combat.Footwork;
import org.maiwithu.maicraft.behavior.combat.ThreatAssessment;
import org.maiwithu.maicraft.behavior.combat.WeaponChoice;
import org.maiwithu.maicraft.behavior.navigation.goal.GoalCompiler;
import org.maiwithu.maicraft.behavior.travel.TravelFakes;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.event.TaskEvent;
import org.maiwithu.maicraft.kernel.event.TaskEventSink;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.kernel.task.TickResult;

/** 自卫任务测试（SelfDefenseTaskTest）的离线替身：感知、招式、事件与推刻工具都从这里拿。 */
final class SelfDefenseTaskTestDoubles {

    record Tick(long gameTick) implements TickContext {
        @Override public PlayerContext player() {
            return null;
        }
    }

    static final class Senses implements CombatSenses {
        List<Threat> threats = new ArrayList<>();
        List<Attacker> attackers = new ArrayList<>();
        double health = 20;

        @Override public List<Threat> threats(TickContext context, double radius) {
            return threats.stream().filter(threat -> threat.distance() <= radius).toList();
        }

        @Override public List<Attacker> recentAttackers(TickContext context) { return attackers; }

        @Override public CombatProfile profile(TickContext context) {
            return new CombatProfile(health, 0, Optional.of(new WeaponChoice.Picked("minecraft:iron_sword",
                    WeaponChoice.Weapon.MELEE)), 4);
        }

        @Override public Entity entityById(TickContext context, int entityId) { return null; }
    }

    static final class Moves implements BattleMoves {
        final double[] at = {0, 64, 0};
        int strikes;
        int walks;
        ActionStatus walkStatus = ActionStatus.progressed();
        /** 四面都是墙：哪边都迈不出去，脚只能站着——卡住收场的测试用它把移动进展也掐掉。 */
        boolean blockedGround;
        /** 出手动作的状态来源：默认一挥就中，卡住收场的测试换成一直挥不出去。 */
        Supplier<ActionStatus> strikeStatus = () -> {
            strikes++;
            return ActionStatus.done();
        };
        /** 交给寻路的第一段：撤离往哪跑看它。 */
        GoalCompiler.Compiled firstWalk;
        /** 下一趟寻路照这段脚本演（长路，脚位逐刻挪一格、路上只说「还在走」）。 */
        TravelFakes.ScriptedWalk nextWalkScript;
        /** 此刻背包里箭的只数；测试摆，-1 为读不到。 */
        int arrows = -1;

        @Override public OptionalInt arrowsCarried(TickContext context) {
            return arrows < 0 ? OptionalInt.empty() : OptionalInt.of(arrows);
        }

        @Override public Action strike(TickContext context, int entityId) {
            return new Fixed(strikeStatus);
        }

        @Override public Action shoot(TickContext context, int entityId) { return new Fixed(ActionStatus::running); }
        @Override public boolean canShoot(TickContext context) { return false; }
        @Override public boolean hasMeleeWeapon(TickContext context) { return true; }
        @Override public int ticksToReady(TickContext context) { return 0; }
        @Override public void guard(TickContext context, double distance, boolean aboutToStrike) {}
        @Override public void lowerGuard() {}
        @Override public Footwork.Ground ground(TickContext context) {
            return blockedGround ? (dx, dz) -> Footwork.Footing.BLOCKED : (dx, dz) -> Footwork.Footing.FLAT;
        }
        @Override public void step(TickContext context, int faceEntityId, Footwork.Step step) {}

        /** 下一趟寻路照这段脚本演（悬在半空、落地、长路脚位）；为 null 时按 walkStatus 回。 */
        Action nextWalk;

        @Override public Action walk(GoalCompiler.Compiled goal) {
            walks++;
            if (firstWalk == null) firstWalk = goal;
            if (nextWalk != null) {
                Action walk = nextWalk;
                nextWalk = null;
                return walk;
            }
            if (nextWalkScript != null) {
                Action walk = nextWalkScript;
                nextWalkScript = null;
                return walk;
            }
            return new Fixed(() -> walkStatus);
        }

        @Override public double[] selfPosition(TickContext context) { return at.clone(); }
        @Override public boolean standable(TickContext context, int x, int y, int z) { return true; }
        /** 主手此刻拿的：空手时和生产实现一样报"空手"。 */
        String mainHand = "minecraft:iron_sword";
        @Override public String mainHand(TickContext context) { return mainHand; }
    }

    record Fixed(Supplier<ActionStatus> status) implements Action {
        @Override public ActionStatus tick(TickContext context) { return status.get(); }
        @Override public String describe() { return "替身"; }
    }

    static final class Events implements TaskEventSink {
        final List<String> messages = new ArrayList<>();

        @Override public void publish(TaskEvent.Kind kind, String message) {
            messages.add(kind + " " + message);
        }
    }

    /** 东边 x 格处、看得见、亮着攻击标记的僵尸。 */
    static CombatSenses.Threat zombie(int id, double x, double distance) {
        return new CombatSenses.Threat(id, UUID.randomUUID(), "minecraft:zombie", x, 64, 0, distance,
                ThreatAssessment.Kind.MELEE, false, true, true);
    }

    /** 东边 x 格处、刚打过角色的另一位玩家。 */
    static CombatSenses.Threat player(int id, UUID uuid, double x) {
        return new CombatSenses.Threat(id, uuid, "minecraft:player", x, 64, 0, Math.abs(x),
                ThreatAssessment.Kind.PLAYER, false, true, false, 0.3, Math.abs(x) - 0.3, Math.abs(x) < 3.3, 3.3, false);
    }

    static TickResult run(SelfDefenseTask task, long from, long until) {
        TickResult result = null;
        for (long tick = from; tick < until; tick++) {
            result = task.tick(new Tick(tick));
            if (result instanceof TickResult.Finished) return result;
        }
        return result;
    }
}
