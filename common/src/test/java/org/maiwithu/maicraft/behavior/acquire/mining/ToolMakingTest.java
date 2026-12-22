// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.mining;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.inventory.hands.DigToolChoice;

/** 现做工具的账：石头一格也做、泥土短活不做、木的先于石的、料只算不留的、被留着的说得清。 */
class ToolMakingTest {

    private static final DigToolChoice.Block STONE = new DigToolChoice.Block(1.5f, true, true);
    private static final DigToolChoice.Block DIRT = new DigToolChoice.Block(0.5f, false, false);
    private static final ToolMaking.Option WOODEN_PICKAXE =
            new ToolMaking.Option("minecraft:wooden_pickaxe", ToolMaking.Head.PLANKS, 3, 2, true);
    private static final ToolMaking.Option STONE_PICKAXE =
            new ToolMaking.Option("minecraft:stone_pickaxe", ToolMaking.Head.STONE, 3, 4, true);
    private static final ToolMaking.Option WOODEN_SHOVEL =
            new ToolMaking.Option("minecraft:wooden_shovel", ToolMaking.Head.PLANKS, 1, 2, true);
    private static final ToolMaking.Option STONE_HOE =
            new ToolMaking.Option("minecraft:stone_hoe", ToolMaking.Head.STONE, 2, 2, true);

    private static ToolMaking.Stock planks(int planks, int keptPlanks) {
        return new ToolMaking.Stock(planks, 0, 0, 0, false, keptPlanks, 0);
    }

    @Test
    void 做镐子的实测耗时超过一格能省的时间时清障短活不做_长活仍做() {
        assertInstanceOf(ToolMaking.Decision.NotWorth.class,
                ToolMaking.decide(STONE, 150, 1, List.of(WOODEN_PICKAXE), planks(9, 0), item -> 180));
        assertInstanceOf(ToolMaking.Decision.Make.class,
                ToolMaking.decide(STONE, 150, 2, List.of(WOODEN_PICKAXE), planks(9, 0), item -> 180));
    }

    @Test
    void 石头只挖一格也先做木镐() {
        // 石头徒手 150 刻、木镐 23 刻：一格省 127 刻，比做一把的 120 刻多。
        var decision = ToolMaking.decide(STONE, 150, 1, List.of(WOODEN_PICKAXE, STONE_PICKAXE), planks(9, 0));
        var make = assertInstanceOf(ToolMaking.Decision.Make.class, decision);
        assertEquals("minecraft:wooden_pickaxe", make.option().itemId());
        assertEquals(127, make.savedPerBlock());
    }

    @Test
    void 泥土短活不做锹_连挖一片才做() {
        assertInstanceOf(ToolMaking.Decision.NotWorth.class,
                ToolMaking.decide(DIRT, 15, 2, List.of(WOODEN_SHOVEL), planks(9, 0)));
        assertInstanceOf(ToolMaking.Decision.Make.class,
                ToolMaking.decide(DIRT, 15, 40, List.of(WOODEN_SHOVEL), planks(9, 0)));
    }

    @Test
    void 木板不够就看石镐_两样都不够说清缺什么() {
        // 身上 2 块不留的木板、留着 20 块：木镐要 9 块不够；石镐要 3 块圆石也没有。
        var decision = ToolMaking.decide(STONE, 150, 3, List.of(WOODEN_PICKAXE, STONE_PICKAXE), planks(2, 20));
        var noMaterial = assertInstanceOf(ToolMaking.Decision.NoMaterial.class, decision);
        assertEquals("minecraft:wooden_pickaxe", noMaterial.option().itemId());
        assertTrue(noMaterial.why().contains("木板要 9 块"), noMaterial.why());
        assertTrue(noMaterial.why().contains("留着 20 块"), noMaterial.why());
    }

    @Test
    void 带着工作台和木棍时三块木板就够_原木折成木板算() {
        var withTable = new ToolMaking.Stock(3, 0, 2, 0, true, 0, 0);
        assertInstanceOf(ToolMaking.Decision.Make.class, ToolMaking.decide(STONE, 150, 1, List.of(WOODEN_PICKAXE), withTable));
        var logsOnly = new ToolMaking.Stock(0, 3, 0, 0, false, 0, 0);
        assertInstanceOf(ToolMaking.Decision.Make.class, ToolMaking.decide(STONE, 150, 1, List.of(WOODEN_PICKAXE), logsOnly));
    }

    @Test
    void 有圆石没木头做头时用石的() {
        var stock = new ToolMaking.Stock(6, 0, 0, 3, false, 0, 0);
        // 6 块木板：木镐要 9 块不够，石镐要 6 块木板（木棍 2 + 工作台 4）加 3 块圆石够。
        var make = assertInstanceOf(ToolMaking.Decision.Make.class,
                ToolMaking.decide(STONE, 150, 1, List.of(WOODEN_PICKAXE, STONE_PICKAXE), stock));
        assertEquals("minecraft:stone_pickaxe", make.option().itemId());
    }

    @Test
    void 锹只要一件头料_七块木板就够做木锹而不是按三件算成九块() {
        // 木锹配方是一块木板加两根木棍；没带工作台、没木棍时还要 2 块木板现做木棍、4 块做工作台，共 7 块。
        var stock = new ToolMaking.Stock(7, 0, 0, 0, false, 0, 0);
        var make = assertInstanceOf(ToolMaking.Decision.Make.class,
                ToolMaking.decide(DIRT, 15, 40, List.of(WOODEN_SHOVEL), stock));
        assertEquals("minecraft:wooden_shovel", make.option().itemId());
    }

    @Test
    void 锄要两件石料_两块圆石加木板就够() {
        var stock = new ToolMaking.Stock(6, 0, 0, 2, false, 0, 0);
        var make = assertInstanceOf(ToolMaking.Decision.Make.class,
                ToolMaking.decide(DIRT, 15, 40, List.of(STONE_HOE), stock));
        assertEquals("minecraft:stone_hoe", make.option().itemId());
        assertTrue(ToolMaking.shortOf(ToolMaking.Head.STONE, 2, stock).isEmpty());
        assertTrue(ToolMaking.shortOf(ToolMaking.Head.STONE, 3, stock).isPresent());
    }

    @Test
    void 一把工具耐久不够挖完这一趟时要算上多做几把的耗时() {
        ToolMaking.Option fragile = new ToolMaking.Option("minecraft:wooden_pickaxe",
                ToolMaking.Head.PLANKS, 3, 2, true, 2);
        // 每格省 20 刻、十格要五把：毛省 200 刻，扣掉多做四把的 480 刻，划不来。
        assertInstanceOf(ToolMaking.Decision.NotWorth.class,
                ToolMaking.decide(STONE, 43, 10, List.of(fragile), planks(9, 0)));
        // 只有一格时一把就够，同一把工具仍按一格回本判断。
        assertInstanceOf(ToolMaking.Decision.Make.class,
                ToolMaking.decide(STONE, 150, 1, List.of(new ToolMaking.Option("minecraft:wooden_pickaxe",
                        ToolMaking.Head.PLANKS, 3, 2, true, 59)), planks(9, 0)));
    }

    @Test
    void 手上那件还剩多少耐久就先扣多少_不够的差数按一把能挖的格数取整() {
        // 还剩 20 点、挖 40 格：差 20 格，45 点耐久的一把就够。
        assertEquals(1, ToolMaking.toolsNeeded(40, 20, 45));
        // 差 75 格要两把；差 90 格正好两把。
        assertEquals(2, ToolMaking.toolsNeeded(95, 20, 45));
        assertEquals(2, ToolMaking.toolsNeeded(110, 20, 45));
        // 耐久以内的数量不现做。
        assertEquals(0, ToolMaking.toolsNeeded(10, 20, 45));
        // 不知道一把能挖多少格（0）时按一把够用算；手上的够挖也为零把。
        assertEquals(1, ToolMaking.toolsNeeded(40, 0, 0));
        assertEquals(0, ToolMaking.toolsNeeded(40, 40, 0));
    }
}
