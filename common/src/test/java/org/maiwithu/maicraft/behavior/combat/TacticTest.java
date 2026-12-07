// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.combat;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;

/** 打法：躲爆炸压过一切、撤离保持到甩开、打不过就撤、挑最急的、能射就射、没得打只走位、打完收手。 */
class TacticTest {

    private static Battlefield.Me me(double health, boolean melee, boolean bow) {
        return new Battlefield.Me(0, 64, 0, 0.3, health, 0, 3.0, 0, melee, bow, melee ? 3 : 0, 4);
    }

    private static Battlefield.Foe zombie(int id, double distance) {
        return foe(id, distance, ThreatAssessment.Kind.MELEE, false, true);
    }

    private static Battlefield.Foe creeper(int id, double distance, boolean armed) {
        return creeper(id, distance, armed, true, 64);
    }

    /** 苦力怕：看不看得见、站多高由调用方定（差着一层以上就是隔着坑、在高处）。 */
    private static Battlefield.Foe creeper(int id, double distance, boolean armed, boolean visible, double y) {
        CombatSenses.Threat threat = new CombatSenses.Threat(id, UUID.randomUUID(), "x", distance, y, 0,
                distance, ThreatAssessment.Kind.EXPLOSIVE, armed, visible, true);
        return new Battlefield.Foe(threat, true, false, true, false);
    }

    private static Battlefield.Foe foe(int id, double distance, ThreatAssessment.Kind kind, boolean armed,
                                       boolean chasing) {
        CombatSenses.Threat threat = new CombatSenses.Threat(id, UUID.randomUUID(), "x", distance, 64, 0,
                distance, kind, armed, true, chasing);
        return new Battlefield.Foe(threat, chasing, false, true, false);
    }

    private static Tactic.Plan decide(Battlefield.Me me, Tactic.Memory memory, Battlefield.Foe... foes) {
        return Tactic.decide(new Battlefield(me, List.of(foes)), memory);
    }

    @Test
    void anArmedCreeperInRangeComesFirst() {
        Tactic.Plan plan = decide(me(4, true, false), Tactic.Memory.FRESH, zombie(1, 2), creeper(2, 6, true));
        assertEquals(2, assertInstanceOf(Tactic.EvadeBlast.class, plan).bomb().id(), "血线破了也先躲爆炸");
        // 跑出波及范围（7.5 格）之外就不再躲：有弓就射它，没弓先打别的。
        assertInstanceOf(Tactic.Shoot.class, decide(me(20, true, true), Tactic.Memory.FRESH, creeper(2, 9, true)));
        assertInstanceOf(Tactic.KeepClear.class, decide(me(20, true, false), Tactic.Memory.FRESH, creeper(2, 9, true)),
                "没弓不凑上去，避开它等引信熄");
    }

    @Test
    void retreatsWhenOutmatchedAndKeepsGoingUntilClear() {
        assertInstanceOf(Tactic.Withdraw.class, decide(me(4, true, false), Tactic.Memory.FRESH, zombie(1, 5)));
        Tactic.Memory cornered = new Tactic.Memory(-1, true, true, Set.of(), false, false);
        assertInstanceOf(Tactic.Melee.class, decide(me(4, true, false), cornered, zombie(1, 5)), "退无可退就地迎战");
        Tactic.Memory retreating = new Tactic.Memory(-1, true, false, Set.of(), false, false);
        assertInstanceOf(Tactic.Withdraw.class, decide(me(20, true, false), retreating, zombie(1, 5)),
                "回了血也不回头，跑到甩开");
        assertInstanceOf(Tactic.Withdraw.class, decide(me(20, false, false), Tactic.Memory.FRESH, zombie(1, 5)),
                "空手、有东西在追就撤");
        assertInstanceOf(Tactic.Withdraw.class, decide(me(20, false, false), Tactic.Memory.FRESH, creeper(1, 5, false)),
                "空手对走近的苦力怕也先撤，不拿着杂物凑上去");
        assertInstanceOf(Tactic.KeepClear.class, decide(me(8, true, false), Tactic.Memory.FRESH, creeper(1, 5, false)),
                "残血又射不了：不凑上去砍苦力怕，先避开它");
        assertInstanceOf(Tactic.Shoot.class, decide(me(8, true, true), Tactic.Memory.FRESH, creeper(1, 5, false)),
                "残血有弓照射");
    }

    @Test
    void bareHandsRetreatUnlessCaughtOrCornered() {
        // 空手：远处的追兵不追——哪怕它刚射过我（骷髅在十格外），也是撤，不追着它跑一百格。
        Battlefield.Foe farAttacker = new Battlefield.Foe(zombie(1, 5).threat(), true, true, true, false);
        assertInstanceOf(Tactic.Withdraw.class, decide(me(20, false, false), Tactic.Memory.FRESH, farAttacker),
                "打过我但还没贴上来：撤");
        Battlefield.Foe skeleton = new Battlefield.Foe(
                foe(2, 10, ThreatAssessment.Kind.RANGED, false, true).threat(), true, true, true, false);
        assertInstanceOf(Tactic.Withdraw.class, decide(me(20, false, false), Tactic.Memory.FRESH, skeleton),
                "骷髅在十格外射我：撤出射程，不空手冲上去");
        // 被追上：它打过我、又已经贴到够得着我的距离——躲不开了，空手也还手。
        Battlefield.Foe caught = new Battlefield.Foe(zombie(1, 2).threat(), true, true, true, false);
        assertEquals(1, target(decide(me(20, false, false), Tactic.Memory.FRESH, caught)), "被追上就地还手");
        // 贴上来但还没打过我的（刚围上来）：照撤，不先动手。
        assertInstanceOf(Tactic.Withdraw.class, decide(me(20, false, false), Tactic.Memory.FRESH, zombie(1, 2)),
                "贴脸但没打过我：撤");
        // 退无可退：背水一战，空手也打。
        Tactic.Memory cornered = new Tactic.Memory(-1, true, true, Set.of(), false, false);
        assertEquals(1, target(decide(me(20, false, false), cornered, zombie(1, 5))), "退无可退就地迎战");
        // 没有东西在追：不为"空手"起撤离，打完了就是打完了。
        assertInstanceOf(Tactic.Finished.class, decide(me(20, false, false), Tactic.Memory.FRESH));
    }

    @Test
    void cornedAndOutmatchedPillarsUpUnlessSomethingShoots() {
        Tactic.Memory stuck = new Tactic.Memory(-1, false, true, Set.of(), false, false, true, false);
        assertInstanceOf(Tactic.PillarUp.class, decide(me(4, true, false), stuck, zombie(1, 3)),
                "撤不掉又打不过：就地垫高");
        assertInstanceOf(Tactic.Melee.class, decide(me(4, true, false), stuck, zombie(1, 3),
                foe(2, 10, ThreatAssessment.Kind.RANGED, false, true)), "有骷髅在射：站高了更挨射，不垫");
        Tactic.Memory perched = new Tactic.Memory(-1, false, true, Set.of(), false, false, true, true);
        assertInstanceOf(Tactic.Melee.class, decide(me(4, true, false), perched, zombie(1, 3)), "已经在柱顶上：砍够得着的");
    }

    @Test
    void corneredWithoutAPillarFightsBackEvenAtNight() {
        // 垫不了（夜里、有射手在射）就转身迎战：不再原地挖坑等天亮。
        Tactic.Memory stuck = new Tactic.Memory(-1, false, true, Set.of(), false, false, false, false);
        assertInstanceOf(Tactic.Melee.class, decide(me(4, true, false), stuck, zombie(1, 3)), "撤不掉又垫不了：背水一战");
        assertInstanceOf(Tactic.Melee.class, decide(me(4, true, false), stuck, zombie(1, 3),
                foe(2, 10, ThreatAssessment.Kind.RANGED, false, true)), "有骷髅在射也不挖坑：迎战");
        assertInstanceOf(Tactic.Melee.class, decide(me(20, true, false), stuck, zombie(1, 3)), "打得过就照打");
    }

    @Test
    void outmatchedAtNightKeepsRetreatingOrFighting() {
        Tactic.Memory night = Tactic.Memory.FRESH;
        assertInstanceOf(Tactic.Withdraw.class, decide(me(20, false, false), night, zombie(1, 3)), "血线破了：先撤");
        Tactic.Memory fleeing = new Tactic.Memory(-1, true, false, Set.of(), false, false);
        assertInstanceOf(Tactic.Withdraw.class, decide(me(20, false, false), fleeing, zombie(1, 8)), "已在撤离：跑到甩开为止");
        assertInstanceOf(Tactic.Melee.class, decide(me(20, true, false), night, zombie(1, 8)), "打得过就不躲");
    }

    @Test
    void picksTheMostUrgentAndSticksToTheLockedOne() {
        // 近处的苦力怕比贴脸的僵尸还急。
        assertEquals(2, target(decide(me(20, true, false), Tactic.Memory.FRESH, zombie(1, 2), creeper(2, 6, false))));
        // 认准的那只接着打，近一点的同档不抢。
        Tactic.Memory locked = new Tactic.Memory(5, false, false, Set.of(), false, false);
        assertEquals(5, target(decide(me(20, true, false), locked, zombie(4, 5.5), zombie(5, 6))));
        // 有一只马上要打到我了：换过去。
        assertEquals(4, target(decide(me(20, true, false), locked, zombie(4, 2.5), zombie(5, 6))));
    }

    @Test
    void shootsFarOrExplosiveTargetsAndMeleesClose() {
        assertInstanceOf(Tactic.Shoot.class, decide(me(20, true, true), Tactic.Memory.FRESH, zombie(1, 9)));
        assertInstanceOf(Tactic.Melee.class, decide(me(20, true, true), Tactic.Memory.FRESH, zombie(1, 4)));
        assertInstanceOf(Tactic.Shoot.class, decide(me(20, true, true), Tactic.Memory.FRESH, creeper(1, 5, false)),
                "苦力怕能射就别凑近");
        Tactic.Memory gaveUp = new Tactic.Memory(-1, false, false, Set.of(), true, false);
        assertInstanceOf(Tactic.Melee.class, decide(me(20, true, true), gaveUp, zombie(1, 9)), "弓射不出去交回近战");
    }

    @Test
    void unreachableTargetsAreShotOrSkipped() {
        Tactic.Memory unreachable = new Tactic.Memory(-1, false, false, Set.of(1), false, false);
        assertInstanceOf(Tactic.Shoot.class, decide(me(20, true, true), unreachable, zombie(1, 5)));
        assertInstanceOf(Tactic.KeepClear.class, decide(me(20, true, false), unreachable, zombie(1, 3)),
                "贴到快够得着我了：避开它");
        assertInstanceOf(Tactic.Finished.class, decide(me(20, true, false), unreachable, zombie(1, 5)),
                "隔着坑走不到、又没打我：不为它站着干耗");
    }

    @Test
    void unreachableShooterInRangeIsLeftBehind() {
        // 骷髅走不到跟前、又射得到我，手上没弓：站着避开只会一直挨射，撤出它的射程。
        Tactic.Memory unreachable = new Tactic.Memory(-1, false, false, Set.of(2), false, false);
        Battlefield.Foe skeleton = foe(2, 6, ThreatAssessment.Kind.RANGED, false, true);
        Battlefield.Foe shooting = new Battlefield.Foe(skeleton.threat(), true, true, true, false);
        assertInstanceOf(Tactic.Withdraw.class, decide(me(20, true, false), unreachable, shooting));
        assertInstanceOf(Tactic.Shoot.class, decide(me(20, true, true), unreachable, shooting), "有弓就射回去");
    }

    @Test
    void outnumberedWithdrawsBeforeTheHealthLineBreaks() {
        // 六点血、一身铁甲（有效血量没破拒战线），被四只僵尸围着：按人数算打不过，趁还跑得动先撤。
        Battlefield.Me armoured = new Battlefield.Me(0, 64, 0, 0.3, 6, 17, 3.0, 0, true, false, 3, 0);
        assertInstanceOf(Tactic.Withdraw.class, decide(armoured, Tactic.Memory.FRESH,
                zombie(1, 3), zombie(2, 4), zombie(3, 5), zombie(4, 6)));
        // 一只照打。
        assertInstanceOf(Tactic.Melee.class, decide(armoured, Tactic.Memory.FRESH, zombie(1, 3)));
    }

    @Test
    void finishedWhenNothingLeft() {
        assertInstanceOf(Tactic.Finished.class, decide(me(20, true, false), Tactic.Memory.FRESH));
    }

    @Test
    void decidesHowToApproachACreeper() {
        // 有弓、看得见、在射程外：寻路走到射程带里再射，带子内沿 14、外沿 17（射程 20 往里留三格）。
        Tactic.Melee far = assertInstanceOf(Tactic.Melee.class,
                decide(me(20, true, true), Tactic.Memory.FRESH, creeper(1, 25, false)));
        Tactic.WalkIntoRange walk = assertInstanceOf(Tactic.WalkIntoRange.class, far.approach());
        assertEquals(RangedCombat.ENGAGE_RANGE - 2 * Tactic.BOW_APPROACH_MARGIN, walk.band().inner(), 1e-9);
        assertEquals(RangedCombat.ENGAGE_RANGE - Tactic.BOW_APPROACH_MARGIN, walk.band().outer(), 1e-9);
        // 没弓、看得见、同一层：守在点火距离外等它走过来，不当走不到。
        Tactic.Melee hold = assertInstanceOf(Tactic.Melee.class,
                decide(me(20, true, false), Tactic.Memory.FRESH, creeper(1, 5, false)));
        assertFalse(assertInstanceOf(Tactic.HoldOutsideIgnite.class, hold.approach()).unreachable(),
                "看得见、同一层：守着，不记走不到");
        // 隔着坑（差着一层以上）或看不见：守在外头，当场记成走不到。
        Tactic.Melee pit = assertInstanceOf(Tactic.Melee.class,
                decide(me(20, true, false), Tactic.Memory.FRESH, creeper(1, 5, false, true, 66)));
        assertTrue(assertInstanceOf(Tactic.HoldOutsideIgnite.class, pit.approach()).unreachable(),
                "差着高凑不过去：记走不到");
        Tactic.Melee blind = assertInstanceOf(Tactic.Melee.class,
                decide(me(20, true, false), Tactic.Memory.FRESH, creeper(1, 5, false, false, 64)));
        assertTrue(assertInstanceOf(Tactic.HoldOutsideIgnite.class, blind.approach()).unreachable(),
                "看不见：记走不到");
        // 不是苦力怕：脚怎么走仍由引擎按近身的距离带定，打法不带接近方式。
        assertNull(((Tactic.Melee) decide(me(20, true, false), Tactic.Memory.FRESH, zombie(1, 5))).approach());
    }

    @Test
    void withdrawsFromAnAttackerItCannotReachInsteadOfStandingStill() {
        // 悬在半空打我的怪（近战分类却够不着它，引擎已把它记成走不到）：没弓不守在原地空转挨打，撤离拉开距离。
        Tactic.Memory unreachable = new Tactic.Memory(-1, false, false, Set.of(1), false, false);
        Battlefield.Foe harasser = new Battlefield.Foe(hovering(1, 3.0, false), true, true, true, false);
        assertInstanceOf(Tactic.Withdraw.class, decide(me(20, true, false), unreachable, harasser),
                "够不着它却在打我：撤");
        Battlefield.Foe outOfReach = new Battlefield.Foe(hovering(1, 6.0, false), true, true, true, false);
        assertInstanceOf(Tactic.Withdraw.class, decide(me(20, true, false), unreachable, outOfReach),
                "打我、已记成走不到：撤");
        assertInstanceOf(Tactic.Shoot.class, decide(me(20, true, true), unreachable, outOfReach),
                "有弓射得着：射，不撤");
        // 它落下来贴到够得着：够不着不成立，照常近身还手。
        Battlefield.Foe landed = new Battlefield.Foe(hovering(1, 2.0, true), true, true, true, false);
        assertInstanceOf(Tactic.Melee.class, decide(me(20, true, false), Tactic.Memory.FRESH, landed),
                "落下来够得着：正常交战");
    }

    /** 悬空骚扰的一只：种类近战、危险半径为零（避开避不开它），打不打得到我由调用方定。 */
    private static CombatSenses.Threat hovering(int id, double distance, boolean canHitMe) {
        return new CombatSenses.Threat(id, UUID.randomUUID(), "妖精", distance, 66, 0, distance,
                ThreatAssessment.Kind.MELEE, false, true, true, 0.3, distance, canHitMe, 0.0, false);
    }

    private static int target(Tactic.Plan plan) {
        return assertInstanceOf(Tactic.Melee.class, plan).target().id();
    }
}
