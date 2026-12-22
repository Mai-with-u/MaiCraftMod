// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.observe;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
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
import org.maiwithu.maicraft.kernel.result.Change;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.CollectedRecords;

/** 决策旁路记录：按存档与角色分开落 JSONL，读回后按来源与需求量统计，未结算的不冒充空手而回。 */
class DecisionObservationTest {

    @TempDir Path temp;

    @Test
    void 决策记录按存档与角色分开写成一行_收场后能原样读回() throws Exception {
        JsonlDecisionLog log = new JsonlDecisionLog(temp, "world-1", () -> "player-1");
        ItemRequest request = new ItemRequest(WantedItem.ofItem("minecraft:oak_log"), 5, "备料");
        DecisionTrace trace = log.begin(request, 2);
        trace.plan(List.of("记得的箱子｜记得的箱子｜5件｜代价42"),
                List.of(new EvidenceEntry("记得的箱子｜记得的箱子｜5件｜代价42", 5, "10,64,5", "", "")));
        trace.chosen("记得的箱子", "container",
                new SourceQuote.Offer("记得的箱子", 5, new AcquisitionCost(10, 2), null, "10,64,5"));
        trace.observe(100, ActionStatus.running(), 2, WorldPosition.here(1, 64, 2));
        trace.observe(140, ActionStatus.done(), 7, WorldPosition.here(1, 64, 2));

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
        assertEquals("10,64,5", record.evidence().getFirst().at(), "证据里的箱子带位置");
        assertFalse(record.candidates().isEmpty());
        assertTrue(record.selectionReason().contains("按总代价选中"), record.selectionReason());
        assertEquals(List.of("记得的箱子｜10,64,5"), record.attempts());
    }

    @Test
    void 没走到收场就关掉记成未知_不混成空手而回() throws Exception {
        JsonlDecisionLog log = new JsonlDecisionLog(temp, "world-2", () -> "player-2");
        ItemRequest request = new ItemRequest(WantedItem.ofItem("minecraft:coal"), 1, "燃料");
        DecisionTrace trace = log.begin(request, 0);
        trace.observe(20, ActionStatus.running(), 0, WorldPosition.here(1, 64, 2));
        trace.abandon();

        DecisionRecord record = DecisionReplay.read(temp).getFirst();
        assertEquals("unknown", record.outcome());
        assertEquals(-1, record.endedTick());
        assertEquals(-1, record.durationTicks());
        assertEquals(0, record.gained());
    }

    @Test
    void 走空的决策_记录里留回退来源与失败位置_回放算一次白跑() throws Exception {
        JsonlDecisionLog log = new JsonlDecisionLog(temp, "world-1", () -> "player-1");
        DecisionTrace trace = log.begin(request("minecraft:oak_log", 2), 0);
        trace.chosen("记得的箱子", "container", offerAt("记得的箱子", 2, 10, 64, 5));
        trace.observe(10, ActionStatus.running(), 0, WorldPosition.here(10, 64, 6));
        trace.fellBack("记得的箱子", "empty_chest");
        trace.observe(50, ActionStatus.failed(Problem.of(Problem.Kind.NEED_ITEM, "问遍各来源没拿到")), 0,
                WorldPosition.here(10, 64, 6));

        DecisionRecord record = DecisionReplay.read(temp).getFirst();
        assertEquals(List.of(new Fallback("记得的箱子", "10,64,5", "empty_chest")), record.fallbacks(),
                "走空的来源连失败发生在哪一格一起记");
        assertEquals("failed", record.outcome());
        Map<String, DecisionReplay.Summary> summary = DecisionReplay.summarize(List.of(record));
        assertEquals(1.0, summary.get("记得的箱子 / 2-4件").whiteRunRate(), 1e-9, "走空算一次白跑");
    }

    @Test
    void 箱子被拆走与开箱是空的_记录里分开_回放只把开箱确认的算空箱() {
        DecisionRecord gone = 走空记录("gone", "20,64,3", "target_gone");
        DecisionRecord empty = 走空记录("empty", "21,64,3", "empty_chest");

        List<DecisionReplay.ChestEvidence> samples = DecisionReplay.evidenceSamples(List.of(gone, empty));

        DecisionReplay.ChestEvidence goneSample = sampleAt(samples, "20,64,3");
        assertFalse("empty".equals(goneSample.stock()), "被拆走不是开箱确认的空箱");
        assertEquals("empty", sampleAt(samples, "21,64,3").stock(), "开箱看了确认一件没有才算空箱");
    }

    @Test
    void 被打断又回来_记录里有一段中断_回放算出中断一次与中断刻数() throws Exception {
        JsonlDecisionLog log = new JsonlDecisionLog(temp, "world-1", () -> "player-1");
        DecisionTrace trace = log.begin(request("minecraft:oak_log", 2), 0);
        trace.observe(10, ActionStatus.running(), 0, WorldPosition.here(1, 64, 2));
        trace.observe(50, ActionStatus.done(), 2, WorldPosition.here(1, 64, 2));

        DecisionRecord record = DecisionReplay.read(temp).getFirst();
        assertEquals(List.of(new Interruption(11, 50)), record.interruptions(),
                "从没推进的第一刻起，到回到这次拿东西的那一刻止记一段");
        Map<String, DecisionReplay.Summary> summary = DecisionReplay.summarize(List.of(record));
        assertEquals(1.0, summary.get("未选出来源 / 2-4件").interruptionsPerDecision(), 1e-9);
        assertEquals(39, summary.get("未选出来源 / 2-4件").interruptionTicks());
    }

    @Test
    void 途中记账口记下用掉与丢掉的_抄进记录_动过预留的回放数得出() throws Exception {
        JsonlDecisionLog log = new JsonlDecisionLog(temp, "world-1", () -> "player-1");
        DecisionTrace trace = log.begin(request("minecraft:oak_log", 2), 0);
        CollectedRecords collected = new CollectedRecords();
        RecordingRecords records = new RecordingRecords(collected, trace);
        records.change(new Change(Change.Kind.ITEM_DROPPED, "minecraft:cobblestone", 64, "腾背包丢掉"));
        records.change(new Change(Change.Kind.ITEM_CONSUMED, "minecraft:coal", 3, "烧炼", 1));
        records.change(new Change(Change.Kind.ITEM_GAINED, "minecraft:oak_log", 2, null));
        trace.observe(30, ActionStatus.done(), 2, WorldPosition.here(1, 64, 2));

        assertEquals(3, collected.changes.size(), "记账原样交给发起任务的记账口");
        DecisionRecord record = DecisionReplay.read(temp).getFirst();
        assertEquals(List.of(new Consumption("dropped", "minecraft:cobblestone", 64, 0),
                new Consumption("consumed", "minecraft:coal", 3, 1)), record.consumed(), "入包的不算消耗");
        assertEquals(1, DecisionReplay.summarize(List.of(record))
                .get("未选出来源 / 2-4件").reservedOverspend(), "误花预留按动掉的预留件数算");
    }

    @Test
    void 旧格式的记录仍能读回_新字段缺失时统计跳过那一项() throws Exception {
        Path file = temp.resolve("world-1").resolve("player-1").resolve("decisions.jsonl");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "{\"id\":\"旧\",\"started_tick\":5,\"ended_tick\":45,\"request\":\"minecraft:oak_log\","
                + "\"requested\":2,\"source\":\"箱子\",\"via\":\"container\",\"estimated_ticks\":40,"
                + "\"gained\":0,\"outcome\":\"failed\",\"failure_type\":\"need_item\","
                + "\"fallbacks\":[\"箱子（做完了，但一件都没拿到）\"],\"evidence\":[\"箱子｜箱子｜2件｜代价40\"]}\n",
                StandardCharsets.UTF_8);

        List<DecisionRecord> records = DecisionReplay.read(temp);
        assertEquals(1, records.size());
        DecisionRecord record = records.getFirst();
        assertEquals(List.of(new Fallback("箱子（做完了，但一件都没拿到）", "", "")), record.fallbacks(),
                "旧格式的回退只留来源名");
        assertTrue(record.consumed().isEmpty());
        assertTrue(record.interruptions().isEmpty());
        assertEquals(-1, record.estimateLowerTicks(), 1e-9);
        assertEquals(-1, record.estimateUpperTicks(), 1e-9);
        assertEquals(0, record.quoteNanos());
        DecisionReplay.Summary summary = DecisionReplay.summarize(records).get("箱子 / 2-4件");
        assertEquals(40, summary.medianTicks(), 1e-9, "旧记录照常算时长");
        assertEquals(0, summary.interruptionTicks(), "没有中断字段的记录不参与中断统计");
        assertEquals(0, summary.medianQuoteNanosPerTick(), 1e-9, "没有问价开销的记录不参与每刻开销统计");
        assertTrue(DecisionReplay.evidenceSamples(records).isEmpty(), "旧证据没有位置，进不了按箱统计");
    }

    @Test
    void 开关关着时_什么都不写() throws Exception {
        String previous = System.setProperty(DecisionLogs.DIRECTORY_PROPERTY, "");
        try {
            DecisionLog log = DecisionLogs.optIn("world-1", () -> null);
            assertEquals(DecisionLog.NONE, log);
            DecisionTrace trace = log.begin(request("minecraft:oak_log", 1), 0);
            assertFalse(trace.active());
            trace.plan(List.of(), List.of());
            trace.chosen("箱子", "container", offerAt("箱子", 1, 0, 64, 0));
            trace.fellBack("箱子", "empty_chest");
            trace.consumed(new Consumption("dropped", "minecraft:cobblestone", 1, 0));
            trace.quotedFor(12345);
            trace.observe(10, ActionStatus.done(), 1, WorldPosition.here(0, 64, 0));
            trace.abandon();
            assertTrue(DecisionReplay.read(temp).isEmpty(), "没开目录时一个文件都不落");
        } finally {
            if (previous == null) System.clearProperty(DecisionLogs.DIRECTORY_PROPERTY);
            else System.setProperty(DecisionLogs.DIRECTORY_PROPERTY, previous);
        }
    }

    @Test
    void 预测区间只有下界_能读回_上界缺的原因写在记录里() throws Exception {
        JsonlDecisionLog log = new JsonlDecisionLog(temp, "world-1", () -> "player-1");
        DecisionTrace trace = log.begin(request("minecraft:oak_log", 2), 0);
        trace.chosen("记得的箱子", "container", offerAt("记得的箱子", 2, 10, 64, 5));
        trace.observe(10, ActionStatus.done(), 2, WorldPosition.here(10, 64, 6));

        DecisionRecord record = DecisionReplay.read(temp).getFirst();
        assertEquals(140, record.estimateLowerTicks(), 1e-9, "下界先落点估计：走路折刻，连上动手的动作数");
        assertEquals(-1, record.estimateUpperTicks(), 1e-9);
        assertTrue(record.estimateNote().contains("上界"), record.estimateNote());
        DecisionReplay.Summary summary = DecisionReplay.summarize(List.of(record)).get("记得的箱子 / 2-4件");
        assertEquals(0, summary.medianTicks(), 1e-9, "一按刻结束的记录时长为 0，照常统计");
        assertEquals(140, summary.medianAbsEstimateErrorTicks(), 1e-9, "只有下界的记录照常算点估计误差");
    }

    @Test
    void 同一只箱子在两条记录里各问一次_回放的证据只算一个样本() {
        DecisionRecord first = 问过箱子("1", "30,64,2", 5);
        DecisionRecord second = 问过箱子("2", "30,64,2", 5);

        List<DecisionReplay.ChestEvidence> samples = DecisionReplay.evidenceSamples(List.of(first, second));

        assertEquals(1, samples.size(), "同一位置同一库存版本的重复询问只算一个样本");
        assertEquals(2, samples.getFirst().asks(), "原始询问都记着数");
        assertEquals("enough", samples.getFirst().stock(), "报价给得出要的数算够数");
    }

    @Test
    void 证据里的箱子按报价与开箱结果定档_数量未知的不算够数() {
        DecisionRecord unknown = 问过箱子("1", "31,64,2", -1);
        DecisionRecord partial = 问过箱子("2", "32,64,2", 1);

        List<DecisionReplay.ChestEvidence> samples =
                DecisionReplay.evidenceSamples(List.of(unknown, partial));

        assertEquals("unknown", sampleAt(samples, "31,64,2").stock());
        assertEquals("partial", sampleAt(samples, "32,64,2").stock());
    }

    // ———— 造数据的替身 ———

    @Test
    void 回放分清这次缺口和整单_同一箱缺铁不等于缺木头() throws Exception {
        JsonlDecisionLog log = new JsonlDecisionLog(temp, "world-1", () -> "player-1");
        for (String item : List.of("minecraft:iron_ingot", "minecraft:oak_log")) {
            DecisionTrace trace = log.begin(request(item, 10), 0);
            trace.plan(List.of("木箱"), List.of(new EvidenceEntry("木箱", -1, "10,64,5", "", "")));
            trace.chosen("木箱", "container", offerAt("木箱", -1, 10, 64, 5));
            trace.opened(item.equals("minecraft:iron_ingot") ? 1 : 4, 4);
            trace.observe(100, ActionStatus.done(), 10, WorldPosition.here(10, 64, 5));
        }
        var samples = DecisionReplay.evidenceSamples(DecisionReplay.read(temp));
        assertEquals(2, samples.size());
        assertEquals("partial", samples.getFirst().stock());
        assertEquals("enough", samples.getLast().stock());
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

    @Test
    void 先开箱后合成_全程耗时不归给最后一处() throws Exception {
        var log = new JsonlDecisionLog(temp, "world-1", () -> "player-1");
        var trace = log.begin(new ItemRequest(WantedItem.ofItem("minecraft:oak_log"), 1, "备料"), 0);
        trace.chosen("箱子", "container", new SourceQuote.Offer("箱子", 1, new AcquisitionCost(43, 0), null));
        trace.observe(5, ActionStatus.running(), 0, WorldPosition.here(0, 64, 0));
        trace.chosen("合成", "craft", new SourceQuote.Offer("合成", 1, new AcquisitionCost(86, 0), null));
        trace.observe(605, ActionStatus.done(), 1, WorldPosition.here(0, 64, 0));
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


    /** 造一条旧字段组合的记录：没有可见证据、位置与逐次尝试，按空收场。 */
    private static DecisionRecord record(String id, int requested, long start, long end, int gained,
            String outcome, double estimated) {
        return new DecisionRecord(id, start, end, "minecraft:oak_log", requested, List.of(), "箱子", "container",
                estimated, gained, outcome, "failed".equals(outcome) ? "not_found" : "", List.of());
    }

    private static ItemRequest request(String item, int count) {
        return new ItemRequest(WantedItem.ofItem(item), count, "备料");
    }

    private static SourceQuote.Offer offerAt(String source, int count, int x, int y, int z) {
        return new SourceQuote.Offer(source, count, new AcquisitionCost(10, 2), null, "线索").at(WorldPosition.here(x, y, z));
    }

    /** 一条走到空的记录：在指定位置走空，按给定的失败种类划掉。 */
    private static DecisionRecord 走空记录(String id, String chestAt, String fallbackKind) {
        return new DecisionRecord(id, 10, 50, "minecraft:oak_log", 2, "1,64,2", "1,64,2",
                List.of(new EvidenceEntry("记得的箱子｜记得的箱子｜2件｜代价40", 2, chestAt, "", "")),
                List.of("记得的箱子｜记得的箱子｜2件｜代价40"), "记得的箱子", "container", "按总代价选中",
                40, List.of("记得的箱子｜" + chestAt), 0, "failed", "need_item",
                List.of(new Fallback("记得的箱子", chestAt, fallbackKind)),
                List.of(), List.of(), 40, -1, "上界留空：扑空后恢复花费的估法在估算里已有，这条执行记录还没接上", 500);
    }

    /** 一条问过某只箱子的记录：报价给 count 件（-1 数量未知），没动手就结束了。 */
    private static DecisionRecord 问过箱子(String id, String chestAt, int count) {
        return new DecisionRecord(id, 10, 50, "minecraft:oak_log", 2, "1,64,2", "1,64,2",
                List.of(new EvidenceEntry("记得的箱子｜记得的箱子｜" + count + "件｜代价40", count, chestAt, "", "")),
                List.of("记得的箱子｜记得的箱子｜" + count + "件｜代价40"), "记得的箱子", "container", "按总代价选中",
                40, List.of("记得的箱子｜" + chestAt), 2, "done", "",
                List.of(), List.of(), List.of(), 40, -1, "上界留空：扑空后恢复花费的估法在估算里已有，这条执行记录还没接上", 500);
    }

    private static DecisionReplay.ChestEvidence sampleAt(List<DecisionReplay.ChestEvidence> samples, String at) {
        return samples.stream().filter(sample -> sample.at().equals(at)).findFirst().orElseThrow();
    }
}
