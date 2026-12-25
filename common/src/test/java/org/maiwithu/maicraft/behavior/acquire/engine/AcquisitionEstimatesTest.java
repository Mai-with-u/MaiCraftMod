// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiFunction;

import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.acquire.FakeBackpack;
import org.maiwithu.maicraft.behavior.acquire.FakeOffhand;
import org.maiwithu.maicraft.behavior.acquire.FakeTags;
import org.maiwithu.maicraft.behavior.acquire.FixedSpot;
import org.maiwithu.maicraft.behavior.acquire.spi.AcquireVia;
import org.maiwithu.maicraft.behavior.acquire.spi.AcquisitionCost;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemSource;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceContext;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceQuote;
import org.maiwithu.maicraft.behavior.acquire.spi.ToolWear;
import org.maiwithu.maicraft.behavior.acquire.spi.WantedItem;
import org.maiwithu.maicraft.behavior.acquire.mining.ToolMaking;
import org.maiwithu.maicraft.kernel.ability.EstimationState;
import org.maiwithu.maicraft.kernel.ability.GoalEstimate;
import org.maiwithu.maicraft.kernel.ability.GoalEstimate.Effort;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;

/**
 * 动手前估算：按引擎此刻会走的路往下估原料，档位取最重、秒数相加、最远取最大；
 * 挑中的路走不通就换下一条；只问价不动手；弄不到的原因同一样只讲一次。
 */
class AcquisitionEstimatesTest {

    private static final Permissions PERMISSIONS = Permissions.DEFAULT;
    private static final String SWORD = "minecraft:wooden_sword";
    private static final String PLANKS = "minecraft:oak_planks";
    private static final String STICK = "minecraft:stick";
    private static final String LOG = "minecraft:oak_log";
    private static final String WOOL = "minecraft:white_wool";
    private static final String BED = "minecraft:white_bed";

    private final Stub craft = new Stub("自己做", AcquireVia.CRAFT);
    private final Stub mine = new Stub("采掘", AcquireVia.MINE);
    private final Stub hunt = new Stub("狩猎", AcquireVia.HUNT);
    private final Stub chest = new Stub("记得的箱子", AcquireVia.CONTAINER);

    private ItemAcquisition engine() {
        return new ItemAcquisition(List.of(craft, mine, hunt, chest), new FakeBackpack(36), new FakeOffhand(),
                new FakeTags(), new FixedSpot(0, 64, 0), Optional.empty(), ItemAcquisition.DEFAULT_MAX_DEPTH);
    }

    // 层数上限换成小的：测超层时不用搭十几层的配方。
    private ItemAcquisition engine(int maxDepth) {
        return new ItemAcquisition(List.of(craft, mine, hunt, chest), new FakeBackpack(36), new FakeOffhand(),
                new FakeTags(), new FixedSpot(0, 64, 0), Optional.empty(), maxDepth);
    }

    private static ItemRequest want(String item, int count) {
        return new ItemRequest(WantedItem.ofItem(item), count, "测试");
    }

    private static ItemAcquisition.Scope maxDistance(double blocks) {
        return new ItemAcquisition.Scope(Set.of(), blocks, null);
    }

    // 木剑在背包合成格里做，缺木板、木棍；木板、木棍也在背包里做，原料（原木）各自由测试给。
    private void swordRecipes() {
        craft.offer(SWORD, (request, context) -> new SourceQuote.Offer("自己做", 1, new AcquisitionCost(0, 6, 64),
                "附近没有工作台，会在身边放一个，做完挖下来收回背包", "sword"), List.of(want(PLANKS, 2), want(STICK, 1)));
        craft.offer(STICK, (request, context) -> new SourceQuote.Offer("自己做", 4, new AcquisitionCost(0, 5),
                "在背包的合成格里做，不用工作台", "stick"), List.of());
    }

    @Test
    void 身上的原木就够做木剑_不用离开_给秒数不给距离() {
        swordRecipes();
        craft.offer(PLANKS, (request, context) -> new SourceQuote.Offer("自己做", 4, new AcquisitionCost(0, 5),
                "在背包的合成格里做，不用工作台", "planks"), List.of());

        GoalEstimate estimate = engine().estimate(want(SWORD, 1), PERMISSIONS);

        assertEquals(Effort.READY, estimate.effort());
        assertNull(estimate.farthestBlocks(), "不用离开不说走多远");
        assertNotNull(estimate.roughSeconds());
        assertTrue(estimate.roughSeconds() > 0);
        assertTrue(estimate.how().contains("缺 minecraft:oak_planks ×2、minecraft:stick ×1"), estimate.how());
        assertEquals(0, craft.begun + mine.begun + hunt.begun + chest.begun, "估算不动手");
    }

    @Test
    void 身上没原木_十四格外有树_整件是知道在哪_最远十四格() {
        swordRecipes();
        craft.offer(PLANKS, (request, context) -> new SourceQuote.Offer("自己做", 4, new AcquisitionCost(0, 5, 32),
                "在背包的合成格里做，不用工作台", "planks"), List.of(want(LOG, 1)));
        mine.offer(LOG, (request, context) -> new SourceQuote.Offer("采掘", 5, new AcquisitionCost(14, 2), null),
                List.of());

        GoalEstimate estimate = engine().estimate(want(SWORD, 1), PERMISSIONS);

        assertEquals(Effort.NEARBY, estimate.effort());
        assertEquals(14.0, estimate.farthestBlocks());
        assertNotNull(estimate.roughSeconds());
        // 定了档位的那一样原料接着讲，一路讲到十四格外的树。
        assertTrue(estimate.how().contains("采掘（14 格外）"), estimate.how());
    }

    @Test
    void 羊毛_看见羊是知道在哪_给了出门距离是要出去找_没给是弄不到() {
        hunt.offer(WOOL, (request, context) -> context.maxDistanceBlocks() == null
                ? new SourceQuote.Unavailable("狩猎", "已加载的范围里没有会掉出它的生物；不越界去找")
                : new SourceQuote.Offer("狩猎", SourceQuote.Offer.UNKNOWN_COUNT,
                        new AcquisitionCost(context.maxDistanceBlocks(), 7), "附近没有，出去找", "search").outToSearch(),
                List.of());

        GoalEstimate searching = engine().estimate(List.of(want(WOOL, 3)), PERMISSIONS, maxDistance(128));
        assertEquals(Effort.SEARCH, searching.effort());
        assertEquals(128.0, searching.farthestBlocks());
        assertNull(searching.roughSeconds(), "要出去找不编秒数");

        GoalEstimate blocked = engine().estimate(want(WOOL, 3), PERMISSIONS);
        assertEquals(Effort.BLOCKED, blocked.effort());
        assertTrue(blocked.how().contains("不越界去找"), blocked.how());

        hunt.offer(WOOL, (request, context) -> new SourceQuote.Offer("狩猎", 3, new AcquisitionCost(20, 7), null),
                List.of());
        assertEquals(Effort.NEARBY, engine().estimate(want(WOOL, 3), PERMISSIONS).effort());
    }

    @Test
    void 床的原料不带出门距离_附近没羊就是弄不到_羊毛的原因只讲一次() {
        bedRecipe();
        hunt.offer(WOOL, (request, context) -> context.maxDistanceBlocks() == null
                ? new SourceQuote.Unavailable("狩猎", "已加载的范围里没有会掉出白色羊毛的生物")
                : new SourceQuote.Offer("狩猎", 3, new AcquisitionCost(context.maxDistanceBlocks(), 7), null)
                        .outToSearch(), List.of());

        // 给了 max_distance 也只管床这一样：备羊毛问遍来源、不出门找。
        GoalEstimate estimate = engine().estimate(List.of(want(BED, 1)), PERMISSIONS, maxDistance(128));

        assertEquals(Effort.BLOCKED, estimate.effort());
        String how = estimate.how();
        assertTrue(how.contains("minecraft:white_wool ×3 弄不到"), how);
        int first = how.indexOf("已加载的范围里没有会掉出白色羊毛的生物");
        assertTrue(first >= 0, how);
        assertEquals(-1, how.indexOf("已加载的范围里没有会掉出白色羊毛的生物", first + 1), "同一个原因只讲一次：" + how);
    }

    @Test
    void 挑中的合成走不通_换成记得的箱子那条() {
        bedRecipe();
        // 箱子远得多，挑路时排在现做后面；现做走不通才轮到它。
        chest.offer(BED, (request, context) -> new SourceQuote.Offer("记得的箱子", 1, new AcquisitionCost(120, 4), null),
                List.of());

        GoalEstimate estimate = engine().estimate(want(BED, 1), PERMISSIONS);

        assertEquals(Effort.NEARBY, estimate.effort());
        assertEquals(120.0, estimate.farthestBlocks());
        assertTrue(estimate.how().startsWith("记得的箱子"), estimate.how());
    }

    @Test
    void 原料一样知道在哪一样要出去找_整件要出去找_还没看完加不用离开_整件估不了() {
        craft.offer(BED, (request, context) -> new SourceQuote.Offer("自己做", 1, new AcquisitionCost(0, 6), null, "bed"),
                List.of(want(WOOL, 3), want(PLANKS, 3)));
        mine.offer(PLANKS, (request, context) -> new SourceQuote.Offer("采掘", 3, new AcquisitionCost(12, 3), null),
                List.of());
        hunt.offer(WOOL, (request, context) -> new SourceQuote.Offer("狩猎", SourceQuote.Offer.UNKNOWN_COUNT,
                new AcquisitionCost(100, 7), null, "search").outToSearch(), List.of());
        assertEquals(Effort.SEARCH, engine().estimate(want(BED, 1), PERMISSIONS).effort());

        hunt.offer(WOOL, (request, context) -> new SourceQuote.NotYet("狩猎", "附近的生物还没看完"), List.of());
        mine.offer(PLANKS, (request, context) -> new SourceQuote.Offer("采掘", 3, new AcquisitionCost(2, 3), null),
                List.of());
        GoalEstimate looking = engine().estimate(want(BED, 1), PERMISSIONS);
        assertEquals(Effort.UNKNOWN, looking.effort());
        assertTrue(looking.stillLooking(), "附近还没看完，等一会儿再估可能就有了");
    }

    @Test
    void 一个来源还在看现场_别的来源有报价也估不了_和动手时一样先等() {
        // 冷索引：采掘还没看完，记得的箱子报得出价。动手时引擎会先等采掘看完再挑路（眼前的树排到箱子前面），
        // 估算这时按箱子那条估就和动手时走的不是同一条：如实说还在看，等一会儿再估。
        chest.offer(LOG, (request, context) -> new SourceQuote.Offer("记得的箱子", 3, new AcquisitionCost(40, 3), null),
                List.of());
        mine.offer(LOG, (request, context) -> new SourceQuote.NotYet("采掘", "附近的方块还没扫完"), List.of());
        GoalEstimate looking = engine().estimate(want(LOG, 3), PERMISSIONS);
        assertEquals(Effort.UNKNOWN, looking.effort());
        assertTrue(looking.stillLooking(), "附近还没看完，等一会儿再估就和动手时挑的同一条");

        mine.offer(LOG, (request, context) -> new SourceQuote.Offer("采掘", 3, new AcquisitionCost(12, 3), null),
                List.of());
        GoalEstimate settled = engine().estimate(want(LOG, 3), PERMISSIONS);
        assertEquals(Effort.NEARBY, settled.effort(), "看完了：眼前的树");
        assertTrue(!settled.stillLooking());
    }

    @Test
    void 原料链转回自己_那一样估不了_不卡住() {
        craft.offer(PLANKS, (request, context) -> new SourceQuote.Offer("自己做", 4, new AcquisitionCost(0, 5), null, "p"),
                List.of(want(LOG, 1)));
        craft.offer(LOG, (request, context) -> new SourceQuote.Offer("自己做", 1, new AcquisitionCost(0, 5), null, "l"),
                List.of(want(PLANKS, 9)));

        GoalEstimate estimate = engine().estimate(want(PLANKS, 4), PERMISSIONS);

        assertEquals(Effort.UNKNOWN, estimate.effort());
        assertTrue(estimate.how().contains("转回了它自己"), estimate.how());
    }

    @Test
    void 许可不让打羊_弄不到并说要放开哪项() {
        hunt.offer(WOOL, (request, context) -> new SourceQuote.NeedsApproval("狩猎",
                Problem.of(Problem.Kind.NEED_APPROVAL, "打羊要 kill_animals 许可", "放开 kill_animals")), List.of());

        GoalEstimate estimate = engine().estimate(want(WOOL, 1), PERMISSIONS);

        assertEquals(Effort.BLOCKED, estimate.effort());
        assertTrue(estimate.how().contains("要放开许可（打羊要 kill_animals 许可）"), estimate.how());
    }

    @Test
    void 报价超出愿意走的距离_挡下并写进弄不到的原因() {
        chest.offer(SWORD, (request, context) -> new SourceQuote.Offer("记得的箱子", 1,
                new AcquisitionCost(60, 4), null), List.of());

        GoalEstimate estimate = engine().estimate(List.of(want(SWORD, 1)), PERMISSIONS, maxDistance(50));

        assertEquals(Effort.BLOCKED, estimate.effort());
        assertTrue(estimate.how().contains("记得的箱子：在愿意走的 50 格之外"), estimate.how());
    }

    @Test
    void 风险折算不冒充距离_直线在愿意走的范围内照常估得出() {
        // 正下方 25 格的箱子：直线 25 格、深坑风险另记 25 格；max_distance=32 比的是直线，不能因为风险拒掉。
        chest.offer(SWORD, (request, context) -> new SourceQuote.Offer("记得的箱子", 1,
                new AcquisitionCost(25, 4).withRisk(25), null), List.of());

        GoalEstimate estimate = engine().estimate(List.of(want(SWORD, 1)), PERMISSIONS, maxDistance(32));

        assertEquals(Effort.NEARBY, estimate.effort());
        assertEquals(25.0, estimate.farthestBlocks(), "最远只报直线距离，不把风险折进去");
    }

    @Test
    void 还没实现的来源_不算问过_不说它不支持() {
        craft.offer(SWORD, (request, context) -> new SourceQuote.Unsupported("自己做", "需要的模组没装"), List.of());

        GoalEstimate estimate = engine().estimate(want(SWORD, 1), PERMISSIONS);

        assertEquals(Effort.BLOCKED, estimate.effort());
        assertTrue(!estimate.how().contains("不支持"), "模组没装、还没实现的来源说出来只是噪音：" + estimate.how());
    }

    @Test
    void 没开过的箱子_不冒充已经凑够件数() {
        chest.offer(SWORD, (request, context) -> new SourceQuote.Offer("记得的箱子",
                SourceQuote.Offer.UNKNOWN_COUNT, new AcquisitionCost(12, 4),
                "这只箱子只是看见过，没开过，不确定里面有什么", "chest"), List.of());

        GoalEstimate estimate = engine().estimate(want(SWORD, 10), PERMISSIONS);

        assertEquals(Effort.NEARBY, estimate.effort());
        assertTrue(estimate.uncertainQuantity(), "能走到箱边不能算前一步已经拿够");
        assertTrue(estimate.how().contains("数量说不准"), estimate.how());
        assertTrue(estimate.how().contains("明确能拿到的只够 0 件，还差 10 件"), estimate.how());
    }

    @Test
    void 一次要两样_外层取重的那档_秒数相加() {
        chest.offer(STICK, (request, context) -> new SourceQuote.Offer("记得的箱子", 4, new AcquisitionCost(3, 4), null),
                List.of());
        mine.offer(LOG, (request, context) -> new SourceQuote.Offer("采掘", 5, new AcquisitionCost(30, 4), null),
                List.of());
        ItemAcquisition engine = engine();
        GoalEstimate stick = engine.estimate(want(STICK, 4), PERMISSIONS);
        GoalEstimate log = engine.estimate(want(LOG, 4), PERMISSIONS);

        GoalEstimate both = engine.estimate(List.of(want(STICK, 4), want(LOG, 4)), PERMISSIONS, ItemAcquisition.Scope.ALL);

        assertEquals(Effort.READY, stick.effort());
        assertEquals(Effort.NEARBY, both.effort());
        assertEquals(2, both.items().size());
        assertEquals(stick.roughSeconds() + log.roughSeconds(), both.roughSeconds());
    }

    @Test
    void 几层都弄不到_说法长度有界() {
        // 床 ← 羊毛 ← 线 ← 蛛网……每层都弄不到：原因各讲一次，不一层套一层地抄。
        bedRecipe();
        craft.offer(WOOL, (request, context) -> new SourceQuote.Offer("自己做", 1, new AcquisitionCost(0, 5), null, "w"),
                List.of(want("minecraft:string", 4)));
        craft.offer("minecraft:string", (request, context) -> new SourceQuote.Offer("自己做", 9,
                new AcquisitionCost(0, 5), null, "s"), List.of(want("minecraft:cobweb", 1)));
        GoalEstimate estimate = engine().estimate(want(BED, 1), PERMISSIONS);
        assertEquals(Effort.BLOCKED, estimate.effort());
        assertTrue(estimate.how().length() < 2000, "说法应有界：" + estimate.how().length());
    }

    @Test
    void 原料链最深处是三百二十二格外的箱子_整件取最重一档_最远到箱子_秒数一路相加() {
        // 实机残留：how 链里写着三百多格外没走过的箱子，档位却是 ready——档位、秒数、最远都要取整条链最重的：
        // 知道在哪的箱子按 nearby 档给秒数，整件跟着变 nearby，不把深箱绕路藏在轻档位底下。
        swordRecipes();
        craft.offer(PLANKS, (request, context) -> new SourceQuote.Offer("自己做", 4, new AcquisitionCost(0, 5, 32),
                "在背包的合成格里做，不用工作台", "planks"), List.of(want("minecraft:bamboo_block", 1)));
        craft.offer("minecraft:bamboo_block", (request, context) -> new SourceQuote.Offer("自己做", 1,
                new AcquisitionCost(0, 6, 288), "在背包的合成格里做", "bblock"),
                List.of(want("minecraft:bamboo", 9)));
        chest.offer("minecraft:bamboo", (request, context) -> new SourceQuote.Offer("记得的箱子",
                SourceQuote.Offer.UNKNOWN_COUNT, new AcquisitionCost(322, 4),
                "这只箱子只是看见过，没开过，不确定里面有什么", "chest322"), List.of());

        GoalEstimate estimate = engine().estimate(want(SWORD, 1), PERMISSIONS);

        assertEquals(Effort.NEARBY, estimate.effort());
        assertEquals(322.0, estimate.farthestBlocks());
        assertTrue(estimate.uncertainQuantity(), "原料来自未知箱子，不能推演成成品到手");
        // 秒数相加：三百二十六格的箱子段折成约 77 秒，外层三段现做的动作秒各加上，取整到 5 秒。
        assertEquals(135, estimate.roughSeconds());
        assertTrue(estimate.how().contains("记得的箱子（322 格外）"), estimate.how());
    }

    @Test
    void 同一样原料在两处都缺_一次估算里只问一次价() {
        // 剑要木板和木棍，木棍也要木板：两处缺的都是两块木板，估过一次就记下，第二处直接用，不再问遍来源。
        craft.offer(SWORD, (request, context) -> new SourceQuote.Offer("自己做", 1, new AcquisitionCost(0, 6), null,
                "sword"), List.of(want(PLANKS, 2), want(STICK, 1)));
        craft.offer(STICK, (request, context) -> new SourceQuote.Offer("自己做", 4, new AcquisitionCost(0, 5), null,
                "stick"), List.of(want(PLANKS, 2)));
        chest.offer(PLANKS, (request, context) -> new SourceQuote.Offer("记得的箱子", 64, new AcquisitionCost(20, 2),
                null, "chest"), List.of());

        GoalEstimate estimate = engine().estimate(want(SWORD, 1), PERMISSIONS);

        assertEquals(Effort.NEARBY, estimate.effort());
        assertEquals(1, chest.asked.get(PLANKS));
        assertEquals(1, craft.asked.get(PLANKS));
    }

    @Test
    void 估过的原料搬到更深处会超层数时重估_照样说超层() {
        // 层数上限 4：剑 → 木板 → 原木 → 木头，原木在第三层估得出；剑 → 木棍 → 竹块 → 原木在第四层，
        // 再往下的木头就超层了。不能把浅处估过的原木搬过去冒充估得出，重估一遍照样说超层。
        craft.offer(SWORD, (request, context) -> new SourceQuote.Offer("自己做", 1, new AcquisitionCost(0, 6), null,
                "sword"), List.of(want(PLANKS, 1), want(STICK, 1)));
        craft.offer(PLANKS, (request, context) -> new SourceQuote.Offer("自己做", 4, new AcquisitionCost(0, 5), null,
                "planks"), List.of(want(LOG, 1)));
        craft.offer(STICK, (request, context) -> new SourceQuote.Offer("自己做", 4, new AcquisitionCost(0, 5), null,
                "stick"), List.of(want("minecraft:bamboo_block", 1)));
        craft.offer("minecraft:bamboo_block", (request, context) -> new SourceQuote.Offer("自己做", 1,
                new AcquisitionCost(0, 5), null, "bblock"), List.of(want(LOG, 1)));
        craft.offer(LOG, (request, context) -> new SourceQuote.Offer("自己做", 1, new AcquisitionCost(0, 5), null,
                "log"), List.of(want("minecraft:oak_wood", 1)));
        chest.offer("minecraft:oak_wood", (request, context) -> new SourceQuote.Offer("记得的箱子", 64,
                new AcquisitionCost(20, 2), null, "chest"), List.of());

        GoalEstimate estimate = engine(4).estimate(want(SWORD, 1), PERMISSIONS);

        assertEquals(Effort.UNKNOWN, estimate.effort());
        assertTrue(estimate.how().contains("原料链超过 4 层"), estimate.how());
    }

    @Test
    void 估过的原料搬到会转回来的地方时重估_照样说转圈() {
        // 铁块要一个铁锭（箱子里有几个），九个铁锭箱子不够、要拆铁块：先估铁块时铁锭估得出；
        // 再估九个铁锭时链上已经有铁锭，铁块往下又要铁锭，重估才会说转回了它自己，不能搬用先前估得出的铁块。
        String block = "minecraft:iron_block";
        String ingot = "minecraft:iron_ingot";
        craft.offer(SWORD, (request, context) -> new SourceQuote.Offer("自己做", 1, new AcquisitionCost(0, 6), null,
                "sword"), List.of(want(block, 1), want(ingot, 9)));
        craft.offer(block, (request, context) -> new SourceQuote.Offer("自己做", 1, new AcquisitionCost(0, 5), null,
                "block"), List.of(want(ingot, 1)));
        chest.offer(ingot, (request, context) -> request.count() > 5
                ? new SourceQuote.Unavailable("记得的箱子", "只有 5 个")
                : new SourceQuote.Offer("记得的箱子", 5, new AcquisitionCost(20, 2), null, "chest"), List.of());
        craft.offer(ingot, (request, context) -> new SourceQuote.Offer("自己做", 9, new AcquisitionCost(0, 5, 500),
                null, "ingot"), List.of(want(block, 1)));

        GoalEstimate estimate = engine().estimate(want(SWORD, 1), PERMISSIONS);

        assertEquals(Effort.UNKNOWN, estimate.effort());
        assertTrue(estimate.how().contains("原料链转回了它自己"), estimate.how());
    }

    @Test
    void 问满了价_余下的原料说没估完_不一直估下去() {
        // 一样东西缺很多样各不相同的原料，每样都要问遍四个来源，加起来超过上限：问到上限就停，没估到的那样如实说没估完。
        List<ItemRequest> parts = new ArrayList<>();
        for (int i = 0; i < AcquisitionEstimates.MAX_QUOTES / 4 + 10; i++) {
            String part = "maicraft_test:part_" + i;
            parts.add(want(part, 1));
            chest.offer(part, (request, context) -> new SourceQuote.Offer("记得的箱子", 1, new AcquisitionCost(20, 2),
                    null, "chest"), List.of());
        }
        craft.offer(SWORD, (request, context) -> new SourceQuote.Offer("自己做", 1, new AcquisitionCost(0, 6), null,
                "sword"), parts);

        GoalEstimate estimate = engine().estimate(want(SWORD, 1), PERMISSIONS);

        assertEquals(Effort.UNKNOWN, estimate.effort());
        assertTrue(estimate.how().contains(AcquisitionEstimates.OUT_OF_QUOTES), estimate.how());
        int asked = craft.asked.values().stream().mapToInt(Integer::intValue).sum()
                + mine.asked.values().stream().mapToInt(Integer::intValue).sum()
                + hunt.asked.values().stream().mapToInt(Integer::intValue).sum()
                + chest.asked.values().stream().mapToInt(Integer::intValue).sum();
        assertEquals(AcquisitionEstimates.MAX_QUOTES, asked);
    }

    @Test
    void 排做法时问原料价也扣额度_一次报价里问光了就说没估完() {
        // 做剑的候选做法很多，排先后时每条都要问一样不同原料的价，问的遍数比额度还多：问到额度用完就不再问遍来源，
        // 这次报价不作数，剑如实说没估完；后面的来源也不再问。
        AtomicReference<ItemAcquisition> engine = new AtomicReference<>();
        craft.offer(SWORD, (request, context) -> {
            for (int i = 0; i < AcquisitionEstimates.MAX_QUOTES + 20; i++) {
                engine.get().cheapestCost(want("maicraft_test:part_" + i, 1), PERMISSIONS, true);
            }
            return new SourceQuote.Offer("自己做", 1, new AcquisitionCost(0, 6), null, "sword");
        }, List.of());
        chest.offer(SWORD, (request, context) -> new SourceQuote.Offer("记得的箱子", 1, new AcquisitionCost(20, 2),
                null, "chest"), List.of());
        engine.set(engine());

        GoalEstimate estimate = engine.get().estimate(want(SWORD, 1), PERMISSIONS);

        assertEquals(Effort.UNKNOWN, estimate.effort());
        assertTrue(estimate.how().contains(AcquisitionEstimates.OUT_OF_QUOTES), estimate.how());
        long partsAsked = chest.asked.keySet().stream().filter(item -> item.startsWith("maicraft_test:part_")).count();
        assertEquals(AcquisitionEstimates.MAX_QUOTES - 1, partsAsked, "剑本身问一次，余下的额度全用在原料上");
        assertNull(chest.asked.get(SWORD), "额度用完后不再问别的来源");
    }

    @Test
    void 估算里同一样原料排做法时只问遍一次来源_估完就不再记着() {
        // 做剑排先后时两条做法都缺两块木板，问不出价时还要再问一遍是不是还没看完：一次估算里只问遍一次各来源。
        AtomicReference<ItemAcquisition> engine = new AtomicReference<>();
        craft.offer(SWORD, (request, context) -> {
            engine.get().cheapestCost(want(PLANKS, 2), PERMISSIONS, true);
            engine.get().cheapestCost(want(PLANKS, 2), PERMISSIONS, true);
            engine.get().priceStillLooking(want(PLANKS, 2), PERMISSIONS, true);
            return new SourceQuote.Offer("自己做", 1, new AcquisitionCost(0, 6), null, "sword");
        }, List.of());
        engine.set(engine());

        engine.get().estimate(want(SWORD, 1), PERMISSIONS);
        assertEquals(1, chest.asked.get(PLANKS));

        // 估完了：再问价是此刻的现场，照常问遍来源。
        engine.get().cheapestCost(want(PLANKS, 2), PERMISSIONS, true);
        assertEquals(2, chest.asked.get(PLANKS));
    }

    // 床在背包外的工作台上做：缺三块白色羊毛，木板身上有。
    private void bedRecipe() {
        craft.offer(BED, (request, context) -> new SourceQuote.Offer("自己做", 1, new AcquisitionCost(0, 6, 96),
                "附近没有工作台，会在身边放一个，做完挖下来收回背包", "bed"), List.of(want(WOOL, 3)));
    }

    /** 带推演账的备料清点：与执行侧备料同一份清点的替身写法（身上/推演里有几件、还缺几件）。 */
    @FunctionalInterface
    private interface QuadMissing {
        List<ItemRequest> missing(ItemRequest request, SourceQuote.Offer offer, EstimationState before);
    }

    /** 按物品答报价、答还缺哪几样原料的替身来源；没登记的物品一律给不了。动手只记次数。 */
    private static final class Stub implements ItemSource {
        private final String name;
        private final AcquireVia via;
        private final Map<String, BiFunction<ItemRequest, SourceContext, SourceQuote>> quotes = new HashMap<>();
        private final Map<String, List<ItemRequest>> missing = new HashMap<>();
        /** 每样东西被问了几次价：看同一次估算里有没有重问。 */
        final Map<String, Integer> asked = new HashMap<>();
        /** 登记了的挖掘耐久账：估算问这一段要用工具挖多少耐久时按它答。 */
        private BiFunction<ItemRequest, SourceContext, Optional<ToolWear>> digWear = (request, context) ->
                Optional.empty();
        /** 登记了的备料清点：估算问还缺哪几样原料时按它答（带推演账，与执行侧备料同一份清点）。 */
        private QuadMissing missingWithProjection = null;
        int begun;

        Stub(String name, AcquireVia via) {
            this.name = name;
            this.via = via;
        }

        void offer(String item, BiFunction<ItemRequest, SourceContext, SourceQuote> quote, List<ItemRequest> ingredients) {
            quotes.put(item, quote);
            missing.put(item, ingredients);
        }

        void digWear(BiFunction<ItemRequest, SourceContext, Optional<ToolWear>> wear) {
            this.digWear = wear;
        }

        void missing(QuadMissing missing) {
            this.missingWithProjection = missing;
        }

        @Override public Optional<ToolWear> estimatedDigging(ItemRequest request, SourceQuote.Offer offer,
                SourceContext context) {
            return digWear.apply(request, context);
        }

        @Override public List<ItemRequest> missingIngredients(ItemRequest request, SourceQuote.Offer offer,
                SourceContext context, EstimationState before) {
            return missingWithProjection == null
                    ? ItemSource.super.missingIngredients(request, offer, context, before)
                    : missingWithProjection.missing(request, offer, before);
        }

        @Override public String describe() {
            return name;
        }

        @Override public AcquireVia via() {
            return via;
        }

        @Override public SourceQuote quote(ItemRequest request, SourceContext context) {
            asked.merge(request.wanted().specifier(), 1, Integer::sum);
            var quote = quotes.get(request.wanted().specifier());
            return quote == null ? new SourceQuote.Unavailable(name, "没有" + request.wanted().specifier())
                    : quote.apply(request, context);
        }

        @Override public List<ItemRequest> missingIngredients(ItemRequest request, SourceQuote.Offer offer,
                SourceContext context) {
            return missing.getOrDefault(request.wanted().specifier(), List.of());
        }

        @Override public Optional<Action> begin(ItemRequest request, SourceQuote.Offer offer, SourceContext context) {
            begun++;
            return Optional.empty();
        }
    }

    @Test
    void 只有部分床能拿到时不能推演成已经拿够_风险不折进秒数() {
        chest.offer(BED, (request, context) -> new SourceQuote.Offer("记得的箱子", 1,
                new AcquisitionCost(46, 4).withRisk(86), null), List.of());
        var estimate = engine().estimate(want(BED, 2), PERMISSIONS);
        assertEquals(20, estimate.roughSeconds());
        assertEquals(46.0, estimate.farthestBlocks());
        assertTrue(estimate.uncertainQuantity());
        assertTrue(estimate.how().contains("还差 1 件"));
    }

    @Test
    void 多步估算从上一处拿到的位置起算_并带上估算耗时() {
        WorldPosition box = new WorldPosition(10, 64, 0, null);
        chest.offer("maicraft_test:a", (request, context) -> new SourceQuote.Offer("记得的箱子", 1,
                new AcquisitionCost(10, 2), null).at(box), List.of());

        GoalEstimate first = engine().estimate(want("maicraft_test:a", 1), PERMISSIONS);

        assertEquals(box, first.ending().at());
        assertEquals(0, first.ending().withinBlocks());
        assertTrue(first.ending().ticks() > 0, "估算要把这一步花多少刻带进推演");
        EstimationState afterFirst = EstimationState.empty().advance(first.ending());

        AtomicReference<WorldPosition> seenAt = new AtomicReference<>();
        chest.offer("maicraft_test:b", (request, context) -> {
            seenAt.set(context.characterAt());
            return new SourceQuote.Offer("记得的箱子", 1,
                    new AcquisitionCost(Math.abs(30 - context.characterAt().x()), 2), null)
                    .at(new WorldPosition(30, 64, 0, null));
        }, List.of());

        GoalEstimate second = engine().estimate(List.of(want("maicraft_test:b", 1)), PERMISSIONS,
                ItemAcquisition.Scope.ALL, afterFirst);

        assertEquals(box, seenAt.get(), "第二步从第一步拿完的位置问价");
        assertEquals(20.0, second.farthestBlocks(), "只算从上一处到下一处的路");
        assertEquals(30, second.ending().at().x());
    }

    @Test
    void 来源不报位置时保留已经扩大的范围_不传送回原点() {
        chest.offer("maicraft_test:a", (request, context) -> new SourceQuote.Offer("记得的箱子", 1,
                new AcquisitionCost(10, 2), null), List.of());
        GoalEstimate first = engine().estimate(want("maicraft_test:a", 1), PERMISSIONS);
        assertEquals(new WorldPosition(0, 64, 0, null), first.ending().at());
        assertEquals(10.0, first.ending().withinBlocks());
        EstimationState afterFirst = EstimationState.empty().advance(first.ending());

        AtomicReference<WorldPosition> seenAt = new AtomicReference<>();
        chest.offer("maicraft_test:b", (request, context) -> {
            seenAt.set(context.characterAt());
            return new SourceQuote.Offer("记得的箱子", 1, new AcquisitionCost(5, 2), null);
        }, List.of());

        GoalEstimate second = engine().estimate(List.of(want("maicraft_test:b", 1)), PERMISSIONS,
                ItemAcquisition.Scope.ALL, afterFirst);

        assertEquals(new WorldPosition(0, 64, 0, null), seenAt.get());
        assertEquals(15.0, second.farthestBlocks(), "原来的范围加上这一步再走的最远距离");
        assertEquals(15.0, second.ending().withinBlocks(), "终点仍是一个范围，不冒充确切位置");
    }

    @Test
    void 估算把外层能不能装炉先走交给来源_内部估算不装炉先走() {
        AtomicReference<Boolean> seen = new AtomicReference<>();
        chest.offer("maicraft_test:a", (request, context) -> {
            seen.set(context.leavesLongCooking());
            return new SourceQuote.Offer("记得的箱子", 1, new AcquisitionCost(5, 2), null);
        }, List.of());
        ItemAcquisition engine = engine();

        engine.estimate(List.of(want("maicraft_test:a", 1)), PERMISSIONS,
                new ItemAcquisition.Scope(Set.of(), null, null, true), EstimationState.empty());
        assertEquals(Boolean.TRUE, seen.get(), "obtain 允许装炉先走，来源估算时看得到");

        engine.estimate(want("maicraft_test:a", 1), PERMISSIONS);
        assertEquals(Boolean.FALSE, seen.get(), "内部估算默认不装炉先走");
    }

    @Test
    void 同一来源交来多处候选时_估算能按两处凑够件数() {
        chest.offer("maicraft_test:a", (request, context) -> new SourceQuote.Offers(List.of(
                new SourceQuote.Offer("记得的箱子", 3, new AcquisitionCost(10, 2), null, "box-1"),
                new SourceQuote.Offer("记得的箱子", 3, new AcquisitionCost(12, 2), null, "box-2"))), List.of());

        GoalEstimate estimate = engine().estimate(want("maicraft_test:a", 5), PERMISSIONS);

        assertEquals(Effort.NEARBY, estimate.effort());
        assertTrue(estimate.how().contains("另外"), "两处箱子各算一段凑够要的件数：" + estimate.how());
        assertFalse(estimate.uncertainQuantity(), "两处共 6 件明确够 5 件");
    }

    @Test
    void 分两箱取货按上一只箱子到下一只的路算() {
        // 两处离起点一样远，但沿同一条路过去只需多走十格，走反方向却要多走九十格。
        for (int end : List.of(50, -50)) {
            chest.offer(LOG, (request, context) -> new SourceQuote.Offers(List.of(
                    new SourceQuote.Offer("仓库", 1, new AcquisitionCost(40, 0), null, "一")
                            .at(WorldPosition.here(40, 64, 0)),
                    new SourceQuote.Offer("仓库", 1, new AcquisitionCost(50, 0), null, "二")
                            .at(WorldPosition.here(end, 64, 0)))), List.of());
            var estimate = engine().estimate(want(LOG, 2), PERMISSIONS);
            assertEquals(GoalEstimate.roughSeconds((40 + Math.abs(end - 40)) / GoalEstimate.BLOCKS_PER_SECOND),
                    estimate.roughSeconds());
            assertEquals(50.0, estimate.farthestBlocks());
        }
    }

    @Test
    void 单子里第一样拿不够时不能按已经取足去估第二样() {
        chest.offer(LOG, (request, context) -> new SourceQuote.Offer("仓库", SourceQuote.Offer.UNKNOWN_COUNT,
                new AcquisitionCost(5, 1), null), List.of());
        AtomicReference<EstimationState> observed = new AtomicReference<>();
        chest.offer(BED, (request, context) -> {
            observed.set(context.projection());
            return new SourceQuote.Offer("仓库", 1, new AcquisitionCost(5, 1), null);
        }, List.of());
        engine().estimate(List.of(want(LOG, 3), want(BED, 1)), PERMISSIONS, ItemAcquisition.Scope.ALL);
        assertEquals(0L, observed.get().extra(LOG), "未开箱的木料不能先拿来做床");
    }

    // 箱子样例（数字取自决策算法的构造值）：要 10 件，采掘确定能给 9 件（240 刻），没开过的箱子开箱 60 刻
    // 补剩下的；扑空后从箱子绕去采掘要 480 刻。采掘那条按出发点到箱子的位移加长，扑空后从箱子起算才变 480 刻。
    private static final String ORE = "maicraft_test:ore";

    private void chestSample() {
        WorldPosition box = new WorldPosition(10, 64, 0, null);
        chest.offer(ORE, (request, context) -> new SourceQuote.Offer("记得的箱子", SourceQuote.Offer.UNKNOWN_COUNT,
                new AcquisitionCost(0, 0, 0, 60), "这只箱子只是看见过，没开过，不确定里面有什么", "box").at(box),
                List.of());
        mine.offer(ORE, (request, context) -> new SourceQuote.Offer("采掘", 9,
                new AcquisitionCost(0, 0, 0, context.characterAt().x() >= 10 ? 480 : 240), null, "vein"), List.of());
    }

    @Test
    void 选中没开过的箱子时_扑空后的下一条路从箱子位置起算_说法带临界条件与预测区间() {
        chestSample();
        GoalEstimate estimate = engine().estimate(want(ORE, 10), PERMISSIONS);

        assertEquals(Effort.READY, estimate.effort());
        assertTrue(estimate.uncertainQuantity(), "没开过的箱子不能当成已经凑够");
        assertTrue(estimate.how().contains("扑空后接着走下一条：采掘，约 25 秒"), estimate.how());
        assertTrue(estimate.how().contains("最要紧的是记得的箱子，够不够要打开才知道"), estimate.how());
        // 临界条件：直取 240 刻比先试命中（采掘 240 加开箱 60 共 300 刻）还快，条件落在区间外就直接说哪条划算。
        assertTrue(estimate.how().contains("无论命中率多少都是直取更划算（直取要 240 刻）"), estimate.how());
        assertTrue(estimate.forecast().upperTicks() > 0, "估算内部带上预测区间");
        assertEquals(347, estimate.forecast().lowerTicks(), "下界是选中这条路的花费（采掘 240 加开箱一段 107）");
        assertEquals(827, estimate.forecast().upperTicks(), "上界是加上最坏的已知恢复花费（347 加 480）");
        // 同一样东西在不同的推演账（从原点、从箱子）下各问一轮价：记忆化不能把旧推演账下的报价搬过来用。
        assertEquals(2, chest.asked.get(ORE));
        assertEquals(2, mine.asked.get(ORE));
        assertEquals(0, craft.begun + mine.begun + hunt.begun + chest.begun, "估算不动手");
    }

    @Test
    void 扑空后的下一条路要出门找时_预测区间上界留空_说法写明扑空后要出门找() {
        WorldPosition box = new WorldPosition(10, 64, 0, null);
        chest.offer(ORE, (request, context) -> new SourceQuote.Offer("记得的箱子", SourceQuote.Offer.UNKNOWN_COUNT,
                new AcquisitionCost(0, 0, 0, 60), "没开过", "box").at(box), List.of());
        hunt.offer(ORE, (request, context) -> new SourceQuote.Offer("狩猎", 9,
                new AcquisitionCost(128, 7), "附近没有，出去找", "hunt").outToSearch(), List.of());

        GoalEstimate estimate = engine().estimate(want(ORE, 10), PERMISSIONS);

        assertTrue(estimate.how().contains("扑空后要出门找"), estimate.how());
        assertTrue(estimate.forecast().lowerTicks() > 0, "下界仍是选中这条路的花费");
        assertNull(estimate.forecast().upperTicks(), "恢复要出门找，耗时会走到哪说不准，上界留空");
    }

    @Test
    void 扑空后没有别的路时_说法照实写() {
        chest.offer(ORE, (request, context) -> new SourceQuote.Offer("记得的箱子", SourceQuote.Offer.UNKNOWN_COUNT,
                new AcquisitionCost(0, 0, 0, 60), "没开过", "box"), List.of());

        GoalEstimate estimate = engine().estimate(want(ORE, 10), PERMISSIONS);

        assertEquals(Effort.READY, estimate.effort());
        assertTrue(estimate.how().contains("扑空后没有别的路"), estimate.how());
        assertNull(estimate.forecast().upperTicks(), "没有恢复路线，上界留空");
    }

    @Test
    void 手上的镐撑不住这一趟时_估算加上再做一把_磨掉的耐久记进推演账() {
        String PICK = "minecraft:iron_pickaxe";
        mine.offer(ORE, (request, context) -> new SourceQuote.Offer("采掘", request.count(),
                new AcquisitionCost(0, request.count()), null)
                .digging(new SourceQuote.Digging(request.count(), "minecraft:stone")), List.of());
        // 替身的耐久账：身上那件剩 20 点（真身），新做一把 45 点；推演账里磨掉的与现做的换算出剩余再算。
        mine.digWear((request, context) -> {
            int blocks = request.count();
            int worn = context.projection().toolWear(PICK);
            int made = context.projection().toolsMade(PICK);
            int usesLeft = Math.max(0, 20 - worn + made * 45);
            int toMake = (int) ToolMaking.toolsNeeded(blocks, usesLeft, 45);
            return Optional.of(new ToolWear(PICK, blocks, toMake));
        });
        ItemAcquisition engine = engine();

        // 第一步挖 40 格、手上只剩 20 点：加上再做一把（120 刻 ≈ 6 秒），磨掉 40 记进推演账。
        GoalEstimate first = engine.estimate(want(ORE, 40), PERMISSIONS);
        assertTrue(first.how().contains(PICK + " 的耐久不够挖这一趟，会再做 1 把"), first.how());
        EstimationState afterFirst = EstimationState.empty()
                .applyChanges(first, (a, b) -> a.equals(b)).advance(first.ending());
        assertEquals(40, afterFirst.toolWear(PICK), "这一段磨掉 40 点记进推演账");
        assertEquals(1, afterFirst.toolsMade(PICK), "现做的一把也记进推演账");
        // 换算剩余与改前的剩余记账同一个数：真身 20 − 磨损 40 + 现做一把 45 = 25。
        assertEquals(25, Math.max(0, 20 - afterFirst.toolWear(PICK) + afterFirst.toolsMade(PICK) * 45),
                "新做的一把挖完补挖的 20 格还剩 25 点");

        // 第二步还要挖 30 格，换算出的 25 点撑不住：这一步的估算也加上再做一把（接力链读数与改前一致）。
        GoalEstimate second = engine.estimate(List.of(want(ORE, 30)), PERMISSIONS, ItemAcquisition.Scope.ALL,
                afterFirst);
        assertTrue(second.how().contains("会再做 1 把"), second.how());

        // 整单逐样接力两样：合并后的磨损与现做把数是两份之和，换算出的最终剩余与逐段递推同一个数。
        GoalEstimate whole = engine.estimate(List.of(want(ORE, 40), want(ORE, 30)), PERMISSIONS,
                ItemAcquisition.Scope.ALL);
        assertEquals(70, whole.toolWear().get(PICK), "磨损是各份相加");
        assertEquals(2, whole.toolsMade().get(PICK));

        // 耐久够时不加：真身 20 点挖 10 格，空推演账下够用。
        GoalEstimate enough = engine.estimate(List.of(want(ORE, 10)), PERMISSIONS, ItemAcquisition.Scope.ALL,
                EstimationState.empty());
        assertFalse(enough.how().contains("再做"), enough.how());
    }

    @Test
    void 几处凑够件数时磨损是几段之和_不漏前面几段磨掉的() {
        String PICK = "minecraft:iron_pickaxe";
        // 一处只给 3 件、要 5 件，两处各挖各的（段间不接力）：每段磨掉的耐久就是分到这一段的格数。
        chest.offer(ORE, (request, context) -> new SourceQuote.Offers(List.of(
                new SourceQuote.Offer("记得的箱子", 3, new AcquisitionCost(10, 2), null, "box-1")
                        .digging(new SourceQuote.Digging(request.count(), "minecraft:stone")),
                new SourceQuote.Offer("记得的箱子", 3, new AcquisitionCost(12, 2), null, "box-2")
                        .digging(new SourceQuote.Digging(request.count(), "minecraft:stone")))), List.of());
        chest.digWear((request, context) ->
                Optional.of(new ToolWear(PICK, request.count(), 0)));

        GoalEstimate estimate = engine().estimate(want(ORE, 5), PERMISSIONS);

        assertTrue(estimate.how().contains("另外"), "两处各算一段凑够要的件数：" + estimate.how());
        assertEquals(5, estimate.toolWear().get(PICK), "两段磨损相加（第一处 3 加第二处 2），不是只算最后一段");
    }

    @Test
    void 恢复路线把问价上限问满时_整件说没估完_不卡住不抛异常() {
        AtomicReference<ItemAcquisition> engine = new AtomicReference<>();
        WorldPosition box = new WorldPosition(10, 64, 0, null);
        chest.offer(ORE, (request, context) -> new SourceQuote.Offer("记得的箱子", SourceQuote.Offer.UNKNOWN_COUNT,
                new AcquisitionCost(0, 0, 0, 60), "没开过", "box").at(box), List.of());
        // 恢复那一轮（从箱子起算）里，采掘报价排做法时把剩余额度问光：整件如实说没估完。
        mine.offer(ORE, (request, context) -> {
            if (context.characterAt().x() >= 10) {
                for (int i = 0; i < AcquisitionEstimates.MAX_QUOTES + 20; i++) {
                    engine.get().cheapestCost(want("maicraft_test:part_" + i, 1), PERMISSIONS, true);
                }
            }
            return new SourceQuote.Offer("采掘", 9, new AcquisitionCost(0, 0, 0,
                    context.characterAt().x() >= 10 ? 480 : 240), null, "vein");
        }, List.of());
        engine.set(engine());

        GoalEstimate estimate = engine.get().estimate(want(ORE, 10), PERMISSIONS);

        assertEquals(Effort.UNKNOWN, estimate.effort());
        assertTrue(estimate.how().contains(AcquisitionEstimates.OUT_OF_QUOTES), estimate.how());
    }

    @Test
    void 前面步骤现做会用掉的东西_估算按扣过的算_不够就要求再去弄() {
        // 备料清点与执行侧是同一份判断（RecipeShortfall 的 stillMissing 与 ingredients 都按身上加推演净变化数）：
        // 留给别的用途的件数在 ordered 目标里两边都算可用（先用不留的、不够才动预留的），这里不另设一道预留关。
        // 核对的是推演的扣账：前面步骤现做会用的，估算不能当成第二步还现成可用。
        craft.offer(SWORD, (request, context) -> new SourceQuote.Offer("自己做", 1,
                new AcquisitionCost(0, 6), null, "sword"), List.of());
        craft.missing((request, offer, before) -> {
            int have = (int) Math.max(0, before.extra(PLANKS));
            return have >= 2 ? List.of() : List.of(want(PLANKS, 2 - have));
        });
        chest.offer(PLANKS, (request, context) -> new SourceQuote.Offer("记得的箱子", 2,
                new AcquisitionCost(5, 2), null, "chest"), List.of());
        ItemAcquisition engine = engine();

        // 步骤一拿到 2 块木板，步骤二做木剑正好用掉：不再缺料，不要求再去弄。
        GoalEstimate covered = engine.estimate(List.of(want(PLANKS, 2), want(SWORD, 1)), PERMISSIONS,
                ItemAcquisition.Scope.ALL);
        GoalEstimate sword = covered.items().getLast();
        assertFalse(sword.how().contains("缺"), sword.how());

        // 步骤一只拿到 1 块、步骤二要用 2 块：估算如实要求再去弄剩下的。
        chest.offer(PLANKS, (request, context) -> new SourceQuote.Offer("记得的箱子", 1,
                new AcquisitionCost(5, 2), null, "chest"), List.of());
        GoalEstimate shortOfOne = engine.estimate(List.of(want(PLANKS, 1), want(SWORD, 1)), PERMISSIONS,
                ItemAcquisition.Scope.ALL);
        assertTrue(shortOfOne.items().getLast().how().contains("缺 minecraft:oak_planks ×1"),
                shortOfOne.items().getLast().how());
    }

    @Test
    void 临界条件_直取二百四十命中六十落空五百四十_给出六十二点五的条件() {
        // 决策算法的构造值：(540 − 240) / (540 − 60) = 62.5%，分母与分子都不落零，给百分比条件。
        String note = AcquisitionEstimates.breakEvenNote(240, 60, 540);
        assertTrue(note.contains("命中率高于 62.5% 才值得先试"), note);
        assertTrue(note.contains("直取要 240 刻，先试命中要 60 刻，落空再恢复要 540 刻"), note);
    }

    @Test
    void 临界条件_恢复不花时间时分母为零_直接比两条的刻数() {
        // F 与 H 相等（扑空再恢复不比命中多花）：谁快说谁，不给百分比。
        assertTrue(AcquisitionEstimates.breakEvenNote(240, 540, 540)
                .contains("无论命中率多少都是直取更划算（直取要 240 刻）"));
        assertTrue(AcquisitionEstimates.breakEvenNote(540, 240, 240)
                .contains("无论命中率多少都先试更划算（直取要 540 刻）"));
    }

    @Test
    void 临界条件_条件落在区间外时直接说哪条划算() {
        // 先试命中那条路本身就比直取快（H < D）：无论命中率多少都先试。
        assertTrue(AcquisitionEstimates.breakEvenNote(600, 60, 540)
                .contains("无论命中率多少都先试更划算（直取要 600 刻）"));
        // 先试命中那条路比直取还慢得够多（H − D ≥ 落空多花的）：无论命中率多少都直取。
        assertTrue(AcquisitionEstimates.breakEvenNote(240, 300, 320)
                .contains("无论命中率多少都是直取更划算（直取要 240 刻）"));
    }

    @Test
    void 没把握的来源接连两只_恢复只讲一层_说明有界且同一句话不重复() {
        // 两只都没开过的箱子：首选第一只，扑空后的下一条路是第二只；第二只自己又是没把握的，
        // 不再往下讲第三层（到现场打开再说），说明里扑空与最要紧的话各只出现一次。
        WorldPosition first = new WorldPosition(10, 64, 0, null);
        WorldPosition second = new WorldPosition(20, 64, 0, null);
        chest.offer(ORE, (request, context) -> context.characterAt().x() >= 10
                ? new SourceQuote.Offer("记得的箱子", SourceQuote.Offer.UNKNOWN_COUNT,
                        new AcquisitionCost(0, 0, 0, 60), "没开过", "box-b").at(second)
                : new SourceQuote.Offer("记得的箱子", SourceQuote.Offer.UNKNOWN_COUNT,
                        new AcquisitionCost(0, 0, 0, 60), "没开过", "box-a").at(first), List.of());

        GoalEstimate estimate = engine().estimate(want(ORE, 10), PERMISSIONS);

        assertEquals(Effort.READY, estimate.effort());
        // 恢复轮真的走到了第二只箱子（不是被祖先排除拦成"没有别的路"），又在它身上止于一层截断：
        assertTrue(estimate.how().contains("扑空后接着走下一条：记得的箱子"), estimate.how());
        assertEquals(1, countOf(estimate.how(), "扑空后"), estimate.how());
        assertEquals(1, countOf(estimate.how(), "最要紧的是"), estimate.how());
        assertTrue(estimate.how().length() < 600, "说明应有界：" + estimate.how());
        assertEquals(0, craft.begun + mine.begun + hunt.begun + chest.begun, "估算不动手");
    }

    /** 一段话里某句出现几次。 */
    private static int countOf(String text, String piece) {
        int count = 0;
        for (int index = text.indexOf(piece); index >= 0; index = text.indexOf(piece, index + 1)) count++;
        return count;
    }
}
