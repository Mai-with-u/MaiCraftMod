// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.travel;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.permission.ReadsCreatureSituation.LeashLink;
import org.maiwithu.maicraft.behavior.permission.ReadsCreatureSituation.LeashedCreature;
import org.maiwithu.maicraft.behavior.travel.LeashCompanionPacing.Conclusion;
import org.maiwithu.maicraft.behavior.travel.LeashCompanionPacing.LeaveKind;
import org.maiwithu.maicraft.behavior.travel.LeashCompanionPacing.Move;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 拴绳牵行的同行判断：下一步三维距离与路径预测、收步等待无时限、恢复、疾跑迟滞、连接消失逐个退出。 */
class LeashCompanionPacingTest {

    private static final UUID PIG = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID COW = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final UUID SELF = UUID.fromString("00000000-0000-0000-0000-00000000000a");

    /** 角色当前站在原点；读数距离按原版三维直线距离从原点算。 */
    private static LeashedCreature at(UUID id, double x, double y, double z) {
        return at(id, x, y, z, false, false);
    }

    private static LeashedCreature at(UUID id, double x, double y, double z,
            boolean inWater, boolean panicking) {
        double distance = Math.sqrt(x * x + y * y + z * z);
        return new LeashedCreature(id, "minecraft:pig", "x, y, z",
                new LeashLink(SELF, false, distance), true, x, y, z, inWater, panicking);
    }

    private static Map<UUID, Optional<LeashedCreature>> sightings(LeashedCreature... readings) {
        Map<UUID, Optional<LeashedCreature>> map = new HashMap<>();
        for (LeashedCreature reading : readings) {
            map.put(reading.entityId(), Optional.of(reading));
        }
        return map;
    }

    private static Map<UUID, Boolean> reachable(boolean answer, LeashedCreature... readings) {
        Map<UUID, Boolean> map = new HashMap<>();
        for (LeashedCreature reading : readings) {
            map.put(reading.entityId(), answer);
        }
        return map;
    }

    private static Conclusion evaluate(LeashCompanionPacing pacing, double nextX,
            LeashedCreature... readings) {
        return pacing.evaluate(sightings(readings), reachable(true, readings), nextX, 0, 0);
    }

    @Test
    void closeCompanionSprintsAndSpreadOutCompanionWalks() {
        // 控速：全部随行实体凑到恢复线以内放开疾跑；最远那只超过跟沿线就收起，改普通步速。
        LeashedCreature close = at(PIG, 2, 0, 0);
        LeashCompanionPacing pacing = new LeashCompanionPacing(List.of(LeashCompanion.of(close)));
        Conclusion sprinting = evaluate(pacing, 0, close);
        assertEquals(Move.GO, sprinting.move());
        assertTrue(sprinting.sprint(), "跟得紧，放开疾跑");
        LeashedCreature spread = at(PIG, 4.5, 0, 0);
        Conclusion walking = evaluate(pacing, 0, spread);
        assertEquals(Move.GO, walking.move(), "4.5 格仍在下一步安全线内，继续走但收起疾跑");
        assertFalse(walking.sprint(), "拉开到跟沿线外，收起疾跑");
    }

    @Test
    void sprintSwitchHasHysteresisAgainstPerTickJitter() {
        // 迟滞：距离在恢复线与跟沿线之间抖动，疾跑保持收起，不一刻开一刻收。
        LeashedCreature initial = at(PIG, 2, 0, 0);
        LeashCompanionPacing pacing = new LeashCompanionPacing(List.of(LeashCompanion.of(initial)));
        evaluate(pacing, 0, at(PIG, 4.5, 0, 0));
        for (double x : new double[] {3.5, 3.2, 3.8}) {
            Conclusion jitter = evaluate(pacing, 0, at(PIG, x, 0, 0));
            assertEquals(Move.GO, jitter.move());
            assertFalse(jitter.sprint(), "两道线之间抖动不放开疾跑：" + x);
        }
        assertTrue(evaluate(pacing, 0, at(PIG, 2.5, 0, 0)).sprint(), "真的回到恢复线以内才放开");
    }

    @Test
    void multipleCompanionsAreJudgedByTheHardestOne() {
        // 多头并牵：一只很近、一只在跟沿线外，按最远的那只收起疾跑。
        LeashedCreature pig = at(PIG, 1.5, 0, 0);
        LeashedCreature cow = at(COW, 4.2, 0, 0);
        LeashCompanionPacing pacing = new LeashCompanionPacing(
                List.of(LeashCompanion.of(pig), LeashCompanion.of(cow)));
        Conclusion walking = evaluate(pacing, 0, pig, cow);
        assertEquals(Move.GO, walking.move());
        assertFalse(walking.sprint(), "最远的那只超过跟沿线，收起疾跑");
    }

    @Test
    void oneBlockedCompanionStopsBothUntilItCanFollowAgain() {
        // 多头并牵：一只被挡住或没路，另一只再近也要按它的约束收步。
        LeashedCreature pig = at(PIG, 1.5, 0, 0);
        LeashedCreature cow = at(COW, 2, 0, 0);
        LeashCompanionPacing pacing = new LeashCompanionPacing(
                List.of(LeashCompanion.of(pig), LeashCompanion.of(cow)));
        Map<UUID, Boolean> reachable = reachable(true, pig, cow);
        reachable.put(COW, false);
        assertEquals(Move.WAIT, pacing.evaluate(sightings(pig, cow), reachable, 0, 0, 0).move(),
                "一头被挡住就收步，另一头仍计入");
        Conclusion recovered = pacing.evaluate(sightings(pig, cow), reachable(true, pig, cow), 0, 0, 0);
        assertEquals(Move.GO, recovered.move(), "两头都能跟上才恢复");
    }

    @Test
    void nextStepDistanceAboveSafeLineStopsInsteadOfStepping() {
        // 下一步预测：下一步完成后三维距离超过 5 格就不迈这一步；距离含高度差，超过 5 才算。
        LeashedCreature near = at(PIG, 4.5, 0, 0);
        LeashCompanionPacing pacing = new LeashCompanionPacing(List.of(LeashCompanion.of(near)));
        assertEquals(Move.WAIT, evaluate(pacing, -1, near).move(), "下一步甩到 5.5 格外：收步");
        assertTrue(pacing.waiting());

        LeashedCreature high = at(PIG, 3, 4, 0);
        LeashCompanionPacing vertical = new LeashCompanionPacing(List.of(LeashCompanion.of(high)));
        assertEquals(Move.GO, evaluate(vertical, 0, high).move(), "水平 3 格、高 4 格：三维 5 格仍可走");
        assertEquals(Move.WAIT, evaluate(vertical, -0.1, high).move(), "再远 0.1 格就超过安全线");
    }

    @Test
    void blockedInWaterPanickingOrNoPathAllStopForwardMotion() {
        // 被挡住、在水里、恐慌或按下一步位置没有可走的跟随路径：都不向前迈步。
        for (LeashedCreature blocked : List.of(
                at(PIG, 2, 0, 0, true, false),
                at(PIG, 2, 0, 0, false, true))) {
            LeashCompanionPacing pacing = new LeashCompanionPacing(List.of(LeashCompanion.of(blocked)));
            Map<UUID, Boolean> path = reachable(true, blocked);
            Conclusion conclusion = pacing.evaluate(sightings(blocked), path, 0, 0, 0);
            assertEquals(Move.WAIT, conclusion.move(), "水/恐慌不算可跟随：" + blocked);
            assertTrue(conclusion.retreat(), "水/恐慌要退回去接它");
        }
        LeashedCreature pig = at(PIG, 2, 0, 0);
        LeashCompanionPacing noPath = new LeashCompanionPacing(List.of(LeashCompanion.of(pig)));
        Conclusion conclusion = noPath.evaluate(sightings(pig), reachable(false, pig), 0, 0, 0);
        assertEquals(Move.WAIT, conclusion.move(), "下一步没有跟随路径就收步");
        assertTrue(conclusion.retreat(), "没有路径先退回去接它");
    }

    @Test
    void waitingHasNoFixedTimeoutAndResumesOnlyInsideRecoveryLine() {
        // 等待没有固定秒数：等了很久仍在同一趟里等；回到恢复线以内且下一步能走才继续。
        LeashedCreature far = at(PIG, 7, 0, 0);
        LeashCompanionPacing pacing = new LeashCompanionPacing(List.of(LeashCompanion.of(far)));
        Conclusion waiting = evaluate(pacing, 0, far);
        assertEquals(Move.WAIT, waiting.move());
        assertFalse(waiting.gathered());
        for (int i = 0; i < 1000; i++) {
            Conclusion still = evaluate(pacing, 0, far);
            assertEquals(Move.WAIT, still.move(), "没有固定等待时限，仍在等");
            assertTrue(still.stillFollowing());
        }
        assertEquals(Move.WAIT, evaluate(pacing, 0, at(PIG, 3.5, 0, 0)).move(), "还没回到恢复线内接着等");
        LeashedCreature back = at(PIG, 2, 0, 0);
        Conclusion resumed = evaluate(pacing, 0, back);
        assertEquals(Move.GO, resumed.move());
        assertTrue(resumed.gathered());
        assertFalse(pacing.waiting());
    }

    @Test
    void gatheredOnlyWhenInsideRecoveryLineAndNextStepCanFollow() {
        // 到达收拢判据：只回到 3 格恢复线以内且下一步能走才算收拢；4 格仍不算跟上。
        LeashedCreature outside = at(PIG, 4, 0, 0);
        LeashCompanionPacing pacing = new LeashCompanionPacing(List.of(LeashCompanion.of(outside)));
        Conclusion walking = evaluate(pacing, 0, outside);
        assertEquals(Move.GO, walking.move());
        assertFalse(walking.gathered(), "4 格还在恢复线外，到达时不能写跟随到达");
        assertTrue(evaluate(pacing, 0, at(PIG, 3, 0, 0)).gathered());
    }

    @Test
    void linkLostOrGoneCompanionsExitOneByOne() {
        // 连接消失逐个退出：一头退出后另一头还在就继续走；一个不剩回到普通赶路。
        LeashedCreature pig = at(PIG, 2, 0, 0);
        LeashedCreature cow = at(COW, 2, 0, 0);
        LeashCompanionPacing pacing = new LeashCompanionPacing(
                List.of(LeashCompanion.of(pig), LeashCompanion.of(cow)));
        LeashedCreature pigUntethered = new LeashedCreature(PIG, "minecraft:pig", "2, 0, 0", null, false,
                2, 0, 0, false, false);
        Map<UUID, Optional<LeashedCreature>> readings = sightings(pigUntethered, cow);
        Conclusion first = pacing.evaluate(readings, reachable(true, pigUntethered, cow), 0, 0, 0);
        assertTrue(first.stillFollowing(), "还有一只在，继续走");
        assertEquals(1, first.exits().size());
        assertEquals(LeaveKind.LINK_LOST, first.exits().get(0).kind());
        assertEquals(PIG, first.exits().get(0).companion().entityId());

        Map<UUID, Optional<LeashedCreature>> cowGone = new HashMap<>();
        cowGone.put(PIG, Optional.of(pigUntethered));
        cowGone.put(COW, Optional.empty());
        Conclusion last = pacing.evaluate(cowGone, reachable(true, pigUntethered), 0, 0, 0);
        assertFalse(last.stillFollowing());
        assertEquals(1, last.exits().size());
        assertEquals(LeaveKind.GONE_FROM_AREA, last.exits().get(0).kind());
        assertEquals(COW, last.exits().get(0).companion().entityId());
    }
}
