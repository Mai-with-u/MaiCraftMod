// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.combat;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

import net.minecraft.world.entity.Entity;
import org.maiwithu.maicraft.behavior.navigation.goal.GoalCompiler;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;

/** 战斗引擎测试（BattleTest）的离线替身与搭台：感知、走位与出手、敌人摆位、名册与组装好的战斗都从这里拿。 */
class BattleTestDoubles {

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

        @Override public List<Attacker> recentAttackers(TickContext context) {
            return attackers;
        }

        @Override public Optional<Threat> living(TickContext context, int entityId) {
            return threats.stream().filter(threat -> threat.entityId() == entityId).findFirst();
        }

        @Override public CombatProfile profile(TickContext context) {
            return new CombatProfile(health, 0, Optional.of(new WeaponChoice.Picked("minecraft:iron_sword",
                    WeaponChoice.Weapon.MELEE)), 4);
        }

        @Override public Entity entityById(TickContext context, int entityId) {
            return null;
        }
    }

    static final class Moves implements BattleMoves {
        boolean bow;
        int strikes;
        int shots;
        final List<Footwork.Step> steps = new ArrayList<>();
        final List<GoalCompiler.Compiled> walks = new ArrayList<>();
        ActionStatus walkStatus = ActionStatus.progressed();
        BattleMoves.Posture posture = BattleMoves.Posture.GROUNDED;
        /** 离下一刀还差几刻；0 即够格。 */
        int ticks;
        /** 目标身上的受击红闪还剩几刻。 */
        int hurtFlash;
        /** 最后一次举盾时说的"要出手了、盾放下"；没叫过为 null。 */
        Boolean guardStrike;
        boolean canPillar;
        int pillars;
        /** 出手被拒（原生攻击没得到确认）。 */
        boolean rejecting;
        /** 交互入口被上一下举盾占着：出手抛"还在等确认"。 */
        boolean busy;
        int keptAim;
        int lowered;
        /** 换武器还要几刻换完；开始换的次数；真收尾的次数。 */
        int swapTicks;
        int armStarts;
        int armStops;
        /** 起跳、上升时镜头压在出手点上的次数；准星在不在它身上；出手一直没结果（还在瞄、还在等充能）。 */
        int aimedStrike;
        boolean crosshair;
        boolean strikeHangs;

        @Override public void arm(TickContext context, double distance) {
            if (swapTicks > 0 || distance <= 4) return;
            armStarts++;
            swapTicks = 3;
        }

        @Override public boolean finishArming(TickContext context) {
            if (swapTicks <= 0) return false;
            swapTicks--;
            return true;
        }

        @Override public void stopArming() {
            armStops++;
            swapTicks = 0;
        }

        @Override public void stepAimingStrike(TickContext context, int entityId, Footwork.Step step) {
            aimedStrike++;
            steps.add(step);
        }

        @Override public boolean crosshairOn(TickContext context, int entityId) { return crosshair; }

        @Override public void stepKeepingAim(TickContext context, Footwork.Step step) {
            keptAim++;
            steps.add(step);
        }

        @Override public boolean canPillar(TickContext context) { return canPillar; }

        @Override public Action pillarUp(TickContext context) {
            pillars++;
            return new Instant(ActionStatus::done);
        }

        @Override public BattleMoves.Posture posture(TickContext context) { return posture; }

        /** 摆一个姿势，并给出离下一刀还差几刻。 */
        void pose(boolean onGround, boolean falling, boolean canJump, int ticksToReady) {
            posture = new BattleMoves.Posture(onGround, falling, canJump);
            ticks = ticksToReady;
        }

        @Override public Action strike(TickContext context, int entityId) {
            return new Instant(() -> {
                // 交互入口被举盾占着：出手动作在内部按"本刻没轮到"等待，回 Running 不抛错。
                if (busy) return ActionStatus.running();
                if (strikeHangs) return ActionStatus.running();
                strikes++;
                return rejecting ? ActionStatus.failed(Problem.of(Problem.Kind.REFUSED_BY_GAME, "没确认"))
                        : ActionStatus.done();
            });
        }

        @Override public Action shoot(TickContext context, int entityId) {
            return new Instant(() -> {
                shots++;
                return ActionStatus.running();
            });
        }

        @Override public boolean canShoot(TickContext context) { return bow; }
        @Override public boolean hasMeleeWeapon(TickContext context) { return true; }
        @Override public int ticksToReady(TickContext context) { return ticks; }
        @Override public void guard(TickContext context, double distance, boolean aboutToStrike) {
            guardStrike = aboutToStrike;
        }
        @Override public int hurtFlashTicks(TickContext context, int entityId) { return hurtFlash; }
        @Override public void lowerGuard() { lowered++; }
        @Override public Footwork.Ground ground(TickContext context) { return (dx, dz) -> Footwork.Footing.FLAT; }
        @Override public void step(TickContext context, int faceEntityId, Footwork.Step step) { steps.add(step); }

        /** 下一趟寻路照这段脚本演（悬在半空、落地）；为 null 时按 walkStatus 回。 */
        Action nextWalk;

        @Override public Action walk(GoalCompiler.Compiled goal) {
            walks.add(goal);
            if (nextWalk != null) {
                Action walk = nextWalk;
                nextWalk = null;
                return walk;
            }
            return new Instant(() -> walkStatus);
        }

        @Override public double[] selfPosition(TickContext context) { return new double[] {0, 64, 0}; }
        @Override public boolean standable(TickContext context, int x, int y, int z) { return true; }
        @Override public String mainHand(TickContext context) { return "minecraft:iron_sword"; }

        Footwork.Step lastStep() {
            return steps.get(steps.size() - 1);
        }
    }

    record Instant(Supplier<ActionStatus> status) implements Action {
        @Override public ActionStatus tick(TickContext context) { return status.get(); }
        @Override public String describe() { return "替身"; }
    }

    /** 在东边 x 格处、看得见、亮着攻击标记的僵尸。 */
    static CombatSenses.Threat zombie(int id, double x) {
        return new CombatSenses.Threat(id, UUID.randomUUID(), "minecraft:zombie", x, 64, 0, Math.abs(x),
                ThreatAssessment.Kind.MELEE, false, true, true, 0.3, Math.max(0, Math.abs(x) - 0.3),
                Math.abs(x) < 1.43, 2.02, false);
    }

    /** 在东边 x 格处的僵尸：看不看得见、亮没亮攻击标记由调用方定。 */
    static CombatSenses.Threat zombie(int id, double x, boolean visible, boolean aggressive) {
        return new CombatSenses.Threat(id, new UUID(0, id), "minecraft:zombie", x, 64, 0, Math.abs(x),
                ThreatAssessment.Kind.MELEE, false, visible, aggressive, 0.3, Math.max(0, Math.abs(x) - 0.3),
                Math.abs(x) < 1.43, 2.02, false);
    }

    /** 在东边 x 格处、看得见的另一位玩家：两边交互距离都是 3，他够得着我的中心距是 3.3 格。 */
    static CombatSenses.Threat player(double x) {
        return new CombatSenses.Threat(9, UUID.randomUUID(), "minecraft:player", x, 64, 0, Math.abs(x),
                ThreatAssessment.Kind.PLAYER, false, true, false, 0.3, Math.max(0, Math.abs(x) - 0.3),
                Math.abs(x) < 3.3, 3.3, false);
    }

    static CombatSenses.Threat creeper(double x, boolean armed) {
        return new CombatSenses.Threat(9, UUID.randomUUID(), "minecraft:creeper", x, 64, 0, Math.abs(x),
                ThreatAssessment.Kind.EXPLOSIVE, armed, true, false, 0.3, Math.abs(x) - 0.3, false, 3.0, false);
    }

    /** 自卫的名单：追我的都打。 */
    static final Battlefield.Roster ANYONE_AFTER_ME = (threat, attacker, chasing) -> chasing;

    /** 点名的名单：编号 9 那只要打，哪怕不在敌对列表、不在追。 */
    static final Battlefield.Roster NAMED_ID_NINE = new Battlefield.Roster() {
        @Override public boolean wanted(CombatSenses.Threat threat, boolean attacker, boolean chasing) {
            return false;
        }

        @Override public List<Integer> namedIds() {
            return List.of(9);
        }
    };

    static Battle battle(Senses senses, Moves moves) {
        return new Battle(senses, moves, ANYONE_AFTER_ME, ThreatAssessment.VIGILANCE_RADIUS);
    }
}
