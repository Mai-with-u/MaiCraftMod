// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.observe;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.maiwithu.maicraft.behavior.acquire.spi.AcquisitionCost;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceQuote;
import org.maiwithu.maicraft.behavior.acquire.spi.WantedItem;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.task.ActionStatus;

/** 决策旁路记录：按存档与角色分开落 JSONL，读回后按来源与需求量统计，未结算的不冒充空手而回。 */
class DecisionObservationTest {

    @TempDir Path temp;

    @Test
    void 决策记录按存档与角色分开写成一行_收场后能原样读回() throws Exception {
        JsonlDecisionLog log = new JsonlDecisionLog(temp, "world-1", () -> "player-1");
        ItemRequest request = new ItemRequest(WantedItem.ofItem("minecraft:oak_log"), 5, "备料");
        DecisionTrace trace = log.begin(request, 2);
        trace.plan(List.of("记得的箱子｜记得的箱子｜5件｜代价42"),
                List.of("记得的箱子｜记得的箱子｜5件｜代价42"));
        trace.chosen("记得的箱子", "container",
                new SourceQuote.Offer("记得的箱子", 5, new AcquisitionCost(10, 2), null, "10,64,5"));
        trace.observe(100, ActionStatus.running(), 2, List.of(), WorldPosition.here(1, 64, 2));
        trace.observe(140, ActionStatus.done(), 7, List.of("合成（一件都没拿到）"),
                WorldPosition.here(1, 64, 2));

        Path file = temp.resolve("world-1").resolve("player-1").resolve("decisions.jsonl");
        assertTrue(Files.exists(file), "按存档与角色分目录写出");
        List<DecisionRecord> records = DecisionReplay.read(temp);
        assertEquals(1, records.size());
        DecisionRecord record = records.getFirst();
        assertEquals("minecraft:oak_log", record.request());
        assertEquals(5, record.requested());
        assertEquals(100, record.startedTick());
        assertEquals("记得的箱子", record.source());
        assertEquals("done", record.outcome());
        assertEquals(5, record.gained());
        assertEquals(40, record.durationTicks());
        assertEquals("1,64,2", record.startedAt());
        assertEquals("1,64,2", record.endedAt());
        assertFalse(record.evidence().isEmpty(), "记下当时能看见的全部报价");
        assertFalse(record.candidates().isEmpty());
        assertTrue(record.selectionReason().contains("按总代价选中"), record.selectionReason());
        assertEquals(List.of("记得的箱子｜10,64,5"), record.attempts());
    }

    @Test
    void 没走到收场就关掉记成未知_不混成空手而回() throws Exception {
        JsonlDecisionLog log = new JsonlDecisionLog(temp, "world-2", () -> "player-2");
        ItemRequest request = new ItemRequest(WantedItem.ofItem("minecraft:coal"), 1, "燃料");
        DecisionTrace trace = log.begin(request, 0);
        trace.observe(20, ActionStatus.running(), 0, List.of(), WorldPosition.here(1, 64, 2));
        trace.abandon();

        DecisionRecord record = DecisionReplay.read(temp).getFirst();
        assertEquals("unknown", record.outcome());
        assertEquals(-1, record.endedTick());
        assertEquals(-1, record.durationTicks());
        assertEquals(0, record.gained());
    }

    @Test
    void 离线回放按来源与需求量分组算完成时间最慢一成与白跑率() {
        DecisionRecord doneFast = record("1", 2, 0, 100, 2, "done", 90);
        DecisionRecord doneSlow = record("2", 3, 10, 210, 3, "done", 190);
        DecisionRecord whiteRun = record("3", 2, 0, 50, 0, "failed", 40);
        DecisionRecord unknown = record("4", 2, 0, -1, 0, "unknown", 0);

        Map<String, DecisionReplay.Summary> summary = DecisionReplay.summarize(
                List.of(doneFast, doneSlow, whiteRun, unknown));

        DecisionReplay.Summary group = summary.get("箱子 / 2-4件");
        assertEquals(4, group.decisions());
        assertEquals(3, group.finished());
        assertEquals(2, group.done());
        assertEquals(1, group.failed());
        assertEquals(1, group.unknown());
        assertEquals(1.0 / 3, group.whiteRunRate(), 1e-9, "未结算的未知不拉低白跑率");
        assertEquals(100, group.medianTicks());
        assertEquals(200, group.slowestTenPercentMeanTicks());
        assertEquals(10, group.medianAbsEstimateErrorTicks());
    }

    @Test
    void 离线回放能按开始时刻切出后续场次的记录() {
        DecisionRecord early = record("1", 2, 0, 100, 2, "done", 90);
        DecisionRecord late = record("2", 2, 500, 600, 2, "done", 90);

        List<DecisionRecord> later = DecisionReplay.startedAtOrAfter(List.of(early, late), 500);

        assertEquals(List.of(late), later, "后续场次不混进更早的记录");
    }

    private static DecisionRecord record(String id, int requested, long start, long end, int gained,
            String outcome, double estimated) {
        return new DecisionRecord(id, start, end, "minecraft:oak_log", requested, List.of(), "箱子", "container",
                estimated, gained, outcome, "failed".equals(outcome) ? "not_found" : "", List.of());
    }

    @Test
    void 先开箱后合成_全程耗时不归给最后一处() throws Exception {
        var log = new JsonlDecisionLog(temp, "world-1", () -> "player-1");
        var trace = log.begin(new ItemRequest(WantedItem.ofItem("minecraft:oak_log"), 1, "备料"), 0);
        trace.chosen("箱子", "container", new SourceQuote.Offer("箱子", 1, new AcquisitionCost(43, 0), null));
        trace.observe(5, ActionStatus.running(), 0, List.of(), WorldPosition.here(0, 64, 0));
        trace.chosen("合成", "craft", new SourceQuote.Offer("合成", 1, new AcquisitionCost(86, 0), null));
        trace.observe(605, ActionStatus.done(), 1, List.of("箱子里没有"), WorldPosition.here(0, 64, 0));
        var records = DecisionReplay.read(temp);
        assertEquals(600, records.getFirst().estimatedTicks());
        var summary = DecisionReplay.summarize(records);
        assertEquals(0, summary.get("箱子 → 合成 / 1件").medianAbsEstimateErrorTicks());
    }

    @Test
    void 十一条完整样本只取最慢一条和次慢的一成_中断不参与时长() {
        var records = new ArrayList<DecisionRecord>();
        for (int i = 0; i < 10; i++) records.add(record("短" + i, 1, 0, 100, 1, "done", 100));
        records.add(record("长", 1, 0, 1200, 1, "done", 1200));
        records.add(record("断线", 1, 0, 9999, 0, "unknown", 0));
        var summary = DecisionReplay.summarize(records).get("箱子 / 1件");
        assertEquals(11, summary.finished());
        assertEquals(1100, summary.slowestTenPercentMeanTicks(), 1e-9);
    }
}
