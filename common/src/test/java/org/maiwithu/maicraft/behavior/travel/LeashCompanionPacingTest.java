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
import org.maiwithu.maicraft.behavior.travel.LeashCompanionPacing.FinishKind;
import org.maiwithu.maicraft.behavior.travel.LeashCompanionPacing.LeaveKind;
import org.maiwithu.maicraft.behavior.travel.LeashCompanionPacing.Move;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 拴绳牵行的同行判断：控速的迟滞、停步等待与恢复、掉队与逼近断绳线的提前收场、连接消失逐个退出。 */
class LeashCompanionPacingTest {

    private static final UUID PIG = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID COW = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final UUID SELF = UUID.fromString("00000000-0000-0000-0000-00000000000a");

    private static LeashedCreature leashed(UUID id, double distance) {
        return new LeashedCreature(id, "minecraft:pig", "1, 64, 2",
                new LeashLink(SELF, false, distance), true);
    }

    private static Map<UUID, Optional<LeashedCreature>> sightings(LeashedCreature... readings) {
        Map<UUID, Optional<LeashedCreature>> map = new HashMap<>();
        for (LeashedCreature reading : readings) {
            map.put(reading.entityId(), Optional.of(reading));
        }
        return map;
    }

    @Test
    void closeCompanionSprintsAndSpreadOutCompanionWalks() {
        // 控速：全部随行实体凑到恢复线以内放开疾跑；最远那只超过跟沿线就收起，改普通步速。
        LeashCompanionPacing pacing = new LeashCompanionPacing(List.of(LeashCompanion.of(leashed(PIG, 2))));
        Conclusion close = pacing.evaluate(0, sightings(leashed(PIG, 2)));
        assertEquals(Move.GO, close.move());
        assertTrue(close.sprint(), "跟得紧，放开疾跑");
        Conclusion spread = pacing.evaluate(1, sightings(leashed(PIG, 4.5)));
        assertEquals(Move.GO, spread.move());
        assertFalse(spread.sprint(), "拉开到跟沿线外，收起疾跑");
    }

    @Test
    void sprintSwitchHasHysteresisAgainstPerTickJitter() {
        // 迟滞：距离在恢复线与跟沿线之间抖动，疾跑保持收起，不一刻开一刻收。
        LeashCompanionPacing pacing = new LeashCompanionPacing(List.of(LeashCompanion.of(leashed(PIG, 2))));
        pacing.evaluate(0, sightings(leashed(PIG, 4.5)));
        for (double jitter : new double[] {3.5, 3.2, 3.8}) {
            assertFalse(pacing.evaluate(1, sightings(leashed(PIG, jitter))).sprint(),
                    "两道线之间抖动不放开疾跑：" + jitter);
        }
        assertTrue(pacing.evaluate(2, sightings(leashed(PIG, 2.5))).sprint(), "真的回到恢复线以内才放开");
    }

    @Test
    void multipleCompanionsAreJudgedByTheFarthest() {
        // 多头并牵：一只很近、一只在跟沿线外，按最远的那只收起疾跑。
        LeashCompanionPacing pacing = new LeashCompanionPacing(
                List.of(LeashCompanion.of(leashed(PIG, 2)), LeashCompanion.of(leashed(COW, 2))));
        assertFalse(pacing.evaluate(0, sightings(leashed(PIG, 1.5), leashed(COW, 4.2))).sprint(),
                "最远的那只超过跟沿线，收起疾跑");
    }

    @Test
    void pastWaitLineStopsWalkingAndResumeLineContinuesSameLeg() {
        // 停步等待：超过停步线等，全部回到恢复线以内接着走，行程不清零（结论只说接着走）。
        LeashCompanionPacing pacing = new LeashCompanionPacing(List.of(LeashCompanion.of(leashed(PIG, 2))));
        Conclusion waiting = pacing.evaluate(0, sightings(leashed(PIG, 7)));
        assertEquals(Move.WAIT, waiting.move());
        assertTrue(waiting.finish().isEmpty(), "刚开始等，还不收场");
        assertEquals(Move.WAIT, pacing.evaluate(20, sightings(leashed(PIG, 6.5))).move(), "还没回到恢复线内接着等");
        Conclusion resumed = pacing.evaluate(40, sightings(leashed(PIG, 2)));
        assertEquals(Move.GO, resumed.move());
        assertTrue(resumed.finish().isEmpty());
        assertTrue(resumed.stillFollowing());
    }

    @Test
    void waitingTenSecondsStraightEndsAsLeftBehind() {
        // 停步连续满 10 秒还没回到恢复线以内：按掉队提前收场，报还在线外的随行实体。
        LeashCompanionPacing pacing = new LeashCompanionPacing(List.of(LeashCompanion.of(leashed(PIG, 7))));
        assertTrue(pacing.evaluate(0, sightings(leashed(PIG, 7))).finish().isEmpty());
        assertTrue(pacing.evaluate(199, sightings(leashed(PIG, 7))).finish().isEmpty(), "差一刻满 10 秒还在等");
        Conclusion gaveUp = pacing.evaluate(200, sightings(leashed(PIG, 7)));
        assertTrue(gaveUp.finish().isPresent());
        assertEquals(FinishKind.WAITED_TOO_LONG, gaveUp.finish().orElseThrow().kind());
        assertEquals(1, gaveUp.finish().orElseThrow().stillOut().size());
        assertEquals(PIG, gaveUp.finish().orElseThrow().stillOut().get(0).entityId());
    }

    @Test
    void pastEndLineFinishesBeforeVanillaSnapsTheLead() {
        // 距离超过终态线（9 格，离原版断绳线 1 格余量）：不等断绳，整趟提前收场。
        LeashCompanionPacing pacing = new LeashCompanionPacing(List.of(LeashCompanion.of(leashed(PIG, 8))));
        assertTrue(pacing.evaluate(0, sightings(leashed(PIG, 8))).finish().isEmpty());
        Conclusion finish = pacing.evaluate(1, sightings(leashed(PIG, 9.5)));
        assertEquals(FinishKind.NEARLY_SNAPPED, finish.finish().orElseThrow().kind());
    }

    @Test
    void nearlySnappedFinishOnlyListsThoseBeyondTheEndLine() {
        // 逼近断绳线收场：离得远的按掉队报，趴在脚边的那只没掉队，不进收场账让人白找一趟。
        LeashCompanionPacing pacing = new LeashCompanionPacing(
                List.of(LeashCompanion.of(leashed(PIG, 9.5)), LeashCompanion.of(leashed(COW, 2))));
        Conclusion finish = pacing.evaluate(0, sightings(leashed(PIG, 9.5), leashed(COW, 2)));
        assertEquals(FinishKind.NEARLY_SNAPPED, finish.finish().orElseThrow().kind());
        List<LeashCompanion> stillOut = finish.finish().orElseThrow().stillOut();
        assertEquals(1, stillOut.size());
        assertEquals(PIG, stillOut.get(0).entityId());
    }

    @Test
    void waitedTooLongFinishOnlyListsThoseBeyondTheResumeLine() {
        // 等待满 10 秒收场：还在线外的按掉队报，已经凑到恢复线内的那只跟着走得好好的。
        LeashCompanionPacing pacing = new LeashCompanionPacing(
                List.of(LeashCompanion.of(leashed(PIG, 7)), LeashCompanion.of(leashed(COW, 2))));
        assertTrue(pacing.evaluate(0, sightings(leashed(PIG, 7), leashed(COW, 2))).finish().isEmpty());
        Conclusion finish = pacing.evaluate(200, sightings(leashed(PIG, 7), leashed(COW, 2)));
        assertEquals(FinishKind.WAITED_TOO_LONG, finish.finish().orElseThrow().kind());
        List<LeashCompanion> stillOut = finish.finish().orElseThrow().stillOut();
        assertEquals(1, stillOut.size());
        assertEquals(PIG, stillOut.get(0).entityId());
    }

    @Test
    void linkGoneCompanionExitsAndOthersKeepGoing() {
        // 连接消失逐个退出：一只断了绳就退出随行，另一只还在就继续走；一个不剩才回到普通赶路。
        LeashCompanionPacing pacing = new LeashCompanionPacing(
                List.of(LeashCompanion.of(leashed(PIG, 3)), LeashCompanion.of(leashed(COW, 3))));
        Map<UUID, Optional<LeashedCreature>> pigGone = sightings(leashed(COW, 3));
        pigGone.put(PIG, Optional.of(new LeashedCreature(PIG, "minecraft:pig", "1, 64, 2", null, false)));
        Conclusion first = pacing.evaluate(0, pigGone);
        assertTrue(first.stillFollowing(), "还有一只在，继续走");
        assertEquals(1, first.exits().size());
        assertEquals(LeaveKind.LINK_LOST, first.exits().get(0).kind());
        assertEquals(PIG, first.exits().get(0).companion().entityId());

        // 剩下那只也不在加载区了：一个不剩，回到普通赶路。
        Map<UUID, Optional<LeashedCreature>> cowGone = new HashMap<>();
        cowGone.put(COW, Optional.empty());
        cowGone.put(PIG, Optional.empty());
        Conclusion last = pacing.evaluate(1, cowGone);
        assertFalse(last.stillFollowing());
        assertEquals(LeaveKind.GONE_FROM_AREA, last.exits().get(0).kind());
    }
}
