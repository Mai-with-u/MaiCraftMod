// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.sources;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;

import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import org.maiwithu.maicraft.behavior.acquire.FakeBackpack;
import org.maiwithu.maicraft.behavior.acquire.FakeOffhand;
import org.maiwithu.maicraft.behavior.acquire.FakeTags;
import org.maiwithu.maicraft.behavior.acquire.StubTick;
import org.maiwithu.maicraft.behavior.acquire.ScriptedSource;
import org.maiwithu.maicraft.behavior.acquire.spi.AcquisitionCost;
import org.maiwithu.maicraft.behavior.acquire.engine.ItemAcquisition;
import org.maiwithu.maicraft.behavior.acquire.observe.DecisionLogs;
import org.maiwithu.maicraft.behavior.acquire.observe.DecisionReplay;
import org.maiwithu.maicraft.behavior.acquire.spi.CookingLeftBehind;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceContext;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceQuote;
import org.maiwithu.maicraft.behavior.acquire.spi.WantedItem;
import org.maiwithu.maicraft.behavior.inventory.containers.ContainerChooser.Candidate;
import org.maiwithu.maicraft.behavior.inventory.containers.ContainerChooser.Lid;
import org.maiwithu.maicraft.behavior.inventory.containers.SpotsContainers;
import org.maiwithu.maicraft.behavior.permission.Protection;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;

/** 从开箱、更新经验到引擎重新选路。替身只在动手时给出实际库存。 */
class OpeningHistoryTest implements SpotsContainers {
    private final ItemRequest iron = new ItemRequest(WantedItem.ofItem("minecraft:iron_ingot"), 10, "工具");
    private final FakeBackpack bag = new FakeBackpack(36);
    private final List<Candidate> boxes = new ArrayList<>();
    private final List<String> visits = new ArrayList<>();
    private final List<Integer> origins = new ArrayList<>();
    private WorldPosition here = WorldPosition.here(0, 64, 0);
    private int stock;

    private Candidate box(int x, String type) {
        return box(x, type, null);
    }

    private Candidate box(int x, String type, List<String> contents) {
        return new Candidate(type, type, WorldPosition.here(x, 64, 0), contents, true, Math.abs(x - here.x()),
                false, true, Lid.CLEAR, false);
    }

    @Override public List<Candidate> around(BlockPos center, int radius) {
        origins.add(center.getX());
        return boxes.stream().map(c -> box(c.at().x(), c.blockTypeId(), c.knownContents())).toList();
    }

    @Override public boolean scanComplete() { return true; }

    @Override public Optional<Candidate> at(WorldPosition at) {
        return boxes.stream().filter(c -> c.at().equals(at)).findFirst();
    }

    /** 第一眼里有多少与这次搬走多少分开交代。 */
    private record Open(int count, Runnable move) implements Action, ReportsTakeSettlement {
        @Override public ActionStatus tick(TickContext tick) {
            move.run();
            return ActionStatus.done();
        }
        @Override public String describe() { return "开箱"; }
        @Override public TakeSettlement settlement() { return TakeSettlement.none(); }
        @Override public Optional<Problem> openFailure() { return Optional.empty(); }
        @Override public OptionalInt firstCount() { return OptionalInt.of(count); }
    }

    private ContainerSource source() {
        return source(new OpeningHistory());
    }

    private ContainerSource source(OpeningHistory history) {
        var protection = new Protection((dim, x, y, z) -> Optional.empty(), List::of, name -> Optional.empty(), "自己");
        return new ContainerSource(this, new FakeTags(), protection, (container, requests, permissions) ->
                Optional.of(new Open(stock, () -> {
                    here = container.at();
                    boxes.removeIf(c -> c.at().equals(here));
                    int need = requests.getFirst().count();
                    visits.add(here.x() + "缺" + need);
                    if (stock > 0) bag.add(iron.wanted().itemId(), Math.min(stock, need));
                    stock = 10;
                })), ignored -> false, () -> 0L, history);
    }

    private void teach(ContainerSource source, int x, String type, int count) {
        boxes.add(box(x, type));
        stock = count;
        var context = SourceContext.unscoped(here, Permissions.DEFAULT);
        var offer = assertInstanceOf(SourceQuote.Offer.class, source.quote(iron, context));
        var status = source.begin(iron, offer, context).orElseThrow().tick(new StubTick(0));
        if (count > 0) assertInstanceOf(ActionStatus.Done.class, status);
        else assertInstanceOf(ActionStatus.Failed.class, status);
        bag.stacks.clear();
        here = WorldPosition.here(0, 64, 0);
    }

    @Test
    void 估算和动手都选经常够的那类箱子_扑空从现场走_只拿到六件就只补四件() {
        var history = new OpeningHistory();
        var source = source(history);
        for (int i = 15; i < 55; i++) {
            teach(source, i, "木箱", 0);
            teach(source, -i, "木桶", 12);
        }
        // 重进后旧的容器来源已经销毁，只凭读回的开箱记录在两个没去过的位置间选择。
        var restored = new OpeningHistory();
        restored.restore(history.snapshot());
        var engine = new ItemAcquisition(List.of(source(restored)), bag, new FakeOffhand(), new FakeTags(),
                () -> here, Optional.empty(), ItemAcquisition.DEFAULT_MAX_DEPTH);
        for (int first : List.of(0, 6)) {
            here = WorldPosition.here(0, 64, 0);
            boxes.add(box(2, "木箱"));
            boxes.add(box(10, "木桶"));
            visits.clear();
            var estimate = engine.estimate(iron, Permissions.DEFAULT);
            assertTrue(estimate.how().contains("首次开箱"), estimate.how());
            assertNull(estimate.forecast().upperTicks());
            assertTrue(visits.isEmpty());
            origins.clear();
            bag.stacks.clear();
            bag.add(iron.wanted().itemId(), 3);
            stock = first;
            Action run = engine.need(iron, Permissions.DEFAULT);
            ActionStatus status = ActionStatus.running();
            for (int i = 1; i <= 50 && status instanceof ActionStatus.Running; i++) status = run.tick(new StubTick(i));
            assertInstanceOf(ActionStatus.Done.class, status);
            assertEquals(List.of("10缺10", "2缺" + (10 - first)), visits);
            assertTrue(origins.contains(10), origins.toString());
            assertEquals(13, bag.stacks.stream().mapToInt(stack -> stack.count()).sum());
        }
    }

    @Test
    void 两箱同侧顺路拿够_换到另一侧就一次直取() {
        for (int second : List.of(50, -50)) {
            here = WorldPosition.here(0, 64, 0);
            bag.stacks.clear();
            boxes.clear();
            visits.clear();
            boxes.add(box(40, "木箱", List.of(iron.wanted().itemId())));
            boxes.add(box(second, "木箱", List.of(iron.wanted().itemId())));
            // 两次开箱各折四十格，同侧共一百三十，异侧无法直接连走。一次直取折一百五十格。
            var direct = new ScriptedSource("一次拿够", bag).answer(new SourceQuote.Offer(
                    "一次拿够", 2, new AcquisitionCost(0, 15), null));
            var engine = new ItemAcquisition(List.of(source(), direct), bag, new FakeOffhand(), new FakeTags(),
                    () -> here, Optional.empty(), ItemAcquisition.DEFAULT_MAX_DEPTH);
            var estimate = engine.estimate(iron.just(2), Permissions.DEFAULT);
            if (second == 50) {
                assertEquals(WorldPosition.here(50, 64, 0), estimate.ending().at());
                assertEquals(130 * AcquisitionCost.ticksPerBlock(), estimate.ending().ticks(), 1);
            } else {
                assertTrue(estimate.how().contains("一次拿够"), estimate.how());
            }
            assertTrue(visits.isEmpty());
            stock = 1;
            Action run = engine.need(iron.just(2), Permissions.DEFAULT);
            ActionStatus status = ActionStatus.running();
            for (int i = 1; i <= 50 && status instanceof ActionStatus.Running; i++) status = run.tick(new StubTick(i));
            assertInstanceOf(ActionStatus.Done.class, status);
            assertEquals(second == 50 ? List.of("40缺2", "50缺1") : List.of(), visits);
        }
    }

    @Test
    void 记得有货的第一箱实际已空_改拿第二箱_回放保留两次开箱证据(@TempDir Path dir) throws Exception {
        String previous = System.setProperty(DecisionLogs.DIRECTORY_PROPERTY, dir.toString());
        try {
            boxes.add(box(2, "木箱", List.of(iron.wanted().itemId())));
            boxes.add(box(10, "木桶", List.of(iron.wanted().itemId())));
            var engine = new ItemAcquisition(List.of(source()), bag, new FakeOffhand(), new FakeTags(),
                    () -> here, Optional.empty(), ItemAcquisition.DEFAULT_MAX_DEPTH, CookingLeftBehind.NONE,
                    DecisionLogs.optIn("世界", () -> null));
            stock = 0;
            Action run = engine.need(iron.just(1), Permissions.DEFAULT);
            ActionStatus status = ActionStatus.running();
            for (int i = 1; i <= 50 && status instanceof ActionStatus.Running; i++) status = run.tick(new StubTick(i));
            assertInstanceOf(ActionStatus.Done.class, status);
            assertEquals(List.of("2缺1", "10缺1"), visits);
            var records = DecisionReplay.read(dir);
            var record = records.getFirst();
            assertEquals("empty_chest", record.fallbacks().getFirst().kind());
            assertEquals(0, record.evidence().getFirst().openedCount());
            assertEquals(-1, record.evidence().get(1).openedCount());
            assertEquals(10, record.evidence().getLast().openedCount());
            var samples = DecisionReplay.evidenceSamples(records);
            assertEquals("empty", samples.getFirst().stock());
            assertEquals("enough", samples.getLast().stock());
            assertEquals(2, samples.getLast().asks());
        } finally {
            if (previous == null) System.clearProperty(DecisionLogs.DIRECTORY_PROPERTY);
            else System.setProperty(DecisionLogs.DIRECTORY_PROPERTY, previous);
        }
    }

    @Test
    void 同位置不重复计数_部分有货不会冒充够数_旧观察淡忘且不跨维度或物品() {
        var history = new OpeningHistory();
        for (int i = 1; i <= 40; i++) history.observe(box(i, "木桶"), iron, 6, 0);
        var bounds = history.estimates(null, iron, 0).get("木桶");
        assertTrue(bounds.enoughLower() < .1 && bounds.anyUpper() > .9);
        history.observe(box(1, "木桶"), iron, 15, 0);
        assertEquals(bounds, history.estimates(null, iron, 0).get("木桶"), "重复开箱不增加权重");
        assertTrue(history.estimates(null, iron.just(4), 1).get("木桶").enoughLower() > .8);
        assertTrue(history.estimates(null, iron.just(4), 240000).get("木桶").enoughLower() < .1);
        assertTrue(history.estimates("另一个维度", iron, 1).isEmpty());
        var coal = new ItemRequest(WantedItem.ofItem("minecraft:coal"), 10, "燃料");
        assertTrue(history.estimates(null, coal, 1).isEmpty());
    }
}
