// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.acquire.FakeBackpack;
import org.maiwithu.maicraft.behavior.acquire.FakeOffhand;
import org.maiwithu.maicraft.behavior.acquire.FakeTags;
import org.maiwithu.maicraft.behavior.acquire.StubTick;
import org.maiwithu.maicraft.behavior.acquire.ScriptedSource;
import org.maiwithu.maicraft.behavior.acquire.observe.DecisionLog;
import org.maiwithu.maicraft.behavior.acquire.spi.AcquireVia;
import org.maiwithu.maicraft.behavior.acquire.spi.AcquisitionCost;
import org.maiwithu.maicraft.behavior.acquire.spi.CookingLeftBehind;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemSource;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceContext;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceQuote;
import org.maiwithu.maicraft.behavior.acquire.spi.WantedItem;
import org.maiwithu.maicraft.behavior.experience.ActionCosts;
import org.maiwithu.maicraft.behavior.experience.ActionExperience;
import org.maiwithu.maicraft.behavior.experience.ActionAttempt;
import org.maiwithu.maicraft.behavior.experience.AttemptCollector;
import org.maiwithu.maicraft.behavior.experience.AttemptEnd;
import org.maiwithu.maicraft.behavior.experience.CostPart;
import org.maiwithu.maicraft.behavior.experience.CostAmount;
import org.maiwithu.maicraft.behavior.experience.ExperienceMode;
import org.maiwithu.maicraft.behavior.experience.ExperienceModel;
import org.maiwithu.maicraft.behavior.inventory.ReadsReserveShortages;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;

/** 拿东西引擎的真实调用链：每次真正推进的来源动作形成一条确认尝试，关闭档不采集也不改原行为。 */
class AttemptObservationTest {
    private static final String DIM = "minecraft:overworld";
    private static final ItemRequest ORE = new ItemRequest(WantedItem.ofItem("minecraft:raw_iron"), 1, "烧铁");
    private final FakeBackpack bag = new FakeBackpack(36);
    private final List<String> visits = new ArrayList<>();
    private int tick;
    private final ActionCosts costs = new ActionCosts(() -> tick, () -> {});

    private ItemAcquisition engine(AttemptCollector collector, ItemSource... sources) {
        return new ItemAcquisition(List.of(sources), bag, new FakeOffhand(), new FakeTags(),
                () -> new WorldPosition(0, 64, 0, DIM), Optional.empty(), 12, CookingLeftBehind.NONE,
                DecisionLog.NONE, ReadsReserveShortages.NONE, costs, collector);
    }

    private AttemptCollector collector(ActionExperience history) {
        return collector(history, ExperienceMode.OBSERVE);
    }

    private AttemptCollector collector(ActionExperience history, ExperienceMode mode) {
        return new AttemptCollector(history, attempt -> {}, () -> tick, mode);
    }

    private ItemSource source(AcquireVia via, int duration, boolean fail, int deliver) {
        return new ItemSource() {
            @Override public String describe() { return via.name(); }
            @Override public AcquireVia via() { return via; }
            @Override public SourceQuote quote(ItemRequest request, SourceContext context) {
                return new SourceQuote.Offer(describe(), Math.max(1, deliver), new AcquisitionCost(2, 1), null);
            }
            @Override public Optional<Action> begin(ItemRequest request, SourceQuote.Offer offer, SourceContext context) {
                visits.add(describe());
                return Optional.of(new Action() {
                    private int spent;
                    @Override public String describe() { return via.name(); }
                    @Override public ActionStatus tick(TickContext context) {
                        if (++spent < duration) return ActionStatus.progressed();
                        if (deliver > 0) bag.add(request.wanted().itemId(), deliver);
                        if (fail) return ActionStatus.failed(Problem.of(Problem.Kind.UNREACHABLE, "路断了"));
                        return ActionStatus.done();
                    }
                });
            }
        };
    }

    private void perform(Action action) {
        for (int i = 0; i < 800; i++) {
            var result = action.tick(new StubTick(++tick));
            if (result instanceof ActionStatus.Running) continue;
            assertInstanceOf(ActionStatus.Done.class, result);
            return;
        }
        throw new AssertionError("取货没有收尾");
    }

    @Test
    void 来源成功记录动手之后的联合代价_保留原价与原实测样本() {
        var history = new ActionExperience(() -> tick, () -> {}, new ExperienceModel());
        var engine = engine(collector(history), source(AcquireVia.MINE, 5, false, 1));
        perform(engine.need(ORE, Permissions.DEFAULT));
        assertEquals(1, history.size());
        ActionAttempt attempt = history.snapshot().getFirst();
        assertEquals(AttemptEnd.DONE, attempt.end());
        assertEquals(5, attempt.activeTicks());
        assertEquals(5, attempt.includedTicks());
        assertEquals(5, attempt.cost().ticks(), 1e-12);
        assertEquals(56, attempt.rawTicks(), 1e-12);
        assertEquals("minecraft:raw_iron", attempt.key().task());
        assertEquals(DIM, attempt.key().dimension());
        assertEquals(Set.of(CostPart.HP, CostPart.HUNGER, CostPart.WEAR, CostPart.ITEMS), attempt.unobserved());
        assertEquals(5, costs.snapshot().getFirst().actual());
        assertFalse(costs.snapshot().getFirst().failed());
    }

    @Test
    void 失败后换来源两条尝试分开记_部分到手也保留已付代价和缺口() {
        var history = new ActionExperience(() -> tick, () -> {}, new ExperienceModel());
        var engine = engine(collector(history),
                source(AcquireVia.MINE, 4, true, 1),
                source(AcquireVia.CONTAINER, 3, false, 1));
        var two = new ItemRequest(WantedItem.ofItem("minecraft:raw_iron"), 2, "烧铁");
        var action = engine.need(two, Permissions.DEFAULT);
        for (int i = 0; i < 800; i++) {
            var result = action.tick(new StubTick(++tick));
            if (!(result instanceof ActionStatus.Running)) {
                assertInstanceOf(ActionStatus.Done.class, result);
                break;
            }
        }
        assertEquals(2, history.size());
        var first = history.snapshot().getFirst();
        assertEquals(AttemptEnd.BLOCKED, first.end());
        assertEquals("UNREACHABLE", first.failure());
        assertEquals(4, first.cost().ticks(), 1e-12);
        assertEquals(1.0, first.remaining().get("minecraft:raw_iron"), 1e-12);
        var second = history.snapshot().getLast();
        assertEquals(AttemptEnd.DONE, second.end());
        assertEquals(3, second.cost().ticks(), 1e-12);
        assertEquals(1, costs.snapshot().size());
    }

    @Test
    void 取消与未动手不记成失败或成功_关闭档不采集但仍走原路径() {
        var history = new ActionExperience(() -> tick, () -> {}, new ExperienceModel());
        var engine = engine(collector(history), source(AcquireVia.MINE, 20, false, 1));
        var action = engine.need(ORE, Permissions.DEFAULT);
        for (int i = 0; i < 5; i++) action.tick(new StubTick(++tick));
        action.pause();
        tick += 200;
        action.close();
        assertEquals(1, history.size());
        var cancelled = history.snapshot().getFirst();
        assertEquals(AttemptEnd.CANCELLED, cancelled.end());
        assertEquals(3, cancelled.activeTicks());
        assertEquals(3, cancelled.includedTicks());

        var idleHistory = new ActionExperience(() -> tick, () -> {}, new ExperienceModel());
        var idle = engine(collector(idleHistory), source(AcquireVia.MINE, 5, false, 1));
        idle.need(ORE, Permissions.DEFAULT).close();
        assertEquals(0, idleHistory.size());

        var offHistory = new ActionExperience(() -> tick, () -> {}, new ExperienceModel());
        var off = engine(AttemptCollector.disabled(), source(AcquireVia.MINE, 5, false, 1));
        perform(off.need(ORE, Permissions.DEFAULT));
        assertEquals(0, offHistory.size());
        assertEquals(1, costs.snapshot().size());
        assertEquals(List.of("mine"), visits.subList(visits.size() - 1, visits.size()));
    }

    @Test
    void 有实测经历后同批合法来源按预计时间与风险重排_冷启动与观察档保留原序() {
        var context = SourceContext.scoped(new WorldPosition(0, 64, 0, DIM), Permissions.DEFAULT, null, null);
        var slowOffer = new SourceQuote.Offer("慢箱", 1, new AcquisitionCost(1, 1), null, "慢",
                false, new WorldPosition(1, 64, 1, DIM), null);
        var fastOffer = new SourceQuote.Offer("快箱", 1, new AcquisitionCost(1, 1), null, "快",
                false, new WorldPosition(5, 64, 5, DIM), null);
        var slowKey = AcquisitionAttempt.key(new ScriptedSource("慢箱", AcquireVia.CONTAINER, bag),
                ORE, context, slowOffer);
        var fastKey = AcquisitionAttempt.key(new ScriptedSource("快箱", AcquireVia.CONTAINER, bag),
                ORE, context, fastOffer);
        assertEquals(slowKey.compatible(fastKey), true);
        double raw = slowOffer.cost().expectedTicks();
        var history = new ActionExperience(() -> tick, () -> {}, new ExperienceModel());
        for (int i = 0; i < 3; i++) {
            history.observe(new ActionAttempt("slow-" + i, "", "", slowKey, raw, 500, 500,
                    800, 300, 300, 300, 0, CostAmount.time(300), AttemptEnd.DONE, "",
                    true, 800, Map.of(), null, "", -1, "", Set.of()));
            history.observe(new ActionAttempt("fast-" + i, "", "", fastKey, raw, 500, 500,
                    520, 20, 20, 20, 0, CostAmount.time(20), AttemptEnd.DONE, "",
                    true, 520, Map.of(), null, "", -1, "", Set.of()));
        }
        tick = 1000;
        var slow = new ScriptedSource("慢箱", AcquireVia.CONTAINER, bag).answer(slowOffer)
                .onBegin(ScriptedSource.Ending.DELIVER);
        var fast = new ScriptedSource("快箱", AcquireVia.CONTAINER, bag).answer(fastOffer)
                .onBegin(ScriptedSource.Ending.DELIVER);
        var learnedCosts = new ActionCosts(() -> tick, () -> {}, history, ExperienceMode.APPLY);
        perform(new ItemAcquisition(List.of(slow, fast), bag, new FakeOffhand(), new FakeTags(),
                () -> new WorldPosition(0, 64, 0, DIM), Optional.empty(), 12, CookingLeftBehind.NONE,
                DecisionLog.NONE, ReadsReserveShortages.NONE, learnedCosts,
                collector(history, ExperienceMode.APPLY)).need(ORE, Permissions.DEFAULT));
        assertEquals(1, fast.begunTimes());
        assertEquals(0, slow.begunTimes());
        assertEquals(1, bag.stacks.size());

        tick = 1000;
        var fresh = new ActionExperience(() -> tick, () -> {}, new ExperienceModel());
        var coldBag = new FakeBackpack(36);
        var coldSlow = new ScriptedSource("慢箱", AcquireVia.CONTAINER, coldBag).answer(slowOffer)
                .onBegin(ScriptedSource.Ending.DELIVER);
        var coldFast = new ScriptedSource("快箱", AcquireVia.CONTAINER, coldBag).answer(fastOffer)
                .onBegin(ScriptedSource.Ending.DELIVER);
        perform(new ItemAcquisition(List.of(coldSlow, coldFast), coldBag, new FakeOffhand(), new FakeTags(),
                () -> new WorldPosition(0, 64, 0, DIM), Optional.empty(), 12, CookingLeftBehind.NONE,
                DecisionLog.NONE, ReadsReserveShortages.NONE, costs,
                collector(fresh)).need(ORE, Permissions.DEFAULT));
        assertEquals(1, coldSlow.begunTimes());
        assertEquals(0, coldFast.begunTimes());
        assertEquals(1, coldBag.stacks.size());
    }
}
