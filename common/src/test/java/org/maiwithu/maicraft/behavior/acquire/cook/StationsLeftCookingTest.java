// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.cook;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.result.Problem;

/** 投完料就走的加工站批次：同站同产物换旧挂新摘计时、站与产物分开记、按回数挑、划掉摘计时、怎么跟 LLM 说。 */
class StationsLeftCookingTest {

    /** 记下挂了哪些计时、摘了哪些的替身：编号从 1 起，挂满了按 full 为空。 */
    private static final class RecordedTimers implements FurnacesLeftCooking.SetsTimers {
        final List<String> notes = new ArrayList<>();
        final List<Integer> afterSeconds = new ArrayList<>();
        final List<Integer> cancelled = new ArrayList<>();
        boolean full;

        @Override public Optional<Integer> set(int seconds, String note, long gameTick) {
            if (full) return Optional.empty();
            notes.add(note);
            afterSeconds.add(seconds);
            return Optional.of(notes.size());
        }

        @Override public void cancel(int timerId) {
            cancelled.add(timerId);
        }
    }

    // 一批 16 个粗铁投进进料箱（(6, 64, 0)），出料箱在 (10, 64, 0)，400 刻（20 秒）后回来检查。
    private static LeftStationBatch batch(String station, String resultItemId, String resultName, int loaded,
            long now) {
        return new LeftStationBatch(station, "smelt", new WorldPosition(6, 64, 0, "minecraft:overworld"),
                new WorldPosition(10, 64, 0, "minecraft:overworld"), "minecraft:iron_ingot_from_smelting_raw_iron",
                resultItemId, resultName, "minecraft:raw_iron", "粗铁", loaded, loaded, loaded,
                now, now + 400L, null);
    }

    @Test
    void leavingSetsATimerAndCountsTheLeave() {
        RecordedTimers timers = new RecordedTimers();
        StationsLeftCooking left = new StationsLeftCooking(timers);
        LeftStationBatch stored = left.leave(batch("鼓风站", "minecraft:iron_ingot", "铁锭", 16, 1000));
        // 计时比估的可取时刻晚一秒叫，备注说清回哪座站取什么。
        assertEquals(List.of(21), timers.afterSeconds);
        assertEquals("回加工站「鼓风站」出料箱 (10, 64, 0) 取铁锭 ×16", timers.notes.getFirst());
        assertEquals(1, stored.timerId());
        assertEquals(1, left.timesLeft());
        assertEquals(20, stored.readyInSeconds());
        Problem problem = left.lastLeft();
        assertEquals(Problem.Kind.WRONG_TIME, problem.kind());
        assertEquals("已投料进加工站先去干别的：加工站「鼓风站」已投入 16 个粗铁，预计产出 16 个铁锭，"
                + "约 20 秒后到出料箱 (10, 64, 0) 取货", problem.message());
        assertTrue(problem.suggestion().contains("计时 1 到点"));
        assertTrue(problem.suggestion().contains("obtain minecraft:iron_ingot"));
    }

    @Test
    void sameStationSameResultReplacesTheOldBatchAndDropsItsTimer() {
        RecordedTimers timers = new RecordedTimers();
        StationsLeftCooking left = new StationsLeftCooking(timers);
        left.leave(batch("鼓风站", "minecraft:iron_ingot", "铁锭", 16, 0));
        // 同一座站同一样产物再投一批：旧计时摘掉，只记新的一批。
        left.leave(batch("鼓风站", "minecraft:iron_ingot", "铁锭", 8, 100));
        assertEquals(List.of(1), timers.cancelled);
        assertEquals(8, left.atStation("鼓风站", "minecraft:iron_ingot").orElseThrow().loaded());
        assertEquals(2, left.atStation("鼓风站", "minecraft:iron_ingot").orElseThrow().timerId());
        assertEquals(1, left.runningFor("minecraft:iron_ingot", "minecraft:overworld").size());
        assertEquals(2, left.timesLeft());
    }

    @Test
    void differentStationOrDifferentResultAreKeptApart() {
        RecordedTimers timers = new RecordedTimers();
        StationsLeftCooking left = new StationsLeftCooking(timers);
        left.leave(batch("鼓风站", "minecraft:iron_ingot", "铁锭", 16, 0));
        // 换一座站烧同一样东西：两批都在，谁的计时也不摘。
        left.leave(batch("另一座站", "minecraft:iron_ingot", "铁锭", 8, 0));
        // 同一座站换了产物：也分开记。
        left.leave(batch("鼓风站", "minecraft:gold_ingot", "金锭", 4, 0));
        assertEquals(List.of(), timers.cancelled);
        assertEquals(3, left.timesLeft());
        assertEquals(2, left.runningFor("minecraft:iron_ingot", null).size());
        assertEquals(1, left.runningFor("minecraft:gold_ingot", null).size());
        assertEquals(8, left.atStation("另一座站", "minecraft:iron_ingot").orElseThrow().loaded());
        assertEquals(16, left.atStation("鼓风站", "minecraft:iron_ingot").orElseThrow().loaded());
    }

    @Test
    void clearedBatchHasItsTimerDropped() {
        RecordedTimers timers = new RecordedTimers();
        StationsLeftCooking left = new StationsLeftCooking(timers);
        left.leave(batch("鼓风站", "minecraft:iron_ingot", "铁锭", 16, 0));
        left.leave(batch("另一座站", "minecraft:iron_ingot", "铁锭", 16, 0));
        left.clear("鼓风站", "minecraft:iron_ingot");
        assertTrue(left.atStation("鼓风站", "minecraft:iron_ingot").isEmpty());
        assertEquals(List.of(1), timers.cancelled);
        assertEquals(1, left.runningFor("minecraft:iron_ingot", null).size());
    }

    @Test
    void sinceMarkPicksWhatThisRunLeft() {
        StationsLeftCooking left = new StationsLeftCooking(FurnacesLeftCooking.SetsTimers.NONE);
        left.leave(batch("鼓风站", "minecraft:iron_ingot", "铁锭", 16, 0));
        int mark = left.timesLeft();
        assertTrue(left.since(mark).isEmpty());
        left.leave(batch("另一座站", "minecraft:iron_ingot", "铁锭", 8, 100));
        assertEquals(List.of("另一座站"), left.since(mark).stream().map(LeftStationBatch::stationName).toList());
        assertEquals(2, left.since(0).size());
    }

    @Test
    void runningForFiltersByDimension() {
        StationsLeftCooking left = new StationsLeftCooking(FurnacesLeftCooking.SetsTimers.NONE);
        left.leave(batch("鼓风站", "minecraft:iron_ingot", "铁锭", 16, 0));
        assertEquals(1, left.runningFor("minecraft:iron_ingot", "minecraft:overworld").size());
        assertTrue(left.runningFor("minecraft:iron_ingot", "minecraft:the_nether").isEmpty());
        assertTrue(left.runningFor("minecraft:gold_ingot", "minecraft:overworld").isEmpty());
        // dimension 给 null 时不分维度。
        assertEquals(1, left.runningFor("minecraft:iron_ingot", null).size());
    }

    @Test
    void fullTimersStillRecordTheBatchWithoutAnId() {
        RecordedTimers timers = new RecordedTimers();
        timers.full = true;
        StationsLeftCooking left = new StationsLeftCooking(timers);
        LeftStationBatch stored = left.leave(batch("鼓风站", "minecraft:iron_ingot", "铁锭", 16, 0));
        assertNull(stored.timerId());
        assertTrue(left.lastLeft().suggestion().startsWith("计时挂满了没挂上，约 20 秒后再 obtain"));
    }

    @Test
    void lastLeftWithoutAnyRecordThrows() {
        StationsLeftCooking left = new StationsLeftCooking(FurnacesLeftCooking.SetsTimers.NONE);
        IllegalStateException thrown = assertThrows(IllegalStateException.class, left::lastLeft);
        assertEquals("没有留下过箱式加工站批次，不该问怎么说", thrown.getMessage());
    }
}
