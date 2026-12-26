// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.engine;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.acquire.engine.AlongTheWayMining.Batch;
import org.maiwithu.maicraft.behavior.acquire.engine.AlongTheWayMining.Budget;
import org.maiwithu.maicraft.behavior.acquire.engine.AlongTheWayMining.Choice;
import org.maiwithu.maicraft.behavior.acquire.engine.AlongTheWayMining.Gap;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 顺路采集的取舍判断：时间都是构造值（沿用「一次取足与顺路采矿」示例的数量级：以后补齐共 386 刻、
 * 顺手采整段约 229 刻）。出行刻按直线折刻再乘保守放大（直线是下界，按翻倍留出绕行）；
 * 多付的绕行按绕行整段减去本来要走的直取那段算，只验采不采、采哪几处与账上的刻数，
 * 不验游戏里的真实耗时。
 */
class AlongTheWayMiningTest {

    private static final WorldPosition HERE = WorldPosition.here(0, 64, 0);
    /** 下一站：离脚下 14 格（直取折 130 刻的量级）。 */
    private static final WorldPosition NEXT_STOP = WorldPosition.here(14, 64, 0);
    /** 宽裕的预算：主线还要 10000 刻，累计上限取 10%＝1000 刻与封顶 600 刻的小者 600 刻。 */
    private static final Budget ROOMY = new Budget(10000L, 0);

    private static Gap gap(String item, int missing, long laterCostTicks) {
        return new Gap(item, item, missing, laterCostTicks);
    }

    private static Batch batch(String describe, int x, int mineTicks, int switchTicks, int missingNow,
            int slots, int durability) {
        return new Batch(describe, WorldPosition.here(x, 64, 0), mineTicks, switchTicks,
                Map.of("minecraft:raw_iron", missingNow), slots, durability);
    }

    /** 示例第一幕：路过的一片铁矿（脚下 4 格）。去回合计 14 格折 130 刻（各段距离累计后舍入一次），加挖 84 刻、换手 15 刻＝整段 229 刻；直取下一站 130 刻，净增 99 刻。 */
    private static List<Batch> ironVein() {
        return List.of(batch("铁矿", 4, 84, 15, 3, 2, 3));
    }

    @Test
    void 以后补齐要386刻_经矿整段229刻_净增99刻_采() {
        Choice choice = AlongTheWayMining.choose(HERE, NEXT_STOP,
                List.of(gap("minecraft:raw_iron", 3, 386)), ironVein(), 9, 100, ROOMY);

        assertEquals(1, choice.taken().size(), choice.reason());
        assertEquals("铁矿", choice.taken().getFirst().describe());
        assertEquals(229, AlongTheWayMining.wholeTicks(HERE, NEXT_STOP, choice.taken()),
                "绕行整段（含本来要走的直取 130 刻）按构造值是 229 刻");
        assertEquals(99, choice.addedTicks(), "多付的绕行＝整段 229 减直取 130");
    }

    @Test
    void 以后补齐只要150刻_净省51刻_采() {
        // 净增 99 刻比以后专门补齐的 150 刻便宜，翻转到采的那一边。
        Choice choice = AlongTheWayMining.choose(HERE, NEXT_STOP,
                List.of(gap("minecraft:raw_iron", 3, 150)), ironVein(), 9, 100, ROOMY);

        assertEquals(1, choice.taken().size(), choice.reason());
        assertEquals(99, choice.addedTicks(), choice.reason());
    }

    @Test
    void 以后补齐只要99刻_打平不采() {
        Choice choice = AlongTheWayMining.choose(HERE, NEXT_STOP,
                List.of(gap("minecraft:raw_iron", 3, 99)), ironVein(), 9, 100, ROOMY);

        assertTrue(choice.taken().isEmpty(), choice.reason());
    }

    @Test
    void 累计已用501刻仍可采_502刻封顶不采() {
        // 封顶 600 刻：已用 501 加净增 99 刻正好压线，502 刻就超了。
        Choice atCap = AlongTheWayMining.choose(HERE, NEXT_STOP,
                List.of(gap("minecraft:raw_iron", 3, 150)), ironVein(), 9, 100, new Budget(10000L, 501));
        assertEquals(1, atCap.taken().size(), atCap.reason());

        Choice overCap = AlongTheWayMining.choose(HERE, NEXT_STOP,
                List.of(gap("minecraft:raw_iron", 3, 150)), ironVein(), 9, 100, new Budget(10000L, 502));
        assertTrue(overCap.taken().isEmpty(), overCap.reason());
    }

    @Test
    void 出口绕远_绕行比以后补齐还贵_不采() {
        // 同一片铁矿挪到 10 格：去 93 刻、回下一站 37 刻、挖 129 刻、换手 15 刻＝整段 274 刻，
        // 净增 144 刻，与以后专门补齐的 144 刻打平：打平不采，继续走主线。
        List<Batch> even = List.of(batch("铁矿", 10, 129, 15, 3, 2, 3));
        Choice tie = AlongTheWayMining.choose(HERE, NEXT_STOP,
                List.of(gap("minecraft:raw_iron", 3, 144)), even, 9, 100, ROOMY);
        assertTrue(tie.taken().isEmpty(), tie.reason());

        // 再远一点就亏了：12 格处净增 145 刻，比以后的 144 刻贵。
        List<Batch> worse = List.of(batch("铁矿", 12, 129, 15, 3, 2, 3));
        Choice losing = AlongTheWayMining.choose(HERE, NEXT_STOP,
                List.of(gap("minecraft:raw_iron", 3, 144)), worse, 9, 100, ROOMY);
        assertTrue(losing.taken().isEmpty(), losing.reason());
    }

    @Test
    void 只剩一个空位_采完装不下_不采() {
        Choice choice = AlongTheWayMining.choose(HERE, NEXT_STOP,
                List.of(gap("minecraft:raw_iron", 3, 386)), ironVein(), 1, 100, ROOMY);

        assertTrue(choice.taken().isEmpty(), choice.reason());
    }

    @Test
    void 扣掉主任务要用的耐久不够挖_不采() {
        Choice choice = AlongTheWayMining.choose(HERE, NEXT_STOP,
                List.of(gap("minecraft:raw_iron", 3, 386)), ironVein(), 9, 2, ROOMY);

        assertTrue(choice.taken().isEmpty(), choice.reason());
    }

    @Test
    void 工具还剩多少耐久说不准_不采() {
        Choice choice = AlongTheWayMining.choose(HERE, NEXT_STOP,
                List.of(gap("minecraft:raw_iron", 3, 386)), ironVein(), 9, null, ROOMY);

        assertTrue(choice.taken().isEmpty(), choice.reason());
    }

    @Test
    void 主线还要多久估不出来_不采() {
        Choice choice = AlongTheWayMining.choose(HERE, NEXT_STOP,
                List.of(gap("minecraft:raw_iron", 3, 386)), ironVein(), 9, 100, new Budget(null, 0));

        assertTrue(choice.taken().isEmpty(), choice.reason());
    }

    @Test
    void 以后怎么补不知道_替代方案要出门找_不采() {
        Choice choice = AlongTheWayMining.choose(HERE, NEXT_STOP,
                List.of(new Gap("minecraft:raw_iron", "粗铁", 3, null)), ironVein(), 9, 100, ROOMY);

        assertTrue(choice.taken().isEmpty(), choice.reason());
    }

    @Test
    void 候选超过12处_如实说没估完_不采() {
        List<Batch> many = new ArrayList<>();
        for (int i = 0; i < AlongTheWayMining.MAX_CANDIDATES + 1; i++) {
            many.add(batch("铁矿" + i, i + 1, 10, 0, 3, 1, 1));
        }
        Choice choice = AlongTheWayMining.choose(HERE, NEXT_STOP,
                List.of(gap("minecraft:raw_iron", 3, 386)), many, 9, 100, ROOMY);

        assertTrue(choice.taken().isEmpty(), choice.reason());
        assertTrue(choice.reason().contains("没估完"), choice.reason());
    }

    @Test
    void 不减少缺口的候选跳过_余料不加分() {
        // 一片只掉煤的矿（缺口里没有煤）：不给这趟加分，账上只认补上整份缺口的 386 刻。
        Batch coal = new Batch("煤矿", WorldPosition.here(5, 64, 0), 20, 0,
                Map.of("minecraft:coal", 5), 1, 1);
        Choice choice = AlongTheWayMining.choose(HERE, NEXT_STOP,
                List.of(gap("minecraft:raw_iron", 3, 386)), List.of(coal), 9, 100, ROOMY);

        assertTrue(choice.taken().isEmpty(), choice.reason());
    }

    @Test
    void 同样补得上_采得近够用的那处_不为多余的产出多绕() {
        // 近处 5 格：去 47 刻、回 84 刻、挖 50 刻＝整段 181 刻、净增 51 刻；远处的富矿 10 格：
        // 去 93 刻、回 37 刻、挖 60 刻＝整段 190 刻、净增 60 刻。两处都补得上整份缺口，
        // 多出来的产出不加分，采得近的省得多。
        Batch near = batch("近处的铁矿", 5, 50, 0, 3, 1, 3);
        Batch far = batch("远处的富矿", 10, 60, 0, 10, 1, 3);
        Choice choice = AlongTheWayMining.choose(HERE, NEXT_STOP,
                List.of(gap("minecraft:raw_iron", 3, 386)), List.of(near, far), 9, 100, ROOMY);

        assertEquals(1, choice.taken().size(), choice.reason());
        assertEquals("近处的铁矿", choice.taken().getFirst().describe(), choice.reason());
    }

    @Test
    void 铁和煤一起要_分开各绕一趟都不划算_一趟合拿才采() {
        // 两处矿都在下一站的更后面（下一站在 14 格外）：铁在 20 格、煤在 24 格，各带挖 15 刻、换手 5 刻。
        // 分开各绕一趟：铁整段 262 刻、净增 132 刻，比以后补的 130 刻贵；煤整段 336 刻、净增 206 刻，
        // 比以后补的 200 刻贵——都不采。挨着一趟合拿：走 186 + 37 + 93 刻加挖与换手 40 刻＝整段 356 刻、
        // 净增 226 刻，省下 130 + 200 = 330 刻——联算才看得见。刻数全是构造值。
        Gap iron = gap("minecraft:raw_iron", 3, 130);
        Gap coal = gap("minecraft:coal", 2, 200);
        Batch ironVein = new Batch("铁矿", WorldPosition.here(20, 64, 0), 15, 5,
                Map.of("minecraft:raw_iron", 3), 1, 3);
        Batch coalVein = new Batch("煤矿", WorldPosition.here(24, 64, 0), 15, 5,
                Map.of("minecraft:coal", 2), 1, 2);

        Choice each = AlongTheWayMining.choose(HERE, NEXT_STOP, List.of(iron), List.of(ironVein), 9, 100, ROOMY);
        assertTrue(each.taken().isEmpty(), "只补铁这一样：净增 132 刻比以后补的 130 刻贵，" + each.reason());
        Choice together = AlongTheWayMining.choose(HERE, NEXT_STOP, List.of(iron, coal),
                List.of(ironVein, coalVein), 9, 100, ROOMY);

        assertEquals(2, together.taken().size(), together.reason());
        assertEquals(226, together.addedTicks(), together.reason());
    }

    @Test
    void 单次净增加超过240刻_不采() {
        // 净增 245 刻（直取抵掉走路后剩挖 230 刻、换手 15 刻）：虽比以后补齐的 386 刻省，但超出试验上限。
        // 预算这边还有大把余量（累计上限 600 刻、已用 0）：这条钉住单次净增的上限先于预算比较起作用——
        // 增量超过上限的采法直接出局，轮不到与预算比较。
        List<Batch> heavy = List.of(batch("铁矿", 4, 230, 15, 3, 2, 3));
        Choice choice = AlongTheWayMining.choose(HERE, NEXT_STOP,
                List.of(gap("minecraft:raw_iron", 3, 386)), heavy, 9, 100, ROOMY);

        assertTrue(choice.taken().isEmpty(), choice.reason());
    }

    @Test
    void 两处矿按就近顺序算账_不按给出的先后顺序走() {
        // 铁矿在 4 格、煤矿在 10 格，下一站在 14 格，给判断时煤排在前。按给出的顺序先煤后铁
        // 要走 10+6+10=26 格、折 242 刻；按就近顺序先铁后煤只要 4+6+4=14 格、折 130 刻。
        // 累计上限压到 100 刻：只有按就近顺序把账算出来（整段 130 加挖 20＝150 刻、净增 20 刻）
        // 两处才采得成；按给出的顺序净增 132 刻早超上限、一处都轮不到。刻数全是构造值。
        Gap iron = gap("minecraft:raw_iron", 3, 386);
        Gap coal = gap("minecraft:coal", 2, 300);
        Batch coalVein = new Batch("煤矿", WorldPosition.here(10, 64, 0), 10, 0,
                Map.of("minecraft:coal", 2), 1, 1);
        Batch ironVein = new Batch("铁矿", WorldPosition.here(4, 64, 0), 10, 0,
                Map.of("minecraft:raw_iron", 3), 1, 1);

        assertEquals(150, AlongTheWayMining.wholeTicks(HERE, NEXT_STOP, List.of(coalVein, ironVein)),
                "按就近顺序先铁后煤折 130 刻加挖 20 刻；按给出的顺序是 242 加 20＝262 刻");

        Choice choice = AlongTheWayMining.choose(HERE, NEXT_STOP, List.of(iron, coal),
                List.of(coalVein, ironVein), 9, 100, new Budget(1000L, 0));
        assertEquals(2, choice.taken().size(), choice.reason());
        assertEquals(List.of(ironVein, coalVein), choice.taken(), "实际顺路采的次序须与报价一致");
        assertEquals(20, choice.addedTicks(), choice.reason());
    }

    @Test
    void 累计到上限_封顶_重新问价不重新领() {
        // 主线还剩 1000 刻：累计上限取 10%＝100 刻与封顶 600 刻的小者 100 刻；
        // 一批净增 105 刻（直取抵掉走路后剩挖 105 刻），已超 100 刻的累计上限：不采。
        List<Batch> small = List.of(batch("铁矿", 4, 105, 0, 3, 2, 3));
        Choice exhausted = AlongTheWayMining.choose(HERE, NEXT_STOP,
                List.of(gap("minecraft:raw_iron", 3, 386)), small, 9, 100, new Budget(1000L, 0));
        assertTrue(exhausted.taken().isEmpty(), exhausted.reason());

        // 宽裕的主线下每批净增恰好 240 刻（挖 225 刻加换手 15 刻）：第一、二批采了，账上带着已花的刻
        // 不重新领，第三批累计 720 刻已超封顶 600 刻，不再采。
        List<Batch> cost240 = List.of(batch("铁矿", 4, 225, 15, 3, 2, 3));
        Choice first = AlongTheWayMining.choose(HERE, NEXT_STOP,
                List.of(gap("minecraft:raw_iron", 3, 386)), cost240, 9, 100, ROOMY);
        assertEquals(1, first.taken().size(), first.reason());
        assertEquals(240, first.addedTicks(), first.reason());

        Choice second = AlongTheWayMining.choose(HERE, NEXT_STOP,
                List.of(gap("minecraft:raw_iron", 3, 386)), cost240, 9, 100,
                new Budget(10000L, first.addedTicks()));
        assertEquals(1, second.taken().size(), "累计 240 + 240 未到封顶：" + second.reason());

        Choice third = AlongTheWayMining.choose(HERE, NEXT_STOP,
                List.of(gap("minecraft:raw_iron", 3, 386)), cost240, 9, 100,
                new Budget(10000L, first.addedTicks() + second.addedTicks()));
        assertTrue(third.taken().isEmpty(), "累计 480 + 240 已超封顶 600 刻：" + third.reason());
    }

    @Test
    void 不知道主矿位置_不能按零刻折返() {
        Choice choice = AlongTheWayMining.choose(HERE, null,
                List.of(gap("minecraft:raw_iron", 3, 386)), ironVein(), 9, 100, ROOMY);
        assertTrue(choice.taken().isEmpty());
    }

    @Test
    void 跨维度的候选不能因折刻溢出成了免费绕行() {
        WorldPosition here = new WorldPosition(0, 64, 0, "minecraft:overworld");
        WorldPosition end = new WorldPosition(2, 64, 0, "minecraft:overworld");
        WorldPosition other = new WorldPosition(4, 64, 0, "minecraft:the_nether");
        Batch iron = new Batch("铁矿", other, 84, 15, Map.of("minecraft:raw_iron", 3), 2, 3);
        Choice choice = AlongTheWayMining.choose(here, end, List.of(gap("minecraft:raw_iron", 3, 386)),
                List.of(iron), 9, 100, ROOMY);
        assertTrue(choice.taken().isEmpty(), choice.toString());
    }

    @Test
    void 两样同箱只省一次去程_只采一样仍要去箱边() {
        // 铁和煤都在同一只箱里。路程 70 刻，分别操作 15、10 刻，整单补齐只要 95 刻。
        Gap iron = new Gap("铁", "铁", 1, 85L, NEXT_STOP, 70);
        Gap coal = new Gap("煤", "煤", 1, 80L, NEXT_STOP, 70);
        Batch first = new Batch("铁矿", HERE, 55, 0, Map.of("铁", 1), 1, 1);
        Batch second = new Batch("煤矿", HERE, 55, 0, Map.of("煤", 1), 1, 1);
        List<Gap> both = List.of(iron, coal);
        assertTrue(AlongTheWayMining.choose(HERE, NEXT_STOP, both, List.of(first), 2, 2, ROOMY).taken().isEmpty());
        assertTrue(AlongTheWayMining.choose(HERE, NEXT_STOP, both, List.of(first, second), 2, 2, ROOMY)
                .taken().isEmpty(), "一趟只省 95 刻，不值得付 110 刻");
        // 同样的两片矿，分两箱取就要多付一段路，两处都采才划算。
        Gap separate = new Gap("煤", "煤", 1, 80L, WorldPosition.here(-14, 64, 0), 70);
        assertEquals(2, AlongTheWayMining.choose(HERE, NEXT_STOP, List.of(iron, separate), List.of(first, second),
                2, 2, ROOMY).taken().size());
    }

    @Test
    void 两片单采都不省_一起采能免去整趟同箱取货() {
        Gap iron = new Gap("铁", "铁", 1, 85L, NEXT_STOP, 70);
        Gap coal = new Gap("煤", "煤", 1, 80L, NEXT_STOP, 70);
        Batch first = new Batch("铁矿", HERE, 40, 0, Map.of("铁", 1), 1, 1);
        Batch second = new Batch("煤矿", HERE, 40, 0, Map.of("煤", 1), 1, 1);
        Choice together = AlongTheWayMining.choose(HERE, NEXT_STOP, List.of(iron, coal), List.of(first, second),
                2, 2, ROOMY);
        assertEquals(2, together.taken().size(), together.reason());
        assertEquals(80, together.addedTicks());
    }

    @Test
    void 同样的两笔欠账不能拿一件抵两次_同箱也仍要去() {
        var iron = new Gap("铁", "粗铁", 1, 130L, NEXT_STOP, 100);
        // 取一件只省三十刻的操作，另一个订单还得回箱，四十刻的顺采不划算。
        var one = new Batch("铁矿", HERE, 40, 0, Map.of("铁", 1), 1, 1);
        var choice = AlongTheWayMining.choose(HERE, NEXT_STOP, List.of(iron, iron), List.of(one),
                2, 2, ROOMY);
        assertTrue(choice.taken().isEmpty(), choice.reason());
    }

    @Test
    void 只补一部分不单独开采_补齐一项后剩余产出按件分给下一项() {
        var first = gap("铁", 1, 100);
        var second = gap("铁", 3, 300);
        var two = new Batch("铁矿", HERE, 150, 0, Map.of("铁", 2), 1, 2);
        assertTrue(AlongTheWayMining.choose(HERE, NEXT_STOP, List.of(second), List.of(two),
                2, 2, ROOMY).taken().isEmpty());
        var choice = AlongTheWayMining.choose(HERE, NEXT_STOP, List.of(first, second), List.of(two),
                2, 2, ROOMY);
        assertEquals(List.of(two), choice.taken(), choice.reason());
        assertTrue(choice.reason().contains("省下以后专门补齐的约 3 秒"), choice.reason());
    }

    @Test
    void 补满一样并只补另一样一部分_按件数折另一部分但不免整趟() {
        // 铁缺三件以后专程 300 刻（每件 100），煤缺一件以后专程 100 刻；这批带回铁 2、煤 1。
        // 煤补满省整份 100；铁只补两件按每件折 200；整单仍值 300，值得付这批挖 100 刻。
        Gap iron = gap("minecraft:raw_iron", 3, 300);
        Gap coal = gap("minecraft:coal", 1, 100);
        Batch mixed = new Batch("混合矿", HERE, 100, 0,
                Map.of("minecraft:raw_iron", 2, "minecraft:coal", 1), 2, 2);
        Choice choice = AlongTheWayMining.choose(HERE, NEXT_STOP, List.of(iron, coal), List.of(mixed),
                9, 100, ROOMY);

        assertEquals(1, choice.taken().size(), choice.reason());
        assertEquals(100, choice.addedTicks(), choice.reason());
    }

    @Test
    void 同箱只补满一样并部分补另一样_不免同箱整趟路费() {
        // 铁和煤以后都从下一站同一只箱子取：路程 70 刻，铁操作 300、煤操作 10。
        // 这批得铁 2（缺 3）和煤 1（缺 1）：铁按件折 200，煤补满折 10，但同箱路费 70 仍不免。
        Gap iron = new Gap("minecraft:raw_iron", "minecraft:raw_iron", 3, 370L, NEXT_STOP, 70);
        Gap coal = new Gap("minecraft:coal", "minecraft:coal", 1, 80L, NEXT_STOP, 70);
        Batch mixed = new Batch("同箱混合矿", HERE, 150, 0,
                Map.of("minecraft:raw_iron", 2, "minecraft:coal", 1), 2, 2);
        Choice choice = AlongTheWayMining.choose(HERE, NEXT_STOP, List.of(iron, coal), List.of(mixed),
                2, 2, ROOMY);

        assertEquals(1, choice.taken().size(), choice.reason());
        assertEquals(150, choice.addedTicks(), choice.reason());
        assertTrue(choice.reason().contains("省下以后专门补齐的约 3 秒"), choice.reason());
    }
}
