// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.maiwithu.maicraft.behavior.acquire.FakeBackpack;
import org.maiwithu.maicraft.behavior.acquire.FakeOffhand;
import org.maiwithu.maicraft.behavior.acquire.FakeTags;
import org.maiwithu.maicraft.behavior.acquire.StubTick;
import org.maiwithu.maicraft.behavior.acquire.observe.DecisionLog;
import org.maiwithu.maicraft.behavior.acquire.spi.AcquireVia;
import org.maiwithu.maicraft.behavior.acquire.spi.AcquisitionCost;
import org.maiwithu.maicraft.behavior.acquire.spi.CookingLeftBehind;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemSource;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceContext;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceQuote;
import org.maiwithu.maicraft.behavior.acquire.spi.WantedItem;
import org.maiwithu.maicraft.behavior.experience.ActionAttempt;
import org.maiwithu.maicraft.behavior.experience.ActionCosts;
import org.maiwithu.maicraft.behavior.experience.ActionExperience;
import org.maiwithu.maicraft.behavior.experience.AttemptAtom;
import org.maiwithu.maicraft.behavior.experience.AttemptCollector;
import org.maiwithu.maicraft.behavior.experience.AttemptEnd;
import org.maiwithu.maicraft.behavior.experience.AttemptKey;
import org.maiwithu.maicraft.behavior.experience.AttemptLog;
import org.maiwithu.maicraft.behavior.experience.AttemptRun;
import org.maiwithu.maicraft.behavior.experience.CostAmount;
import org.maiwithu.maicraft.behavior.experience.ExperienceMode;
import org.maiwithu.maicraft.behavior.experience.ExperienceModel;
import org.maiwithu.maicraft.behavior.inventory.ReadsReserveShortages;
import org.maiwithu.maicraft.bootstrap.DecisionExperience;
import org.maiwithu.maicraft.kernel.storage.DocumentStore;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;

/** 拿东西的报价与完整方案：经验只改可比报价，组合、连走、件数与模式边界仍由原挑路决定。 */
class OfferPlanTest {
    private static final String DIM = "minecraft:overworld";
    private static final WorldPosition HERE = new WorldPosition(0, 64, 0, DIM);
    private static final ItemRequest TWO = new ItemRequest(WantedItem.ofItem("minecraft:raw_iron"), 2, "烧铁");
    private static final ItemRequest ONE = new ItemRequest(WantedItem.ofItem("minecraft:raw_iron"), 1, "烧铁");

    /** 按剧本耗时收场的来源替身：到点才交货，或到点确认失败；问价时记下这次要几件。 */
    private static class TimedSource implements ItemSource {
        private final String name;
        private final FakeBackpack bag;
        private final SourceQuote.Offer offer;
        private final int duration;
        private final int deliver;
        private boolean goneAfterBegun;
        private AcquireVia via = AcquireVia.CONTAINER;
        int begun;
        int lastAsked;
        SourceQuote.Offer selected;

        TimedSource(String name, String item, int count, long waitTicks, int x, FakeBackpack bag,
                    int duration, int deliver) {
            this.name = name;
            this.bag = bag;
            this.offer = new SourceQuote.Offer(name, count, new AcquisitionCost(0, 0, 0, waitTicks),
                    null, name, false, new WorldPosition(x, 64, 0, DIM), null);
            this.duration = duration;
            this.deliver = deliver;
        }

        TimedSource(String name, SourceQuote.Offer offer, FakeBackpack bag, int duration, int deliver) {
            this.name = name;
            this.bag = bag;
            this.offer = offer;
            this.duration = duration;
            this.deliver = deliver;
        }

        TimedSource goneAfterBegun() {
            goneAfterBegun = true;
            return this;
        }

        TimedSource via(AcquireVia value) {
            this.via = value;
            return this;
        }

        @Override public String describe() {
            return name;
        }

        @Override public AcquireVia via() {
            return via;
        }

        @Override public SourceQuote quote(ItemRequest request, SourceContext context) {
            lastAsked = request.count();
            if (goneAfterBegun && begun > 0) return new SourceQuote.Unavailable(name, name + "只拿到这些");
            return offer;
        }

        @Override public Optional<Action> begin(ItemRequest request, SourceQuote.Offer selected, SourceContext context) {
            begun++;
            this.selected = selected;
            String item = request.wanted().itemId();
            return Optional.of(new Action() {
                private int spent;

                @Override public ActionStatus tick(TickContext tick) {
                    spent++;
                    if (spent < duration) return ActionStatus.progressed();
                    if (deliver <= 0) {
                        return ActionStatus.failed(Problem.of(Problem.Kind.UNREACHABLE, name + "挖不到"));
                    }
                    bag.add(item, deliver);
                    return ActionStatus.done();
                }

                @Override public String describe() {
                    return name;
                }
            });
        }
    }

    private static int tick;

    private static Action action(ItemAcquisition engine, ItemRequest request) {
        tick = 0;
        return engine.need(request, Permissions.DEFAULT);
    }

    private static ActionStatus finish(Action action) {
        for (int i = 0; i < 2000; i++) {
            var status = action.tick(new StubTick(++tick));
            if (status instanceof ActionStatus.Running) continue;
            return status;
        }
        throw new AssertionError("取货没有收尾");
    }

    private static void perform(Action action) {
        assertInstanceOf(ActionStatus.Done.class, finish(action));
    }

    private static ItemAcquisition engine(List<ItemSource> sources, FakeBackpack bag, ActionCosts costs,
                                          AttemptCollector collector) {
        return new ItemAcquisition(sources, bag, new FakeOffhand(), new FakeTags(), () -> HERE, Optional.empty(),
                12, CookingLeftBehind.NONE, DecisionLog.NONE, ReadsReserveShortages.NONE, costs, collector);
    }

    private static List<String> names(QuoteRound.Sorted sorted) {
        return sorted.candidates().stream().map(chosen -> chosen.offer().source()).toList();
    }

    @Test
    void 没有新信息时两种枚举都只去齐处_正式档也不拆散原方案() {
        var bag = new FakeBackpack(36);
        var both = new SourceQuote.Offer("齐", 2, new AcquisitionCost(10, 1), null, "齐", false,
                new WorldPosition(10, 64, 0, DIM), null);
        var one = new SourceQuote.Offer("缺", 1, new AcquisitionCost(5, 1), null, "缺", false,
                new WorldPosition(5, 64, 0, DIM), null);
        SourceContext ctx = SourceContext.scoped(HERE, Permissions.DEFAULT, null, null);
        var full = new TimedSource("齐", "minecraft:raw_iron", 2, 0, 10, bag, 1, 2);
        var part = new TimedSource("缺", "minecraft:raw_iron", 1, 0, 5, bag, 1, 1);
        for (var order : List.of(List.of(full, part), List.of(part, full))) {
            var answered = order.stream().map(source -> new QuoteRound.Answered(source,
                    source == full ? both : one)).toList();
            var sorted = QuoteRound.sort(answered, 2, null, Set.of());
            assertEquals(List.of("齐"), names(sorted), "无信息时只去能拿齐的一处，不因枚举顺序拆成两站");
        }
        // 正式档记下一笔与报价原价完全相同的实测，仍然只去齐处；两种枚举输入都一样。
        long[] now = {1000};
        var history = new ActionExperience(() -> now[0], () -> {}, new ExperienceModel());
        var collector = new AttemptCollector(history, AttemptLog.NONE, () -> now[0], ExperienceMode.APPLY);
        var costs = new ActionCosts(() -> now[0], () -> {}, history, ExperienceMode.APPLY);
        var run = new AttemptRun(collector);
        var probe = new TimedSource("齐", "minecraft:raw_iron", 2, 0, 10, bag, 1, 2);
        run.begin(AcquisitionAttempt.key(probe, TWO, ctx, both), both.cost().expectedTicks(), 1);
        for (int i = 1; i <= both.cost().expectedTicks(); i++) run.advance(i);
        run.finishNow(AttemptEnd.DONE, "");
        for (var order : List.of(List.of("齐", "缺"), List.of("缺", "齐"))) {
            var visitBag = new FakeBackpack(36);
            var sources = new ArrayList<ItemSource>();
            TimedSource fullNow = null;
            TimedSource partNow = null;
            for (String name : order) {
                TimedSource source = "齐".equals(name)
                        ? new TimedSource("齐", both, visitBag, 1, 2)
                        : new TimedSource("缺", one, visitBag, 1, 1);
                if ("齐".equals(name)) fullNow = source; else partNow = source;
                sources.add(source);
            }
            perform(action(engine(sources, visitBag, costs, collector), TWO));
            assertEquals(1, fullNow.begun);
            assertEquals(0, partNow.begun);
        }
    }

    @Test
    void 确实更便宜的两处组合胜过一处拿齐() {
        var bag = new FakeBackpack(36);
        var a = new TimedSource("甲", "minecraft:raw_iron", 1, 30, 1, bag, 1, 1).goneAfterBegun();
        var b = new TimedSource("乙", "minecraft:raw_iron", 1, 30, 2, bag, 1, 1).goneAfterBegun();
        var full = new TimedSource("齐", "minecraft:raw_iron", 2, 200, 10, bag, 1, 2);
        var answers = new ArrayList<QuoteRound.Answered>();
        for (var source : List.of(full, a, b)) {
            answers.add(new QuoteRound.Answered(source, source.offer));
        }
        var sorted = QuoteRound.sort(answers, 2, null, Set.of());
        assertEquals(List.of("甲", "乙"), names(sorted), "两处各一件合计更省时选组合");
        perform(action(engine(List.of(full, a, b), bag, new ActionCosts(() -> 1000, () -> {}),
                AttemptCollector.disabled()), TWO));
        assertEquals(1, a.begun);
        assertEquals(1, b.begun);
        assertEquals(0, full.begun);
        assertEquals(2, bag.stacks.stream().mapToInt(stack -> stack.count()).sum());
    }

    @Test
    void 正式档才让实测更快的来源改写报价_关闭和观察保持原挑路() {
        long[] now = {1000};
        var history = new ActionExperience(() -> now[0], () -> {}, new ExperienceModel());
        var recording = new AttemptCollector(history, AttemptLog.NONE, () -> now[0], ExperienceMode.APPLY);
        var bag = new FakeBackpack(36);
        var fast = new TimedSource("快", "minecraft:raw_iron", 2, 0, 10, bag, 1, 2);
        SourceContext ctx = SourceContext.scoped(HERE, Permissions.DEFAULT, null, null);
        var fastOffer = new SourceQuote.Offer("快", 2, new AcquisitionCost(15, 1), null, "快", false,
                new WorldPosition(10, 64, 0, DIM), null);
        var slowOffer = new SourceQuote.Offer("慢", 2, new AcquisitionCost(15, 1), null, "慢", false,
                new WorldPosition(5, 64, 0, DIM), null);
        // 实测：更贵的"快"只花十刻就走完，原价一百一十六刻；另起一个来源按原价排在前头。
        var run = new AttemptRun(recording);
        run.begin(AcquisitionAttempt.key(fast, TWO, ctx, fastOffer), fastOffer.cost().expectedTicks(), 1);
        for (int i = 1; i <= 10; i++) run.advance(i);
        run.finishNow(AttemptEnd.DONE, "");
        assertEquals(1, history.size());
        SourceContext engineCtx = SourceContext.scoped(HERE, Permissions.DEFAULT, 12, null)
                .withDigTool(null).withUnreachable(null);
        var appliedQuote = AcquisitionAttempt.price(new ActionCosts(() -> now[0], () -> {}, history,
                ExperienceMode.APPLY), fast, TWO, engineCtx, fastOffer);
        assertTrue(appliedQuote instanceof SourceQuote.Offer);
        SourceQuote.Offer adjusted = (SourceQuote.Offer) appliedQuote;
        assertTrue(adjusted.cost().total() < slowOffer.cost().total(),
                "正式档快来源折后总价应低于慢来源：" + adjusted.cost().total());
        var offQuote = AcquisitionAttempt.price(new ActionCosts(() -> now[0], () -> {}, history,
                ExperienceMode.OFF), fast, TWO, engineCtx, fastOffer);
        assertTrue(offQuote instanceof SourceQuote.Offer unchanged
                && unchanged.cost().expectedTicks() == fastOffer.cost().expectedTicks());
        List<ActionAttempt> seeded = history.snapshot();
        for (ExperienceMode mode : ExperienceMode.values()) {
            var visitBag = new FakeBackpack(36);
            // 每档从同一份旧读数出发，不让上一档刚写下的观察影响这一档的报价。
            var modeHistory = new ActionExperience(() -> now[0], () -> {}, new ExperienceModel());
            modeHistory.restore(seeded);
            var costs = new ActionCosts(() -> now[0], () -> {}, modeHistory, mode);
            var collector = new AttemptCollector(modeHistory, AttemptLog.NONE, () -> now[0], mode);
            // 两个来源都能一次拿齐，选谁只看报价的可比总价。
            var slowFull = new TimedSource("慢", slowOffer, visitBag, 1, 2);
            var quickFull = new TimedSource("快", fastOffer, visitBag, 1, 2);
            var engine = engine(List.of(slowFull, quickFull), visitBag, costs, collector);
            tick = 0;
            perform(engine.need(TWO, Permissions.DEFAULT));
            if (mode == ExperienceMode.APPLY) {
                assertEquals(1, quickFull.begun, "正式档按实测更快选快来源：快=" + quickFull.begun
                        + " 慢=" + slowFull.begun + " 快总价="
                        + (quickFull.selected == null ? "-" : quickFull.selected.cost().total())
                        + " 慢总价=" + (slowFull.selected == null ? "-" : slowFull.selected.cost().total()));
                assertEquals(0, slowFull.begun);
            } else {
                assertEquals(1, slowFull.begun, mode + " 保持原价排序");
                assertEquals(0, quickFull.begun);
            }
            assertEquals(1, visitBag.stacks.size());
            assertEquals(2, visitBag.stacks.getFirst().count());
        }
    }

    @Test
    void 矿点失败一百五十刻后开箱五十五刻_整链二百零五且后继只学五十五() {
        long[] now = {500};
        var history = new ActionExperience(() -> now[0], () -> {}, new ExperienceModel());
        var collector = new AttemptCollector(history, AttemptLog.NONE, () -> now[0], ExperienceMode.APPLY);
        var costs = new ActionCosts(() -> now[0], () -> {}, history, ExperienceMode.APPLY);
        var bag = new FakeBackpack(36);
        var mine = new TimedSource("矿点", "minecraft:raw_iron", 1, 150, 20, bag, 150, 0);
        assertInstanceOf(ActionStatus.Failed.class, finish(action(engine(List.of(mine), bag, costs, collector), ONE)));
        var chest = new TimedSource("箱子", "minecraft:raw_iron", 1, 55, 5, bag, 55, 1);
        perform(action(engine(List.of(chest), bag, costs, collector), ONE));
        var rows = history.snapshot().stream().filter(row -> !row.key().area().isEmpty()).toList();
        assertEquals(2, rows.size());
        var failed = rows.stream().filter(row -> row.key().area().equals("20/64/0")).findFirst().orElseThrow();
        var gained = rows.stream().filter(row -> row.key().area().equals("5/64/0")).findFirst().orElseThrow();
        assertEquals(AttemptEnd.BLOCKED, failed.end());
        assertEquals("UNREACHABLE", failed.failure());
        assertEquals(150, failed.cost().ticks(), 1e-9);
        assertEquals(AttemptEnd.DONE, gained.end());
        assertEquals(55, gained.cost().ticks(), 1e-9);
        assertEquals("5/64/0", gained.key().area(), "后继进账只记在开箱那一笔上");
        assertEquals(205, failed.cost().ticks() + gained.cost().ticks(), 1e-9, "整链实付二百零五刻");
        // 再次同时问价：矿点失手后还要再做成一次，其代价高于开箱；先选开箱。
        var againBag = new FakeBackpack(36);
        var mineAgain = new TimedSource("矿点", "minecraft:raw_iron", 1, 150, 20, againBag, 1, 1);
        var chestAgain = new TimedSource("箱子", "minecraft:raw_iron", 1, 55, 5, againBag, 1, 1);
        perform(action(engine(List.of(mineAgain, chestAgain), againBag, costs, collector), ONE));
        assertEquals(1, chestAgain.begun, "有失败经历后先走可靠的开箱");
        assertEquals(0, mineAgain.begun);
        assertEquals(1, againBag.stacks.size());
    }

    @Test
    void 先拿到一部分后只按剩余缺口重问价() {
        var bag = new FakeBackpack(36);
        long[] now = {500};
        var history = new ActionExperience(() -> now[0], () -> {}, new ExperienceModel());
        var collector = new AttemptCollector(history, AttemptLog.NONE, () -> now[0], ExperienceMode.OBSERVE);
        var costs = new ActionCosts(() -> now[0], () -> {}, collector);
        // 第一处报能拿两件、实际只到手一件，之后不再有货；第二处只剩一件可补。
        var first = new TimedSource("半", "minecraft:raw_iron", 2, 30, 1, bag, 1, 1).goneAfterBegun();
        var second = new TimedSource("余", "minecraft:raw_iron", 1, 100, 2, bag, 1, 1);
        perform(action(engine(List.of(first, second), bag, costs, collector), TWO));
        assertEquals(1, first.begun);
        assertEquals(1, second.begun);
        assertEquals(1, second.lastAsked, "拿到一件后第二轮只按剩余一件问价");
        assertEquals(2, bag.stacks.stream().mapToInt(stack -> stack.count()).sum());
    }

    private static ActionAttempt row(String id, AttemptKey key, double raw, int ticks, AttemptEnd end, String why) {
        long completed = 1000 + Math.abs(id.hashCode() % 500);
        return new ActionAttempt(id, "", "", key, raw, 100, 100, completed, ticks, ticks, ticks, 0,
                CostAmount.time(ticks), end, why, true, completed, Map.of(), null, "", -1, "", Set.of());
    }

    @Test
    void 全部成功也要分清偶尔极慢和每次稳定的来源() {
        var bag = new FakeBackpack(36);
        var ctx = SourceContext.scoped(HERE, Permissions.DEFAULT, null, null);
        var mine = new TimedSource("矿", "铁", 1, 70, 5, bag, 1, 1).via(AcquireVia.MINE);
        var box = new TimedSource("箱", "铁", 1, 70, -5, bag, 1, 1);
        var history = new ActionExperience(() -> 5000, () -> {}, new ExperienceModel());
        // 九次三十刻、一次六百三十刻，均值比每次一百一十刻小，但最慢一成足以改变选择。
        for (int i = 0; i < 10; i++) {
            history.observe(row("矿" + i, AcquisitionAttempt.key(mine, ONE, ctx, mine.offer),
                    70, i == 9 ? 630 : 30, AttemptEnd.DONE, ""));
            history.observe(row("箱" + i, AcquisitionAttempt.key(box, ONE, ctx, box.offer),
                    70, 110, AttemptEnd.DONE, ""));
        }
        var collector = new AttemptCollector(history, AttemptLog.NONE, () -> 5000, ExperienceMode.APPLY);
        var costs = new ActionCosts(() -> 5000, () -> {}, collector);
        perform(action(engine(List.of(mine, box), bag, costs, collector), ONE));
        assertEquals(1, box.begun);
        assertEquals(0, mine.begun);
    }

    @Test
    void 失败恢复图按整条路径风险选来源_关闭观察与预算耗尽保持原报价顺序() {
        long[] now = {5000};
        var bag = new FakeBackpack(36);
        SourceContext ctx = SourceContext.scoped(HERE, Permissions.DEFAULT, null, null);
        var offerA = new SourceQuote.Offer("甲", 1, new AcquisitionCost(0, 0, 0, 50), null, "甲", false,
                new WorldPosition(1, 64, 0, DIM), null);
        var offerB = new SourceQuote.Offer("乙", 1, new AcquisitionCost(0, 0, 0, 80), null, "乙", false,
                new WorldPosition(2, 64, 0, DIM), null);
        var sourceA = new TimedSource("甲", offerA, bag, 1, 1);
        var sourceB = new TimedSource("乙", offerB, bag, 1, 1).via(AcquireVia.MINE);
        AttemptKey keyA = AcquisitionAttempt.key(sourceA, ONE, ctx, offerA);
        var history = new ActionExperience(() -> now[0], () -> {}, new ExperienceModel());
        for (int i = 0; i < 9; i++) {
            history.observe(row("ok-" + i, keyA, 50, 20, AttemptEnd.DONE, ""));
        }
        history.observe(row("bad", keyA, 50, 300, AttemptEnd.BLOCKED, "UNREACHABLE"));
        // 报价本身：甲的均值风险调整后仍比乙便宜，原挑路会先走甲；整条恢复路径的最差尾部则选乙。
        var costs = new ActionCosts(() -> now[0], () -> {}, history, ExperienceMode.APPLY);
        var collector = new AttemptCollector(history, AttemptLog.NONE, () -> now[0], ExperienceMode.APPLY);
        var adjustedA = (SourceQuote.Offer) AcquisitionAttempt.price(costs, sourceA, ONE, ctx, offerA);
        var adjustedB = (SourceQuote.Offer) AcquisitionAttempt.price(costs, sourceB, ONE, ctx, offerB);
        assertTrue(adjustedA.cost().total() < adjustedB.cost().total(),
                "原挑路只看单项校准报价时甲更便宜：" + adjustedA.cost() + " / " + adjustedA.cost().total()
                        + " vs " + adjustedB.cost() + " / " + adjustedB.cost().total());
        var answers = List.of(new QuoteRound.Answered(sourceA, adjustedA), new QuoteRound.Answered(sourceB, adjustedB));
        var sorted = QuoteRound.sort(answers, 1, null, Set.of());
        assertEquals(List.of("甲"), names(sorted));
        assertEquals(List.of("乙"), SourceRecovery.refine(collector, ONE, ctx, sorted, 1).stream()
                .map(chosen -> chosen.offer().source()).toList(), "恢复图按尾部风险选可靠来源先走");
        assertEquals(List.of("甲"), SourceRecovery.refine(collector, ONE, ctx, sorted, 1, 1).stream()
                .map(chosen -> chosen.offer().source()).toList(), "预算耗尽保留原挑路");
        // 关闭与观察档都保留原挑路。
        for (ExperienceMode mode : List.of(ExperienceMode.OFF, ExperienceMode.OBSERVE)) {
            var visitBag = new FakeBackpack(36);
            var copy = new ActionExperience(() -> now[0], () -> {}, new ExperienceModel());
            copy.restore(history.snapshot());
            var modeCosts = new ActionCosts(() -> now[0], () -> {}, copy, mode);
            var modeCollector = new AttemptCollector(copy, AttemptLog.NONE, () -> now[0], mode);
            var slow = new TimedSource("甲", offerA, visitBag, 1, 1);
            var other = new TimedSource("乙", offerB, visitBag, 1, 1).via(AcquireVia.MINE);
            perform(action(engine(List.of(slow, other), visitBag, modeCosts, modeCollector), ONE));
            assertEquals(1, slow.begun, mode + " 保持原报价顺序先走甲");
            assertEquals(0, other.begun);
        }
        // 正式档整条任务链：先走恢复图选出的可靠乙来源。
        var appliedBag = new FakeBackpack(36);
        var first = new TimedSource("甲", offerA, appliedBag, 1, 1);
        var second = new TimedSource("乙", offerB, appliedBag, 1, 1).via(AcquireVia.MINE);
        perform(action(engine(List.of(first, second), appliedBag, costs, collector), ONE));
        assertEquals(1, second.begun, "正式档先走恢复图选出的乙");
        assertEquals(0, first.begun);
        assertEquals(1, appliedBag.stacks.size());
    }

    @Test
    void 真实取货失败结算保存恢复后再次决策换来源(@TempDir Path temp) {
        long[] now = {500};
        String world = "b".repeat(64);
        UUID player = new UUID(7, 8);
        try (var store = DocumentStore.persistent(temp.resolve("offer-exp.sqlite"));
             var exp = new DecisionExperience(store, world, () -> now[0], ExperienceMode.APPLY, AttemptLog.NONE)) {
            exp.enter(player);
            var bag = new FakeBackpack(36);
            var mine = new TimedSource("矿点", "minecraft:raw_iron", 1, 150, 20, bag, 150, 0);
            assertInstanceOf(ActionStatus.Failed.class,
                    finish(action(engine(List.of(mine), bag, exp.costs(), exp.collector()), ONE)));
            assertEquals(1, exp.attempts().snapshot().stream()
                    .filter(row -> "20/64/0".equals(row.key().area())).count(), "真实失败先记一笔确认尝试");
            exp.flush();
        }
        now[0] = 10_000;
        try (var store = DocumentStore.persistent(temp.resolve("offer-exp.sqlite"));
             var exp = new DecisionExperience(store, world, () -> now[0], ExperienceMode.APPLY, AttemptLog.NONE)) {
            exp.enter(player);
            assertEquals(1, exp.attempts().snapshot().stream()
                    .filter(row -> "20/64/0".equals(row.key().area())).count(), "保存重读后失败读数仍在");
            var bag = new FakeBackpack(36);
            var mine = new TimedSource("矿点", "minecraft:raw_iron", 1, 150, 20, bag, 150, 0);
            var chest = new TimedSource("箱子", "minecraft:raw_iron", 1, 55, 5, bag, 55, 1);
            perform(action(engine(List.of(mine, chest), bag, exp.costs(), exp.collector()), ONE));
            assertEquals(1, chest.begun, "重读旧档后按失败经历先走开箱");
            assertEquals(0, mine.begun);
            assertEquals(1, bag.stacks.size());
        }
    }
}
