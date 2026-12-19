// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.engine;

import org.maiwithu.maicraft.behavior.inventory.ItemsToKeep;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.acquire.spi.WantedItem;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.spi.AcquireVia;
import org.maiwithu.maicraft.behavior.acquire.spi.AcquisitionCost;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemSource;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceContext;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceQuote;
import org.maiwithu.maicraft.behavior.acquire.observe.Consumption;
import org.maiwithu.maicraft.behavior.acquire.observe.DecisionLogs;
import org.maiwithu.maicraft.behavior.acquire.observe.DecisionRecord;
import org.maiwithu.maicraft.behavior.acquire.observe.DecisionReplay;
import org.maiwithu.maicraft.behavior.acquire.observe.Fallback;
import org.maiwithu.maicraft.behavior.acquire.spi.CookingLeftBehind;
import org.maiwithu.maicraft.behavior.inventory.InventorySpace;
import org.maiwithu.maicraft.game.player.BackpackStack;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.result.Change;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.CollectedRecords;
import org.maiwithu.maicraft.kernel.task.ReportsUnconfirmed;
import org.maiwithu.maicraft.kernel.task.TaskRecords;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.behavior.acquire.StubTick;
import org.maiwithu.maicraft.behavior.acquire.ScriptedSource;
import org.maiwithu.maicraft.behavior.acquire.FixedSpot;
import org.maiwithu.maicraft.behavior.acquire.FakeTags;
import org.maiwithu.maicraft.behavior.acquire.FakeOffhand;
import org.maiwithu.maicraft.behavior.acquire.FakeBackpack;

import org.maiwithu.maicraft.behavior.acquire.engine.ItemAcquisitionTestDoubles.NestingSource;
import org.maiwithu.maicraft.behavior.acquire.engine.ItemAcquisitionTestDoubles.OnlyFor;
import org.maiwithu.maicraft.behavior.acquire.engine.ItemAcquisitionTestDoubles.ToolChainSource;

import static org.maiwithu.maicraft.behavior.acquire.engine.ItemAcquisitionTestDoubles.PERMISSIONS;

/**
 * 拿到物品的引擎：身上够了直接算完；缺了问遍来源挑最省的路，用一个来源就重新清点；
 * 做砸或白跑的来源不再回头；谁也给不了就按卡住的原因挑问题种类；
 * 背包装不下先腾，要动贵重品就交许可问题。
 */
class ItemAcquisitionTest {

    private final FakeBackpack backpack = new FakeBackpack(36);
    private final FakeOffhand offhand = new FakeOffhand();
    private final FakeTags tags = new FakeTags();

    private ItemAcquisition engine(ItemSource... sources) {
        return new ItemAcquisition(List.of(sources), backpack, offhand, tags,
                new FixedSpot(0, 64, 0), Optional.empty(), ItemAcquisition.DEFAULT_MAX_DEPTH);
    }

    /** 一步一个没能确认事实的剧本动作：当场做完（货已进包），事实留在动作上交回接口。 */
    private static final class UnconfirmedBatch implements Action, ReportsUnconfirmed {
        private final FakeBackpack backpack;
        private final String itemId;
        private final String fact;
        private boolean delivered;

        UnconfirmedBatch(FakeBackpack backpack, String itemId, String fact) {
            this.backpack = backpack;
            this.itemId = itemId;
            this.fact = fact;
        }

        @Override public ActionStatus tick(TickContext context) {
            if (!delivered) {
                delivered = true;
                backpack.add(itemId, 1);
            }
            return ActionStatus.done();
        }

        @Override public List<String> unconfirmedFacts() {
            return List.of(fact);
        }

        @Override public String describe() {
            return fact;
        }
    }

    /** 一刻一刻推进，直到动作定局，返回终态。 */
    private ActionStatus runToSettlement(Action action) {
        for (int tick = 1; tick <= 200; tick++) {
            ActionStatus status = action.tick(new StubTick(tick));
            if (!(status instanceof ActionStatus.Running)) return status;
        }
        throw new AssertionError("两百刻还没定局，引擎在原地打转");
    }

    @Test
    void 开了旁路记录时_最外层决策记下候选选中来源与进包结果() throws Exception {
        Path dir = Files.createTempDirectory("decision-log");
        String previous = System.setProperty(DecisionLogs.DIRECTORY_PROPERTY, dir.toString());
        try {
            ScriptedSource source = new ScriptedSource("记得的箱子", AcquireVia.CONTAINER, backpack)
                    .answer(new SourceQuote.Offer("记得的箱子", 2, new AcquisitionCost(5, 2), null));
            ItemAcquisition engine = new ItemAcquisition(List.of(source), backpack, offhand, tags,
                    new FixedSpot(0, 64, 0), Optional.empty(), ItemAcquisition.DEFAULT_MAX_DEPTH,
                    CookingLeftBehind.NONE, DecisionLogs.optIn("world-test", () -> null));

            Action action = engine.need(new ItemRequest(WantedItem.ofItem("minecraft:oak_log"), 2, "备料"),
                    PERMISSIONS);

            assertInstanceOf(ActionStatus.Done.class, runToSettlement(action));
            List<DecisionRecord> records = DecisionReplay.read(dir);
            assertEquals(1, records.size(), "只记最外层这一场决策");
            DecisionRecord record = records.getFirst();
            assertEquals("minecraft:oak_log", record.request());
            assertEquals("记得的箱子", record.source());
            assertEquals("done", record.outcome());
            assertEquals(2, record.gained());
            assertTrue(record.durationTicks() >= 0);
            assertFalse(record.evidence().isEmpty(), "记下当时看见的报价");
            assertFalse(record.candidates().isEmpty(), "记下问价排出的候选");
            assertFalse(record.attempts().isEmpty(), "记下实际动手尝试的来源线索");
        } finally {
            if (previous == null) System.clearProperty(DecisionLogs.DIRECTORY_PROPERTY);
            else System.setProperty(DecisionLogs.DIRECTORY_PROPERTY, previous);
        }
    }

    @Test
    void 白跑一趟时_记录里留空箱回退与箱子位置_问价开销也记下() throws Exception {
        // 开了箱子一件都没拿到：这条来源当场划掉，记录里连失败发生在哪一格一起留，
        // 回放时才能把"开箱确认的空箱"和"箱子没了"分开；问价的墙钟开销照实记下。
        Path dir = Files.createTempDirectory("decision-log");
        String previous = System.setProperty(DecisionLogs.DIRECTORY_PROPERTY, dir.toString());
        try {
            ScriptedSource chest = new ScriptedSource("记得的箱子", AcquireVia.CONTAINER, backpack)
                    .answer(new SourceQuote.Offer("记得的箱子", 2, new AcquisitionCost(5, 2), null, "线索")
                            .at(WorldPosition.here(10, 64, 5)))
                    .onBegin(ScriptedSource.Ending.DELIVER_NOTHING);
            ItemAcquisition engine = new ItemAcquisition(List.of(chest), backpack, offhand, tags,
                    new FixedSpot(0, 64, 0), Optional.empty(), ItemAcquisition.DEFAULT_MAX_DEPTH,
                    CookingLeftBehind.NONE, DecisionLogs.optIn("world-test", () -> null));

            ActionStatus status = runToSettlement(engine.need(
                    new ItemRequest(WantedItem.ofItem("minecraft:oak_log"), 2, "备料"), PERMISSIONS));

            assertInstanceOf(ActionStatus.Failed.class, status);
            DecisionRecord record = DecisionReplay.read(dir).getFirst();
            assertEquals("failed", record.outcome());
            assertEquals(0, record.gained());
            assertEquals(List.of(new Fallback("记得的箱子", "10,64,5", "empty_chest")), record.fallbacks());
            assertTrue(record.quoteNanos() > 0, "问价在游戏线程上花的时间记进了记录");
        } finally {
            if (previous == null) System.clearProperty(DecisionLogs.DIRECTORY_PROPERTY);
            else System.setProperty(DecisionLogs.DIRECTORY_PROPERTY, previous);
        }
    }

    @Test
    void 途中用掉与丢掉的东西_经记账口抄进决策记录_原记账照常进结果() throws Exception {
        // 来源动作往发起任务的记账口记了一笔用掉（烧料，动了两件预留）与一笔丢掉（腾格子）：
        // 这两笔原样进结果，另抄一份进决策记录；入包的不抄。
        Path dir = Files.createTempDirectory("decision-log");
        String previous = System.setProperty(DecisionLogs.DIRECTORY_PROPERTY, dir.toString());
        try {
            CollectedRecords reported = new CollectedRecords();
            ItemSource spender = new ItemSource() {
                @Override public String describe() {
                    return "自己做";
                }
                @Override public AcquireVia via() {
                    return AcquireVia.CRAFT;
                }
                @Override public SourceQuote quote(ItemRequest request, SourceContext context) {
                    return new SourceQuote.Offer("自己做", request.count(), new AcquisitionCost(0, 4), null);
                }
                @Override public Optional<Action> begin(ItemRequest request, SourceQuote.Offer offer,
                        SourceContext context) {
                    TaskRecords records = context.records();
                    return Optional.of(new Action() {
                        @Override public ActionStatus tick(TickContext tick) {
                            if (records != null) {
                                records.change(new Change(Change.Kind.ITEM_CONSUMED, "minecraft:coal", 3, "烧炼", 2));
                                records.change(new Change(Change.Kind.ITEM_DROPPED, "minecraft:cobblestone", 1, "腾格子"));
                                records.change(Change.of(Change.Kind.ITEM_GAINED, "minecraft:stick", 1));
                            }
                            backpack.add(request.wanted().specifier(), 1);
                            return ActionStatus.done();
                        }
                        @Override public String describe() {
                            return "在工作台上做一次";
                        }
                    });
                }
            };
            ItemAcquisition engine = new ItemAcquisition(List.of(spender), backpack, offhand, tags,
                    new FixedSpot(0, 64, 0), Optional.empty(), ItemAcquisition.DEFAULT_MAX_DEPTH,
                    CookingLeftBehind.NONE, DecisionLogs.optIn("world-test", () -> null));

            assertInstanceOf(ActionStatus.Done.class, runToSettlement(engine.need(
                    new ItemRequest(WantedItem.ofItem("minecraft:oak_log"), 1, "备料"), PERMISSIONS,
                    ItemAcquisition.Scope.ALL, null, reported)));

            assertEquals(3, reported.changes.size(), "三笔变化原样进了发起任务的结果");
            DecisionRecord record = DecisionReplay.read(dir).getFirst();
            assertEquals(List.of(new Consumption("consumed", "minecraft:coal", 3, 2),
                    new Consumption("dropped", "minecraft:cobblestone", 1, 0)), record.consumed(),
                    "用掉与丢掉的抄进记录，入包的不抄");
        } finally {
            if (previous == null) System.clearProperty(DecisionLogs.DIRECTORY_PROPERTY);
            else System.setProperty(DecisionLogs.DIRECTORY_PROPERTY, previous);
        }
    }

    @Test
    void 发起方不给记账口时_途中的消耗照样抄进决策记录_原行为不变() throws Exception {
        // 没接发起任务的记账口（need 不带 records）：途中的事实本来就不进任何结果，
        // 但决策记录恰恰在这种情形最该记——丢掉的、用掉的照抄，动作照常收场。
        Path dir = Files.createTempDirectory("decision-log");
        String previous = System.setProperty(DecisionLogs.DIRECTORY_PROPERTY, dir.toString());
        try {
            ItemSource spender = new ItemSource() {
                @Override public String describe() {
                    return "自己做";
                }
                @Override public AcquireVia via() {
                    return AcquireVia.CRAFT;
                }
                @Override public SourceQuote quote(ItemRequest request, SourceContext context) {
                    return new SourceQuote.Offer("自己做", request.count(), new AcquisitionCost(0, 4), null);
                }
                @Override public Optional<Action> begin(ItemRequest request, SourceQuote.Offer offer,
                        SourceContext context) {
                    TaskRecords records = context.records();
                    return Optional.of(new Action() {
                        @Override public ActionStatus tick(TickContext tick) {
                            records.change(new Change(Change.Kind.ITEM_DROPPED, "minecraft:cobblestone", 64, "腾格子丢掉"));
                            backpack.add(request.wanted().specifier(), 1);
                            return ActionStatus.done();
                        }
                        @Override public String describe() {
                            return "在工作台上做一次";
                        }
                    });
                }
            };
            ItemAcquisition engine = new ItemAcquisition(List.of(spender), backpack, offhand, tags,
                    new FixedSpot(0, 64, 0), Optional.empty(), ItemAcquisition.DEFAULT_MAX_DEPTH,
                    CookingLeftBehind.NONE, DecisionLogs.optIn("world-test", () -> null));

            assertInstanceOf(ActionStatus.Done.class, runToSettlement(engine.need(
                    new ItemRequest(WantedItem.ofItem("minecraft:oak_log"), 1, "备料"), PERMISSIONS,
                    ItemAcquisition.Scope.ALL, null, null)));

            DecisionRecord record = DecisionReplay.read(dir).getFirst();
            assertEquals(List.of(new Consumption("dropped", "minecraft:cobblestone", 64, 0)), record.consumed(),
                    "没接记账口时丢掉的东西照样进决策记录");
        } finally {
            if (previous == null) System.clearProperty(DecisionLogs.DIRECTORY_PROPERTY);
            else System.setProperty(DecisionLogs.DIRECTORY_PROPERTY, previous);
        }
    }

    @Test
    void 来源动手那一刻_正在拿的这一串看得见_做完就空了() {
        // 路上垫脚要知道正在拿什么：来源动作里走路时，拿东西的这一串都在链上。
        List<List<ItemRequest>> seen = new ArrayList<>();
        ItemAcquisition[] engine = new ItemAcquisition[1];
        ItemSource peeking = new ItemSource() {
            @Override public String describe() {
                return "挖";
            }
            @Override public AcquireVia via() {
                return AcquireVia.MINE;
            }
            @Override public SourceQuote quote(ItemRequest request, SourceContext context) {
                return new SourceQuote.Offer("挖", request.count(), new AcquisitionCost(1, 1), null);
            }
            @Override public Optional<Action> begin(ItemRequest request, SourceQuote.Offer offer, SourceContext context) {
                return Optional.of(new Action() {
                    @Override public ActionStatus tick(TickContext tick) {
                        seen.add(engine[0].inProgress());
                        backpack.add("minecraft:cobblestone", request.count());
                        return ActionStatus.done();
                    }
                    @Override public String describe() {
                        return "挖圆石";
                    }
                });
            }
        };
        engine[0] = engine(peeking);
        ActionStatus status = runToSettlement(engine[0].need(
                new ItemRequest(WantedItem.ofItem("minecraft:cobblestone"), 3, "石镐"), PERMISSIONS));

        assertEquals(ActionStatus.done(), status);
        assertEquals("minecraft:cobblestone", seen.getFirst().getFirst().wanted().itemId());
        assertTrue(engine[0].inProgress().isEmpty(), "做完就不在链上了");
    }

    @Test
    void 同一来源交出多处报价时_问价与执行都能比较并依次取用() {
        List<String> picked = new ArrayList<>();
        ItemSource boxes = new ItemSource() {
            private boolean firstGone;

            @Override public String describe() {
                return "记得的箱子";
            }
            @Override public AcquireVia via() {
                return AcquireVia.CONTAINER;
            }
            @Override public SourceQuote quote(ItemRequest request, SourceContext context) {
                List<SourceQuote.Offer> offers = new ArrayList<>();
                if (!firstGone) {
                    offers.add(new SourceQuote.Offer("记得的箱子", 2, new AcquisitionCost(1, 1), null, "box-1"));
                }
                offers.add(new SourceQuote.Offer("记得的箱子", 4, new AcquisitionCost(2, 1), null, "box-2"));
                return offers.size() == 1 ? offers.getFirst() : new SourceQuote.Offers(offers);
            }
            @Override public Optional<Action> begin(ItemRequest request, SourceQuote.Offer offer, SourceContext context) {
                picked.add(offer.hint());
                if ("box-1".equals(offer.hint())) firstGone = true;
                int take = Math.min(request.count(), offer.obtainableCount());
                return Optional.of(new Action() {
                    @Override public ActionStatus tick(TickContext tick) {
                        backpack.add("minecraft:iron_ingot", take);
                        return ActionStatus.done();
                    }
                    @Override public String describe() {
                        return "开" + offer.hint();
                    }
                });
            }
        };
        ItemAcquisition acquiring = engine(boxes);
        ItemRequest request = new ItemRequest(WantedItem.ofItem("minecraft:iron_ingot"), 5, "备料");

        assertEquals(11, acquiring.cheapestCost(request, PERMISSIONS, true).orElseThrow(),
                "问价时也看多处候选取最省的一份");
        assertInstanceOf(ActionStatus.Done.class, runToSettlement(acquiring.need(request, PERMISSIONS)));
        assertEquals(List.of("box-1", "box-2"), picked, "先取第一只的两件，再取第二只的四件凑够");
    }

    @Test
    void 备工具那一层以里_更外层正在拿的东西不算做法不吃的外层() {
        // 实机 11-04：海边要 6 根橡木，先备斧头，斧头要木板：用身上的橡木做木板是花在工具上，不是把要的原木压回去。
        // 做法不吃的外层看到备工具那一层（斧头）为止；整串照旧都在推进链上（路上垫脚不动它们）。
        List<List<String>> outerSeen = new ArrayList<>();
        List<List<String>> chainSeen = new ArrayList<>();
        ItemAcquisition[] engine = new ItemAcquisition[1];
        engine[0] = engine(new ToolChainSource(engine, backpack, outerSeen, chainSeen, true));
        ActionStatus status = runToSettlement(engine[0].need(
                new ItemRequest(WantedItem.ofItem(ToolChainSource.LOG), 6, "砍树"), PERMISSIONS));

        assertEquals(ActionStatus.done(), status);
        assertEquals(List.of(ToolChainSource.AXE, ToolChainSource.PLANKS), outerSeen.getFirst());
        assertEquals(List.of(ToolChainSource.LOG, ToolChainSource.AXE, ToolChainSource.PLANKS), chainSeen.getFirst());
        assertTrue(engine[0].outerWanted().isEmpty(), "做完就不在链上了");
    }

    @Test
    void 没有备工具的一串_外层正要的整串都不拿来当原料() {
        // 要安山合金去弄合金块：中间没有备工具，合金一直算外层正要的，做块的做法不能吃它（不把刚做好的合金压成块）。
        List<List<String>> outerSeen = new ArrayList<>();
        List<List<String>> chainSeen = new ArrayList<>();
        ItemAcquisition[] engine = new ItemAcquisition[1];
        engine[0] = engine(new ToolChainSource(engine, backpack, outerSeen, chainSeen, false));
        ActionStatus status = runToSettlement(engine[0].need(
                new ItemRequest(WantedItem.ofItem(ToolChainSource.LOG), 6, "砍树"), PERMISSIONS));

        assertEquals(ActionStatus.done(), status);
        assertEquals(chainSeen.getFirst(), outerSeen.getFirst());
        assertEquals(List.of(ToolChainSource.LOG, ToolChainSource.AXE, ToolChainSource.PLANKS), outerSeen.getFirst());
    }

    @Test
    void 来源还在看现场_等它看完再问_不立刻说拿不到() {
        // 方块索引分刻建：头两问采掘说"还没扫完"，第三问才报价；引擎该等它，不把没扫完当成没有。
        ScriptedSource mine = new ScriptedSource("采掘", AcquireVia.MINE, backpack)
                .answer(new SourceQuote.NotYet("采掘", "附近的方块还没扫完"))
                .answer(new SourceQuote.NotYet("采掘", "附近的方块还没扫完"))
                .answer(new SourceQuote.Offer("采掘", 3, new AcquisitionCost(5, 3), null));
        ActionStatus status = runToSettlement(engine(mine).need(
                new ItemRequest(WantedItem.ofItem("minecraft:cobblestone"), 3, "石镐"), PERMISSIONS));
        assertEquals(ActionStatus.done(), status);
        assertTrue(mine.askedTimes() >= 3, "等它扫完再问了几次：" + mine.askedTimes());
        assertEquals(3, countOf("minecraft:cobblestone"));
    }

    @Test
    void 一个来源还没看清现场_别的来源有报价也先等_看完再排做法() {
        // 冷索引：采掘前几问"还没扫完"。这时记得的箱子虽然报得出价，也不能先定路——
        // 眼前的树等采掘看完才看得见，先定路就会为眼前的树绕去远处的深箱。
        ScriptedSource mine = new ScriptedSource("采掘", AcquireVia.MINE, backpack)
                .answer(new SourceQuote.NotYet("采掘", "附近的方块还没扫完"))
                .answer(new SourceQuote.NotYet("采掘", "附近的方块还没扫完"))
                .answer(new SourceQuote.NotYet("采掘", "附近的方块还没扫完"))
                .answer(new SourceQuote.Unavailable("采掘", "半径 48 格内看得见的地方没有会掉出原木的"));
        ScriptedSource chest = new ScriptedSource("记得的箱子", backpack)
                .answer(new SourceQuote.Offer("记得的箱子", 3, new AcquisitionCost(40, 3), null));
        ActionStatus status = runToSettlement(engine(chest, mine).need(
                new ItemRequest(WantedItem.ofItem("minecraft:oak_log"), 3, "施工备料"), PERMISSIONS));
        assertEquals(ActionStatus.done(), status);
        assertEquals(4, mine.askedTimes(), "等采掘看完才定路，问了几次：" + mine.askedTimes());
        assertEquals(3, countOf("minecraft:oak_log"));
    }

    @Test
    void 等着看清现场算真实进展_停滞闸短的任务不在看清之前先判卡住() {
        // 用东西缺一件去拿：用东西的停滞闸只有十秒，冷索引看清现场可能要更久。
        // 等的这一段有上限，每刻都记进展；不记的话十秒一到整件事被掐掉，等的那几秒白等。
        ScriptedSource mine = new ScriptedSource("采掘", AcquireVia.MINE, backpack)
                .answer(new SourceQuote.NotYet("采掘", "附近的方块还没扫完"));
        ScriptedSource chest = new ScriptedSource("记得的箱子", backpack)
                .answer(new SourceQuote.Offer("记得的箱子", 3, new AcquisitionCost(40, 3), null));
        Action action = engine(chest, mine).need(
                new ItemRequest(WantedItem.ofItem("minecraft:oak_log"), 3, "用东西要拿在手上"), PERMISSIONS);
        for (int tick = 1; tick <= 20; tick++) {
            ActionStatus status = action.tick(new StubTick(tick));
            ActionStatus.Running running = assertInstanceOf(ActionStatus.Running.class, status, "第 " + tick + " 刻");
            assertTrue(running.progressed(), "第 " + tick + " 刻还在看现场，也算有进展");
        }
    }

    @Test
    void 等满时限来源还在看现场_如实说没看完就收场() {
        ScriptedSource mine = new ScriptedSource("采掘", AcquireVia.MINE, backpack)
                .answer(new SourceQuote.NotYet("采掘", "附近的方块还没扫完"));
        Action action = engine(mine).need(
                new ItemRequest(WantedItem.ofItem("minecraft:cobblestone"), 3, "石镐"), PERMISSIONS);
        for (int tick = 1; tick <= ItemAcquisition.MAX_CONSULT_WAIT_TICKS + 5; tick++) {
            ActionStatus status = action.tick(new StubTick(tick));
            if (status instanceof ActionStatus.Failed failed) {
                assertTrue(failed.problem().message().contains("还没看完现场"),
                        failed.problem().message());
                return;
            }
        }
        throw new AssertionError("等满时限了还没如实收场");
    }

    @Test
    void 要的是再多几件_身上原有的不算() {
        // 身上已有 3 根原木，再要 3 根：照样去问来源，拿完身上是 6 根。
        backpack.add("minecraft:oak_log", 3);
        ScriptedSource chest = new ScriptedSource("记得的箱子", backpack)
                .answer(new SourceQuote.Offer("记得的箱子", 3, new AcquisitionCost(5, 4), null));
        ActionStatus status = runToSettlement(
                engine(chest).need(new ItemRequest(WantedItem.ofItem("minecraft:oak_log"), 3, "施工备料"),
                        PERMISSIONS));
        assertEquals(ActionStatus.done(), status);
        assertEquals(1, chest.begunTimes());
        assertEquals(6, countOf("minecraft:oak_log"));
    }

    @Test
    void 东西先进了背包_来源还在收尾_等它收完再清点_途径照记() {
        // 从终端取货就是这样：最后几件进了背包，还要放好光标、关上界面才算做完。
        AcquireVia ae2 = new AcquireVia("ae2", "从附近的 ME 终端取");
        ScriptedSource terminal = new ScriptedSource("ME 终端", ae2, backpack)
                .answer(new SourceQuote.Offer("ME 终端", 8, new AcquisitionCost(6, 4), null))
                .onBegin(ScriptedSource.Ending.DELIVER_THEN_TIDY);
        List<String> obtainedVia = new ArrayList<>();
        ActionStatus status = runToSettlement(engine(terminal).need(
                new ItemRequest(WantedItem.ofItem("minecraft:torch"), 8, "照明"), PERMISSIONS,
                ItemAcquisition.Scope.ALL, obtainedVia::add));
        assertEquals(ActionStatus.done(), status);
        assertTrue(terminal.tidied(), "数够了也先让来源把收尾做完");
        assertEquals(List.of("ae2"), obtainedVia);
        assertEquals(8, countOf("minecraft:torch"));
    }

    @Test
    void 东西进了背包后来源以问题收场_途径照记_不说成身上已有的() {
        AcquireVia ae2 = new AcquireVia("ae2", "从附近的 ME 终端取");
        ScriptedSource terminal = new ScriptedSource("ME 终端", ae2, backpack)
                .answer(new SourceQuote.Offer("ME 终端", 8, new AcquisitionCost(6, 4), null))
                .onBegin(ScriptedSource.Ending.DELIVER_THEN_FAIL);
        List<String> obtainedVia = new ArrayList<>();
        ActionStatus status = runToSettlement(engine(terminal).need(
                new ItemRequest(WantedItem.ofItem("minecraft:torch"), 8, "照明"), PERMISSIONS,
                ItemAcquisition.Scope.ALL, obtainedVia::add));
        assertEquals(ActionStatus.done(), status);
        assertEquals(List.of("ae2"), obtainedVia);
        assertEquals(8, countOf("minecraft:torch"));
    }

    @Test
    void 缺的问来源_用最省的一条路_拿到后重新清点算完成() {
        ScriptedSource costly = new ScriptedSource("自己做", backpack)
                .answer(new SourceQuote.Offer("自己做", 10, new AcquisitionCost(80, 6), null));
        ScriptedSource cheap = new ScriptedSource("记得的箱子", backpack)
                .answer(new SourceQuote.Offer("记得的箱子", 4, new AcquisitionCost(10, 4), null));
        ActionStatus status = runToSettlement(
                engine(costly, cheap).need(new ItemRequest(WantedItem.ofItem("minecraft:coal"), 4, "烧炼的燃料"),
                        PERMISSIONS));
        assertEquals(ActionStatus.done(), status);
        assertEquals(4, countOf("minecraft:coal"));
        // 只用了便宜的一条：贵的那个从来没动手。
        assertEquals(0, costly.begunTimes());
    }

    @Test
    void 做砸的来源划掉_换下一个() {
        ScriptedSource broken = new ScriptedSource("记得的箱子", backpack)
                .answer(new SourceQuote.Offer("记得的箱子", 2, new AcquisitionCost(5, 4), null))
                .onBegin(ScriptedSource.Ending.FAIL);
        ScriptedSource steady = new ScriptedSource("采掘", backpack)
                .answer(new SourceQuote.Offer("采掘", 3, new AcquisitionCost(20, 3), null));
        ActionStatus status = runToSettlement(
                engine(broken, steady).need(new ItemRequest(WantedItem.ofItem("minecraft:coal"), 3, "烧炼的燃料"),
                        PERMISSIONS));
        assertEquals(ActionStatus.done(), status);
        assertEquals(3, countOf("minecraft:coal"));
    }

    @Test
    void 白跑一趟的来源不再回头_最后如实说缺什么() {
        ScriptedSource emptyChest = new ScriptedSource("记得的箱子", backpack)
                .answer(new SourceQuote.Offer("记得的箱子", 5, new AcquisitionCost(5, 4), null))
                .onBegin(ScriptedSource.Ending.DELIVER_NOTHING);
        ActionStatus status = runToSettlement(
                engine(emptyChest).need(new ItemRequest(WantedItem.ofItem("minecraft:iron_ingot"), 2, "工具准备"),
                        PERMISSIONS));
        ActionStatus.Failed failed = assertInstanceOf(ActionStatus.Failed.class, status);
        assertEquals(Problem.Kind.NEED_ITEM, failed.problem().kind());
        assertTrue(failed.problem().message().contains("记得的箱子"), "问题里要点名白跑的来源");
    }

    @Test
    void 报价超出愿意走的距离_挡下并写进给不了的原因() {
        ScriptedSource far = new ScriptedSource("记得的箱子", backpack)
                .answer(new SourceQuote.Offer("记得的箱子", 4, new AcquisitionCost(60, 4), null));
        ActionStatus status = runToSettlement(engine(far).need(
                new ItemRequest(WantedItem.ofItem("minecraft:coal"), 2, "烧炼的燃料"), PERMISSIONS,
                new ItemAcquisition.Scope(Set.of(), 50.0, null), null));
        ActionStatus.Failed failed = assertInstanceOf(ActionStatus.Failed.class, status);
        assertTrue(failed.problem().message().contains("记得的箱子：在愿意走的 50 格之外"),
                failed.problem().message());
    }

    @Test
    void 报价写的来源名和自称不一样_做砸后按报价上的名字划掉() {
        // 同一来源分好几路报价时报价上的名字与 describe 不同：做砸了按报价上的名字认划掉的，
        // 下一轮照常问它价（没划到来源本身），但这份报价不再参与，也不再动手。
        ScriptedSource mismatched = new ScriptedSource("记得的箱子", backpack)
                .answer(new SourceQuote.Offer("记得的箱子（东头）", 2, new AcquisitionCost(5, 4), null))
                .onBegin(ScriptedSource.Ending.FAIL);
        ActionStatus status = runToSettlement(engine(mismatched).need(
                new ItemRequest(WantedItem.ofItem("minecraft:coal"), 2, "烧炼的燃料"), PERMISSIONS));
        ActionStatus.Failed failed = assertInstanceOf(ActionStatus.Failed.class, status);
        assertTrue(failed.problem().message().contains("试过记得的箱子（东头）"), failed.problem().message());
        assertEquals(2, mismatched.askedTimes(), "划掉的是报价上的名字，下一轮照样问它价");
        assertEquals(1, mismatched.begunTimes(), "划掉的报价不再动手");
    }

    @Test
    void 还没实现的来源_如实记进给不了的原因() {
        ScriptedSource unsupported = new ScriptedSource("随身背包", backpack)
                .answer(new SourceQuote.Unsupported("随身背包", "需要的模组没装"));
        ActionStatus status = runToSettlement(engine(unsupported).need(
                new ItemRequest(WantedItem.ofItem("minecraft:coal"), 2, "烧炼的燃料"), PERMISSIONS));
        ActionStatus.Failed failed = assertInstanceOf(ActionStatus.Failed.class, status);
        assertTrue(failed.problem().message().contains("随身背包：不支持（需要的模组没装）"),
                failed.problem().message());
    }

    @Test
    void 来源点出去没能确认的交互_一句一条交回给发起的一方() {
        // 箱子那边点出去了、游戏一直没回音：货一件没进包，引擎照旧认输换路、以缺东西结束，
        // 点出去没确认的事实不再拼进失败原因，单独交回给发起拿东西的一方。
        ScriptedSource chest = new ScriptedSource("记得的箱子", backpack)
                .answer(new SourceQuote.Offer("记得的箱子", 8, new AcquisitionCost(5, 4), null))
                .onBegin(ScriptedSource.Ending.UNCONFIRMED);
        CollectedRecords reported = new CollectedRecords();
        ActionStatus status = runToSettlement(engine(chest).need(
                new ItemRequest(WantedItem.ofItem("minecraft:coal"), 3, "火把"), PERMISSIONS,
                ItemAcquisition.Scope.ALL, null, reported));
        assertInstanceOf(ActionStatus.Failed.class, status);
        assertEquals(List.of("记得的箱子里拿minecraft:coal：点出去了但没能确认结果"), reported.unconfirmedNotes());
        assertEquals("取货", reported.unconfirmed.getFirst().what());
    }

    @Test
    void 同一场拿东西连续两步_各有没能确认的交互_一句一条都交回() {
        // 同一个来源起两步（第一次拿 1 件不够、重新问价再起一步拿第 2 件）：两步各自点出去没确认的
        // 事实都要交回，第二步的不能被第一步的偏移整段挤掉——每换一步事实从头计数。
        ItemSource stepwise = new ItemSource() {
            private int begun;

            @Override public String describe() {
                return "矿";
            }

            @Override public AcquireVia via() {
                return AcquireVia.MINE;
            }

            @Override public SourceQuote quote(ItemRequest request, SourceContext context) {
                return new SourceQuote.Offer("矿", 1, new AcquisitionCost(4, 2), null);
            }

            @Override public Optional<Action> begin(ItemRequest request, SourceQuote.Offer offer,
                    SourceContext context) {
                begun++;
                return Optional.of(new UnconfirmedBatch(backpack, request.wanted().specifier(),
                        "矿里挖第 " + begun + " 批：点出去了但没能确认结果"));
            }
        };
        CollectedRecords reported = new CollectedRecords();
        ActionStatus status = runToSettlement(engine(stepwise).need(
                new ItemRequest(WantedItem.ofItem("minecraft:coal"), 2, "火把"), PERMISSIONS,
                ItemAcquisition.Scope.ALL, null, reported));

        assertEquals(ActionStatus.done(), status);
        assertEquals(List.of(
                "矿里挖第 1 批：点出去了但没能确认结果",
                "矿里挖第 2 批：点出去了但没能确认结果"), reported.unconfirmedNotes());
    }

    @Test
    void 备料的嵌套请求_接住外层的记账口() {
        // 外层要木板，做木板的来源在推进时回引擎要原木（嵌套一次）：箱子里点原木没能确认的事实要记到最外层的发起方。
        ScriptedSource chest = new ScriptedSource("记得的箱子", backpack)
                .answer(new SourceQuote.Offer("记得的箱子", 8, new AcquisitionCost(5, 4), null))
                .onBegin(ScriptedSource.Ending.UNCONFIRMED);
        NestingSource planks = new NestingSource("minecraft:oak_planks",
                new ItemRequest(WantedItem.ofItem("minecraft:oak_log"), 1, "做木板的原木"));
        ItemAcquisition acquisition = engine(planks, new OnlyFor("minecraft:oak_log", chest));
        planks.engine = acquisition;
        CollectedRecords reported = new CollectedRecords();
        runToSettlement(acquisition.need(
                new ItemRequest(WantedItem.ofItem("minecraft:oak_planks"), 4, "施工备料"), PERMISSIONS,
                ItemAcquisition.Scope.ALL, null, reported));
        assertTrue(reported.unconfirmedNotes().stream().anyMatch(fact -> fact.contains("minecraft:oak_log")
                && fact.contains("没能确认")), "嵌套里没能确认的事实记到了外层发起的一方");
    }

    @Test
    void 建出来没开始做的备料动作不占着链() {
        // 来源一口气建好一串备料动作，前面一步失败了，后面的从没推进过：它们不能留在链上，
        // 之后再要同一样东西照常去拿，不报"转了圈"。
        ScriptedSource chest = new ScriptedSource("记得的箱子", backpack)
                .answer(new SourceQuote.Offer("记得的箱子", 8, new AcquisitionCost(5, 4), null));
        ItemAcquisition acquisition = engine(chest);
        acquisition.actionFor(new ItemRequest(WantedItem.ofItem("minecraft:crafting_table"), 1, "就地摆放的工作站"),
                PERMISSIONS);
        ActionStatus status = runToSettlement(acquisition.need(
                new ItemRequest(WantedItem.ofItem("minecraft:crafting_table"), 1, "开局"), PERMISSIONS));
        assertInstanceOf(ActionStatus.Done.class, status);
        assertTrue(countOf("minecraft:crafting_table") >= 1, "照常拿到了工作台");
    }

    @Test
    void 来源动手时拿到任务的记账口_自制中间产物逐笔进结果_要的那件不重复记() {
        // 合成的现场动作自制了木板、木棍这类中间产物，也做出了点名要的东西：
        // 交给来源的记账口滤掉点名那件的入包（它由发起的任务按净拿到几件结算），其余原样进结果。
        CollectedRecords reported = new CollectedRecords();
        List<TaskRecords> handed = new ArrayList<>();
        ItemSource crafting = new ItemSource() {
            @Override public String describe() {
                return "自己做";
            }
            @Override public AcquireVia via() {
                return AcquireVia.CRAFT;
            }
            @Override public SourceQuote quote(ItemRequest request, SourceContext context) {
                return new SourceQuote.Offer("自己做", request.count(), new AcquisitionCost(0, 4), null);
            }
            @Override public Optional<Action> begin(ItemRequest request, SourceQuote.Offer offer,
                    SourceContext context) {
                handed.add(context.records());
                TaskRecords records = context.records();
                return Optional.of(new Action() {
                    @Override public ActionStatus tick(TickContext tick) {
                        if (records != null) {
                            records.change(Change.of(Change.Kind.ITEM_GAINED, "minecraft:stick", 4));
                            records.change(Change.of(Change.Kind.ITEM_GAINED, request.wanted().specifier(), 1));
                        }
                        backpack.add("minecraft:stick", 4);
                        backpack.add(request.wanted().specifier(), 1);
                        return ActionStatus.done();
                    }
                    @Override public String describe() {
                        return "在工作台上做一次";
                    }
                });
            }
        };
        ActionStatus status = runToSettlement(engine(crafting).need(
                new ItemRequest(WantedItem.ofItem("minecraft:wooden_pickaxe"), 1, "开局"), PERMISSIONS,
                ItemAcquisition.Scope.ALL, null, reported));
        assertEquals(ActionStatus.done(), status);
        assertNotNull(handed.getFirst(), "来源动手时拿到发起任务的记账口");
        assertEquals(List.of("minecraft:stick"), reported.changes.stream()
                        .filter(change -> change.kind() == Change.Kind.ITEM_GAINED)
                        .map(Change::what).toList(),
                "自制中间产物逐笔进了 changes，点名那件不在来源的账上");
    }

    @Test
    void 发起时没给记账口_来源拿到的是空_做了什么都不记() {
        List<TaskRecords> handed = new ArrayList<>();
        ItemSource crafting = new ItemSource() {
            @Override public String describe() {
                return "自己做";
            }
            @Override public AcquireVia via() {
                return AcquireVia.CRAFT;
            }
            @Override public SourceQuote quote(ItemRequest request, SourceContext context) {
                return new SourceQuote.Offer("自己做", request.count(), new AcquisitionCost(0, 4), null);
            }
            @Override public Optional<Action> begin(ItemRequest request, SourceQuote.Offer offer,
                    SourceContext context) {
                handed.add(context.records());
                return Optional.of(new Action() {
                    @Override public ActionStatus tick(TickContext tick) {
                        backpack.add(request.wanted().specifier(), 1);
                        return ActionStatus.done();
                    }
                    @Override public String describe() {
                        return "在工作台上做一次";
                    }
                });
            }
        };
        ActionStatus status = runToSettlement(engine(crafting).need(
                new ItemRequest(WantedItem.ofItem("minecraft:oak_planks"), 4, "施工备料"), PERMISSIONS,
                ItemAcquisition.Scope.ALL, what -> { }));
        assertEquals(ActionStatus.done(), status);
        assertNull(handed.getFirst(), "没接记账口的执行不记账");
    }

    @Test
    void 谁也给不了_问题里带上各家给不了的原因() {
        ScriptedSource none = new ScriptedSource("记得的箱子", backpack)
                .answer(new SourceQuote.Unavailable("记得的箱子", "没装着这个"));
        ActionStatus status = runToSettlement(
                engine(none).need(new ItemRequest(WantedItem.ofItem("minecraft:diamond"), 1, "工具准备"),
                        PERMISSIONS));
        ActionStatus.Failed failed = assertInstanceOf(ActionStatus.Failed.class, status);
        assertEquals(Problem.Kind.NEED_ITEM, failed.problem().kind());
        assertTrue(failed.problem().message().contains("没装着这个"));
    }

    @Test
    void 来源接不下这次执行_也记一笔_失败说明里不缺原因() {
        // 实机 10-16：做床失败只报"问过各来源都拿不到"，craft 来源接不下执行被划掉时没记任何经过，
        // 失败说明一条原因都没有，agent 不知道该修什么。
        ScriptedSource refusing = new ScriptedSource("自己做", backpack)
                .answer(new SourceQuote.Offer("自己做", 1,
                        new AcquisitionCost(0, 2, 0), "有配方",
                        "minecraft:magenta_bed"))
                .onBegin(ScriptedSource.Ending.UNAVAILABLE);
        ActionStatus status = runToSettlement(
                engine(refusing).need(new ItemRequest(WantedItem.ofItem("minecraft:magenta_bed"), 1, "睡觉"),
                        PERMISSIONS));
        ActionStatus.Failed failed = assertInstanceOf(ActionStatus.Failed.class, status);
        assertTrue(failed.problem().message().contains("接不下这次执行"), failed.problem().message());
    }

    @Test
    void 全被许可挡下_交许可问题() {
        ScriptedSource guarded = new ScriptedSource("采掘", backpack)
                .answer(new SourceQuote.NeedsApproval("采掘", Problem.of(Problem.Kind.NEED_APPROVAL,
                        "(1, 64, 1) 是玩家放的，任何许可档位都不动它")));
        ActionStatus status = runToSettlement(
                engine(guarded).need(new ItemRequest(WantedItem.ofItem("minecraft:coal"), 1, "火把"),
                        PERMISSIONS));
        ActionStatus.Failed failed = assertInstanceOf(ActionStatus.Failed.class, status);
        assertEquals(Problem.Kind.NEED_APPROVAL, failed.problem().kind());
    }

    @Test
    void 背包只剩贵重品_如实失败带建议_不再征求同意() {
        FakeBackpack full = new FakeBackpack(1, new BackpackStack(
                "minecraft:diamond", 1, 64, false, false, true, false));
        InventorySpace space = new InventorySpace(ItemsToKeep.NOTHING, full, Optional.empty(), Optional.empty(),
                Optional.empty(), Optional.empty());
        ScriptedSource chest = new ScriptedSource("记得的箱子", full)
                .answer(new SourceQuote.Offer("记得的箱子", 5, new AcquisitionCost(5, 4), null));
        ItemAcquisition acquisition = new ItemAcquisition(List.of(chest), full, offhand, tags,
                new FixedSpot(0, 64, 0), Optional.of(space), ItemAcquisition.DEFAULT_MAX_DEPTH);
        ActionStatus status = runToSettlement(
                acquisition.need(new ItemRequest(WantedItem.ofItem("minecraft:coal"), 1, "火把"), PERMISSIONS));
        ActionStatus.Failed failed = assertInstanceOf(ActionStatus.Failed.class, status);
        // 背包满如实失败：不再报 NEED_APPROVAL 问句——那是在为一个没有许可开关的动作征求同意；
        // 建议里给出处置用的能力名，取舍交调用方。
        assertEquals(Problem.Kind.INVENTORY_FULL, failed.problem().kind());
        assertTrue(failed.problem().suggestion().contains("drop"), failed.problem().suggestion());
        assertTrue(failed.problem().suggestion().contains("deposit"), failed.problem().suggestion());
    }

    @Test
    void 一次要几样_背包只剩贵重品_种类是背包腾不出() {
        // 腾背包如实失败：一次要几样的收场把种类照实传成 INVENTORY_FULL，不再有等着回答的问句。
        FakeBackpack full = new FakeBackpack(1, new BackpackStack(
                "minecraft:diamond", 1, 64, false, false, true, false));
        InventorySpace space = new InventorySpace(ItemsToKeep.NOTHING, full, Optional.empty(), Optional.empty(),
                Optional.empty(), Optional.empty());
        ScriptedSource chest = new ScriptedSource("记得的箱子", full)
                .answer(new SourceQuote.Offer("记得的箱子", 5, new AcquisitionCost(5, 4), null));
        ItemAcquisition acquisition = new ItemAcquisition(List.of(chest), full, offhand, tags,
                new FixedSpot(0, 64, 0), Optional.of(space), ItemAcquisition.DEFAULT_MAX_DEPTH);
        ActionStatus status = runToSettlement(acquisition.needSeveral(
                List.of(new ItemRequest(WantedItem.ofItem("minecraft:coal"), 1, "火把")),
                PERMISSIONS, ItemAcquisition.Scope.ALL, null, null));
        ActionStatus.Failed failed = assertInstanceOf(ActionStatus.Failed.class, status);
        assertEquals(Problem.Kind.INVENTORY_FULL, failed.problem().kind());
        assertTrue(!failed.problem().message().contains("可以吗"), "不再有征求同意的问句：" + failed.problem().message());
        assertTrue(failed.problem().suggestion().contains("drop"), failed.problem().suggestion());
    }

    @Test
    void 一次要几样_真腾不出_种类是背包腾不出() {
        // 背包塞满、能动的全动了也腾不出：按对外接口的约定如实报 INVENTORY_FULL，不再按缺东西算。
        FakeBackpack full = new FakeBackpack(1, new BackpackStack(
                "minecraft:coal", 64, 64, false, false, false, false));
        InventorySpace space = new InventorySpace(ItemsToKeep.NOTHING, full, Optional.empty(), Optional.empty(),
                Optional.empty(), Optional.empty());
        ScriptedSource chest = new ScriptedSource("记得的箱子", full)
                .answer(new SourceQuote.Offer("记得的箱子", 5, new AcquisitionCost(5, 4), null));
        ItemAcquisition acquisition = new ItemAcquisition(List.of(chest), full, offhand, tags,
                new FixedSpot(0, 64, 0), Optional.of(space), ItemAcquisition.DEFAULT_MAX_DEPTH);
        ActionStatus status = runToSettlement(acquisition.needSeveral(
                List.of(new ItemRequest(WantedItem.ofItem("minecraft:coal"), 1, "火把")),
                PERMISSIONS, ItemAcquisition.Scope.ALL, null, null));
        ActionStatus.Failed failed = assertInstanceOf(ActionStatus.Failed.class, status);
        assertEquals(Problem.Kind.INVENTORY_FULL, failed.problem().kind());
    }

    @Test
    void 背包没空格但能并进半堆_不腾地方直接拿() {
        // 身上已有 30 块圆石、背包没空格：再要 5 块能并进这一堆，不该先腾格子（这里也腾不出来）。
        FakeBackpack full = new FakeBackpack(1, new BackpackStack(
                "minecraft:cobblestone", 30, 64, false, false, false, true));
        InventorySpace space = new InventorySpace(ItemsToKeep.NOTHING, full, Optional.empty(), Optional.empty(),
                Optional.empty(), Optional.empty());
        ScriptedSource chest = new ScriptedSource("记得的箱子", full)
                .answer(new SourceQuote.Offer("记得的箱子", 5, new AcquisitionCost(5, 4), null));
        ItemAcquisition acquisition = new ItemAcquisition(List.of(chest), full, offhand, tags,
                new FixedSpot(0, 64, 0), Optional.of(space), ItemAcquisition.DEFAULT_MAX_DEPTH);
        ActionStatus status = runToSettlement(
                acquisition.need(new ItemRequest(WantedItem.ofItem("minecraft:cobblestone"), 5, "垫脚"), PERMISSIONS));
        assertInstanceOf(ActionStatus.Done.class, status);
        assertEquals(1, chest.begunTimes());
    }

    @Test
    void 卡在半路时_试过的经过摊平一句一条() {
        // 来源做砸了划掉、换下一个还在磨蹭：引擎答得出这一场试过什么、各为什么不成，
        // 任务卡住收场时摊平讲一次，不倒逐层嵌套的进行经过。
        ScriptedSource chest = new ScriptedSource("记得的箱子", backpack)
                .answer(new SourceQuote.Offer("记得的箱子", 3, new AcquisitionCost(5, 4), null))
                .onBegin(ScriptedSource.Ending.DELIVER_NOTHING);
        List<String> seen = new ArrayList<>();
        ItemAcquisition[] engine = new ItemAcquisition[1];
        ItemSource slow = new ItemSource() {
            @Override public String describe() {
                return "慢慢找";
            }
            @Override public AcquireVia via() {
                return AcquireVia.MINE;
            }
            @Override public SourceQuote quote(ItemRequest request, SourceContext context) {
                return new SourceQuote.Offer("慢慢找", 3, new AcquisitionCost(9, 4), null);
            }
            @Override public Optional<Action> begin(ItemRequest request, SourceQuote.Offer offer,
                    SourceContext context) {
                return Optional.of(new Action() {
                    @Override public ActionStatus tick(TickContext tick) {
                        // 磨蹭的那几刻正是"卡在半路"：这一场试过的经过此刻答得出（在拿东西的链上）。
                        seen.add(engine[0].triedSoFar());
                        return ActionStatus.running();
                    }
                    @Override public String describe() {
                        return "慢慢找";
                    }
                });
            }
        };
        engine[0] = engine(chest, slow);
        Action need = engine[0].need(
                new ItemRequest(WantedItem.ofItem("minecraft:coal"), 3, "火把"), PERMISSIONS);
        for (int tick = 1; tick <= 30; tick++) {
            if (need.tick(new StubTick(tick)) instanceof ActionStatus.Failed) break;
        }
        assertTrue(seen.stream().anyMatch(tried -> tried.contains("记得的箱子")),
                "试过的来源要一句一条：" + seen);
        assertTrue(seen.stream().noneMatch(tried -> tried.contains("（第 ")),
                "经过不带嵌套括号：" + seen);
    }

    @Test
    void 备料转圈当场拒绝() {
        // 来源推进时又回到引擎要同样的东西：引擎认出转圈，嵌套的那一下当场失败。
        NestingSource iron = new NestingSource("minecraft:iron_ingot",
                new ItemRequest(WantedItem.ofItem("minecraft:iron_ingot"), 1, "工具准备"));
        ItemAcquisition acquisition = engine(iron);
        iron.engine = acquisition;
        runToSettlement(acquisition.actionFor(
                new ItemRequest(WantedItem.ofItem("minecraft:iron_ingot"), 1, "工具准备"), PERMISSIONS));
        ActionStatus.Failed failed = assertInstanceOf(ActionStatus.Failed.class, iron.nestedEnding);
        assertTrue(failed.problem().message().contains("转了圈"));
    }

    @Test
    void 备料超过深度上限当场拒绝() {
        NestingSource ore = new NestingSource("minecraft:raw_iron",
                new ItemRequest(WantedItem.ofItem("minecraft:iron_ore"), 1, "备原料"));
        ItemAcquisition shallow = new ItemAcquisition(List.of(ore), backpack, offhand, tags,
                new FixedSpot(0, 64, 0), Optional.empty(), 1);
        ore.engine = shallow;
        runToSettlement(shallow.actionFor(
                new ItemRequest(WantedItem.ofItem("minecraft:raw_iron"), 1, "备原料"), PERMISSIONS));
        ActionStatus.Failed failed = assertInstanceOf(ActionStatus.Failed.class, ore.nestedEnding);
        assertTrue(failed.problem().message().contains("层数太深"));
    }

    @Test
    void 一次要几样_第一样被顺手拿到_第二样不再单独去弄() {
        // 开一次箱把铁锭和煤一起拿了：引擎按单子先弄铁锭，煤已经在身上，第二样不再去开一次箱。
        List<List<ItemRequest>> alsoSeen = new ArrayList<>();
        ItemSource chest = new ItemSource() {
            @Override public String describe() {
                return "箱子";
            }

            @Override public AcquireVia via() {
                return AcquireVia.CONTAINER;
            }

            @Override public SourceQuote quote(ItemRequest request, SourceContext context) {
                return new SourceQuote.Offer("箱子", request.count(), new AcquisitionCost(4, 2), null);
            }

            @Override public Optional<Action> begin(ItemRequest request, SourceQuote.Offer offer, SourceContext context) {
                alsoSeen.add(context.alsoWanted());
                return Optional.of(new Action() {
                    @Override public ActionStatus tick(TickContext tick) {
                        backpack.add("minecraft:iron_ingot", 3);
                        backpack.add("minecraft:coal", 5);
                        return ActionStatus.done();
                    }

                    @Override public String describe() {
                        return "开箱取货";
                    }
                });
            }
        };
        ItemRequest iron = new ItemRequest(WantedItem.ofItem("minecraft:iron_ingot"), 3, "工具准备");
        ItemRequest coal = new ItemRequest(WantedItem.ofItem("minecraft:coal"), 5, "工具准备");
        ActionStatus status = runToSettlement(engine(chest).needSeveral(List.of(iron, coal), PERMISSIONS,
                ItemAcquisition.Scope.ALL, null, null));

        assertEquals(ActionStatus.done(), status);
        assertEquals(1, alsoSeen.size(), "第二样已经拿到，不再单独去弄");
        assertEquals("minecraft:coal", alsoSeen.getFirst().getFirst().wanted().specifier(),
                "顺手还要的那一样交给来源");
        assertEquals(3, countOf("minecraft:iron_ingot"));
        assertEquals(5, countOf("minecraft:coal"));
    }

    @Test
    void 一次要几样_一样弄不到_别的照拿() {
        ItemSource picky = new ItemSource() {
            @Override public String describe() {
                return "箱子";
            }

            @Override public AcquireVia via() {
                return AcquireVia.CONTAINER;
            }

            @Override public SourceQuote quote(ItemRequest request, SourceContext context) {
                return new SourceQuote.Offer("箱子", request.count(), new AcquisitionCost(4, 2), null);
            }

            @Override public Optional<Action> begin(ItemRequest request, SourceQuote.Offer offer, SourceContext context) {
                if (request.wanted().itemId().equals("minecraft:iron_ingot")) {
                    return Optional.of(new Action() {
                        @Override public ActionStatus tick(TickContext tick) {
                            return ActionStatus.failed(Problem.of(Problem.Kind.TARGET_GONE, "箱子没了"));
                        }

                        @Override public String describe() {
                            return "箱子没了";
                        }
                    });
                }
                return Optional.of(new Action() {
                    @Override public ActionStatus tick(TickContext tick) {
                        backpack.add("minecraft:coal", 5);
                        return ActionStatus.done();
                    }

                    @Override public String describe() {
                        return "拿煤";
                    }
                });
            }
        };
        ItemRequest iron = new ItemRequest(WantedItem.ofItem("minecraft:iron_ingot"), 3, "工具准备");
        ItemRequest coal = new ItemRequest(WantedItem.ofItem("minecraft:coal"), 5, "工具准备");
        ActionStatus status = runToSettlement(engine(picky).needSeveral(List.of(iron, coal), PERMISSIONS,
                ItemAcquisition.Scope.ALL, null, null));

        assertInstanceOf(ActionStatus.Failed.class, status, "有一样没弄到，整张单子以问题收场");
        assertEquals(0, countOf("minecraft:iron_ingot"));
        assertEquals(5, countOf("minecraft:coal"), "另一样照拿");
    }

    private long countOf(String itemId) {
        return backpack.stacks().stream()
                .filter(stack -> stack.itemId().equals(itemId))
                .mapToLong(stack -> stack.count())
                .sum();
    }

    @Test
    void 问远近时说不准有没有的排在记得有的后面() {
        // 没读过的随身背包对什么都报"可能有"、距离 0；记得 AE 里有的报明确数量。远近按记得有的那家算。
        ScriptedSource backpackUnknown = new ScriptedSource("随身背包", backpack)
                .answer(new SourceQuote.Offer("随身背包", SourceQuote.Offer.UNKNOWN_COUNT, new AcquisitionCost(0, 3), "可能有"));
        ScriptedSource known = new ScriptedSource("ME 终端", backpack)
                .answer(new SourceQuote.Offer("ME 终端", 16, new AcquisitionCost(5, 3), "记得有"));
        assertEquals(Optional.of(5d), engine(backpackUnknown, known).nearestDistanceBlocks(
                new ItemRequest(WantedItem.ofItem("minecraft:spruce_log"), 1, "做木板"), PERMISSIONS));
        assertEquals(Optional.of(PriceAsks.UNKNOWN_STOCK_BLOCKS), engine(backpackUnknown).nearestDistanceBlocks(
                new ItemRequest(WantedItem.ofItem("minecraft:oak_log"), 1, "做木板"), PERMISSIONS));
    }

    @Test
    void 身上已有货又要最大件数时_没有来源不能直接报拿够() {
        // 三件原有库存不能被误当成新拿到的货，整单和单样取货都要如实报缺。
        backpack.add("minecraft:oak_log", 3);
        var logs = new ItemRequest(WantedItem.ofItem("minecraft:oak_log"), Integer.MAX_VALUE, "备料");
        var coal = new ItemRequest(WantedItem.ofItem("minecraft:coal"), 1, "备料");
        var empty = new ScriptedSource("空箱子", backpack)
                .answer(new SourceQuote.Unavailable("空箱子", "没有货"));
        assertInstanceOf(ActionStatus.Failed.class, runToSettlement(engine(empty).need(logs, PERMISSIONS)));
        var several = engine(empty).needSeveral(List.of(coal, logs), PERMISSIONS, ItemAcquisition.Scope.ALL, null, null);
        var failure = assertInstanceOf(ActionStatus.Failed.class, runToSettlement(several));
        assertTrue(failure.problem().message().contains("2147483647"), failure.problem().message());
    }
}
