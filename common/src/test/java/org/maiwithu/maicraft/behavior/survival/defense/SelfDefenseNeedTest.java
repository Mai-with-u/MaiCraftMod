// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.survival.defense;

import org.maiwithu.maicraft.behavior.combat.CombatSenses;
import org.maiwithu.maicraft.behavior.combat.ThreatAssessment;
import org.maiwithu.maicraft.behavior.combat.WeaponChoice;

import org.junit.jupiter.api.Test;

import org.maiwithu.maicraft.kernel.interrupt.SurvivalNeed;
import org.maiwithu.maicraft.kernel.interrupt.ThreatResponder;
import org.maiwithu.maicraft.kernel.task.Task;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.kernel.task.Urgency;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.minecraft.world.entity.Entity;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.CloseReason;
import org.maiwithu.maicraft.kernel.task.TickResult;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** 被攻击的自卫分流：SOON 报急；怪贴脸、引信点着、血线破升 NOW；主任务自己在打且接得住时让位。 */
class SelfDefenseNeedTest {

    /** 刻号替身。 */
    private record Tick(long gameTick) implements TickContext {
        @Override public PlayerContext player() {
            throw new IllegalStateException("分流测试不碰角色对象");
        }
    }

    /** 感观替身：给固定的威胁、伤害证据与资质。 */
    private record FakeSenses(List<CombatSenses.Threat> threats, List<CombatSenses.Attacker> attackers,
                              CombatSenses.CombatProfile profile) implements CombatSenses {
        @Override public List<CombatSenses.Threat> threats(TickContext context, double radius) { return threats; }

        @Override public List<CombatSenses.Attacker> recentAttackers(TickContext context) { return attackers; }

        @Override public CombatSenses.CombatProfile profile(TickContext context) { return profile; }

        @Override public Entity entityById(TickContext context, int entityId) { return null; }
    }

    /** 什么都不做的任务替身：只占"主任务"这个位置。 */
    private static final Task IDLE_TASK = new Task() {
        @Override public TickResult tick(TickContext context) { return null; }
        @Override public TaskResult close(
                CloseReason reason) { return null; }
        @Override public void pause() {}
        @Override public String describe() { return "占位的任务"; }
    };

    /** 接得住威胁的主任务替身。 */
    private static final Task CONFIDENT_FIGHT = new ConfidentFightTask();

    /** 既是任务，又声明接得住眼前的威胁。 */
    private static final class ConfidentFightTask implements Task, ThreatResponder {
        @Override public boolean confidentAgainstCurrentThreats() { return true; }
        @Override public TickResult tick(TickContext context) { return null; }
        @Override public TaskResult close(
                CloseReason reason) { return null; }
        @Override public void pause() {}
        @Override public String describe() { return "在打的活"; }
    }

    private static final TickContext TICK = new Tick(0);

    private static CombatSenses.CombatProfile profile(double health) {
        return new CombatSenses.CombatProfile(health, 0,
                Optional.of(new WeaponChoice.Picked("minecraft:iron_sword", WeaponChoice.Weapon.MELEE)),
                0);
    }

    /** 看得见角色、亮着攻击标记的僵尸：正冲着她来。 */
    private static CombatSenses.Threat zombie(double distance) {
        return new CombatSenses.Threat(1, UUID.randomUUID(), "minecraft:zombie",
                10, 64, 10, distance, ThreatAssessment.Kind.MELEE, false, true, true);
    }

    private static CombatSenses.Threat skeleton(UUID id, boolean visible, boolean aggressive) {
        return new CombatSenses.Threat(2, id, "minecraft:skeleton",
                10, 58, 10, 12, ThreatAssessment.Kind.RANGED, false, visible, aggressive);
    }

    private static CombatSenses.Threat creeper(double distance, boolean visible) {
        return new CombatSenses.Threat(3, UUID.randomUUID(), "minecraft:creeper",
                10, 64, 10, distance, ThreatAssessment.Kind.EXPLOSIVE, false, visible, false);
    }

    /** 点着引信、看得见的苦力怕。 */
    private static CombatSenses.Threat armedCreeper(double distance) {
        return new CombatSenses.Threat(4, UUID.randomUUID(), "minecraft:creeper",
                10, 64, 10, distance, ThreatAssessment.Kind.EXPLOSIVE, true, true, false);
    }

    private static Urgency urgencyWith(List<CombatSenses.Threat> threats, List<CombatSenses.Attacker> attackers) {
        return new SelfDefenseNeed(new FakeSenses(threats, attackers, profile(20)), null, null).urgency(TICK, null);
    }

    @Test
    void threatenedMeansSoon() {
        SelfDefenseNeed need = new SelfDefenseNeed(
                new FakeSenses(List.of(zombie(5)), List.of(), profile(20)),
                null, null);
        assertEquals(Urgency.SOON, need.urgency(TICK, null));
    }

    @Test
    void lowHealthWhileAttackedMeansNow() {
        // 4 颗心裸奔挨打：折算后的有效血量已在拒战线下，立刻处理。
        SelfDefenseNeed need = new SelfDefenseNeed(
                new FakeSenses(List.of(zombie(5)),
                        List.of(new CombatSenses.Attacker(UUID.randomUUID(), "minecraft:zombie", 0, "被攻击")),
                        profile(6)),
                null, null);
        assertEquals(Urgency.NOW, need.urgency(TICK, CONFIDENT_FIGHT), "血线破了本能说了算，主任务是打仗也让位");
    }

    @Test
    void confidentMainTaskTakesOver() {
        // 主任务自己在打且接得住：SOON 不插。
        SelfDefenseNeed need = new SelfDefenseNeed(
                new FakeSenses(List.of(zombie(5)), List.of(), profile(20)),
                null, null);
        assertNull(need.urgency(TICK, CONFIDENT_FIGHT));
        // 主任务不是打仗的：照插。
        assertEquals(Urgency.SOON, need.urgency(TICK, IDLE_TASK));
    }

    @Test
    void monstersThatAreNotAfterHerDoNotInterrupt() {
        // 脚下矿洞里的骷髅：看不见、没亮攻击标记，也没打过她，干活不被打断。
        UUID underground = UUID.randomUUID();
        assertNull(urgencyWith(List.of(skeleton(underground, false, false)), List.of()));
        // 看得见但在闲逛：同样不打断。
        assertNull(urgencyWith(List.of(skeleton(underground, true, false)), List.of()));
        // 看得见且拉弓瞄着：自卫。
        assertEquals(Urgency.SOON, urgencyWith(List.of(skeleton(underground, true, true)), List.of()));
        // 看不见但十秒内真射中过她：照样自卫。
        assertEquals(Urgency.SOON, urgencyWith(List.of(skeleton(underground, false, false)),
                List.of(new CombatSenses.Attacker(underground, "minecraft:skeleton", 0, "被射中"))));
    }

    @Test
    void aCreeperCloseAndInSightIsDealtWithBeforeItSwells() {
        assertEquals(Urgency.SOON, urgencyWith(List.of(creeper(6, true)), List.of()));
        assertNull(urgencyWith(List.of(creeper(6, false)), List.of()), "墙后的苦力怕不提前动手");
        assertNull(urgencyWith(List.of(creeper(12, true)), List.of()), "8 格外看得见的苦力怕先不管");
    }

    @Test
    void aZombieAboutToHitMeIsHandledNow() {
        // 僵尸贴到它的危险半径（约 2 格）再加一格半以内：马上要挨打，施工停不下来也先顾命。
        assertEquals(Urgency.NOW, urgencyWith(List.of(zombie(3)), List.of()));
        assertEquals(Urgency.SOON, urgencyWith(List.of(zombie(5)), List.of()), "五格外还来得及等手上的活停");
        // 主任务自己在打且接得住：贴脸的它自己处理（同一套走位会退开），不插自卫。
        SelfDefenseNeed need = new SelfDefenseNeed(
                new FakeSenses(List.of(zombie(3)), List.of(), profile(20)), null, null);
        assertNull(need.urgency(TICK, CONFIDENT_FIGHT));
    }

    @Test
    void anArmedCreeperWithinSevenBlocksIsHandledNow() {
        // 引信 1.5 秒就炸：进了 7 格（出了 7 格引信才会熄）立刻躲，不等手上的活。
        assertEquals(Urgency.NOW, urgencyWith(List.of(armedCreeper(6)), List.of()));
        assertEquals(Urgency.SOON, urgencyWith(List.of(armedCreeper(8)), List.of()), "7 格外引信会自己熄");
    }

    @Test
    void attackedDoesNotWaitAfterAFailedDefense() {
        SelfDefenseNeed need = new SelfDefenseNeed(
                new FakeSenses(List.of(), List.of(), profile(20)), null, null);
        assertEquals(false, need.waitsAfterFailure(), "自卫没做成也不缓，下一下挨打照样响应");
    }

    @Test
    void noThreatNoUrgency() {
        SelfDefenseNeed need = new SelfDefenseNeed(
                new FakeSenses(List.of(), List.of(), profile(20)), null, null);
        assertNull(need.urgency(TICK, null));
    }

    /** 给一只带编号与身份的僵尸：贴到危险半径边上（距离紧迫）但此刻够不着我。 */
    private static CombatSenses.Threat zombieWith(int entityId, UUID uuid, double distance, boolean canHitMe) {
        return new CombatSenses.Threat(entityId, uuid, "minecraft:zombie",
                10, 64, 10, distance, ThreatAssessment.Kind.MELEE, false, true, true,
                0.3, Math.max(0, distance - 0.3), canHitMe, 2.02, false);
    }

    @Test
    void anIgnoredUnreachableFoeNoLongerInterruptsJustBecauseItIsNear() {
        // 实机 12-06：够不到的僵尸贴在危险半径边上时，距离紧迫把屏蔽名单击穿，自卫刚收场下一刻又插进来，
        // 主目标五分半被插了 24 次。现在距离近不再是破例，走不到、打不到我、没打过我的进冷静期。
        UUID foe = UUID.randomUUID();
        SelfDefenseNeed need = new SelfDefenseNeed(
                new FakeSenses(List.of(zombieWith(1, foe, 3, false)), List.of(), profile(20)), null, null);
        need.ignoreUnreachable(Set.of(1), 0);
        assertNull(need.urgency(new Tick(10), null), "冷静期内的敌人贴在边上也不再插队");
    }

    @Test
    void anIgnoredFoeThatCanHitMeStillInterrupts() {
        // 安全网：敌人真走进够得着我的距离，立即破例自卫，不用等挨打。
        UUID foe = UUID.randomUUID();
        SelfDefenseNeed need = new SelfDefenseNeed(
                new FakeSenses(List.of(zombieWith(1, foe, 3, true)), List.of(), profile(20)), null, null);
        need.ignoreUnreachable(Set.of(1), 0);
        assertEquals(Urgency.NOW, need.urgency(new Tick(10), null));
    }

    @Test
    void anIgnoredFoeThatHasHitMeStillInterrupts() {
        // 安全网：打过我的一次都不缓，冷静期不罩它。
        UUID foe = UUID.randomUUID();
        SelfDefenseNeed need = new SelfDefenseNeed(
                new FakeSenses(List.of(zombieWith(1, foe, 12, false)),
                        List.of(new CombatSenses.Attacker(foe, "minecraft:zombie", 0, "被攻击")), profile(20)),
                null, null);
        need.ignoreUnreachable(Set.of(1), 0);
        assertEquals(Urgency.SOON, need.urgency(new Tick(10), null));
    }

    @Test
    void anIgnoredArmedCreeperStillInterrupts() {
        // 安全网：点着引信的苦力怕照旧立刻处理，不进冷静期。
        UUID foe = UUID.randomUUID();
        CombatSenses.Threat fused = new CombatSenses.Threat(1, foe, "minecraft:creeper",
                10, 64, 10, 6, ThreatAssessment.Kind.EXPLOSIVE, true, true, false);
        SelfDefenseNeed need = new SelfDefenseNeed(
                new FakeSenses(List.of(fused), List.of(), profile(20)), null, null);
        need.ignoreUnreachable(Set.of(1), 0);
        assertEquals(Urgency.NOW, need.urgency(new Tick(10), null));
    }
}
