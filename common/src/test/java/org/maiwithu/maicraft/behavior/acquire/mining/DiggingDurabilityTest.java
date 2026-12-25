// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.mining;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.acquire.FakeBackpack;
import org.maiwithu.maicraft.behavior.acquire.cook.ReadsToolRequirements;
import org.maiwithu.maicraft.behavior.acquire.OffhandContents;
import org.maiwithu.maicraft.behavior.acquire.spi.ToolWear;
import org.maiwithu.maicraft.game.player.BackpackStack;
import org.maiwithu.maicraft.game.player.BackpackView;
import org.maiwithu.maicraft.kernel.ability.EstimationState;

/** 一段挖掘的工具耐久账：用哪件够格的工具、推演账里的磨损换算出的剩余优先于真身、要现做几把。 */
class DiggingDurabilityTest {

    private static final String PICK = "minecraft:iron_pickaxe";
    private static final String SHOVEL = "minecraft:iron_shovel";
    private static final String STONE = "minecraft:stone";

    /** 够格判断的替身：镐能挖石头，别的都不够格。 */
    private static final ReadsToolRequirements TOOLS = new ReadsToolRequirements() {
        @Override public Optional<String> toolRequired(String blockTypeId) {
            return Optional.of(PICK);
        }

        @Override public boolean sufficient(String toolItemId, String blockTypeId) {
            return toolItemId.equals(PICK) && blockTypeId.equals(STONE);
        }
    };

    private static BackpackView backpack(BackpackStack... stacks) {
        return new FakeBackpack(36, stacks);
    }

    private static OffhandContents offhand(BackpackStack stack) {
        return () -> Optional.ofNullable(stack);
    }

    private static Optional<ToolWear> judge(BackpackView backpack, OffhandContents offhand, int blocks,
            EstimationState projection) {
        return DiggingDurability.of(backpack, offhand, TOOLS, STONE, blocks, projection);
    }

    private static ToolWear wear(BackpackView backpack, OffhandContents offhand, int blocks,
            EstimationState projection) {
        return judge(backpack, offhand, blocks, projection).orElseThrow();
    }

    @Test
    void 耐久够时不现做_磨掉的耐久就是要挖的格数() {
        BackpackStack pick = new BackpackStack(PICK, 1, 1, true, false, false, false, null, 131, 131);
        ToolWear wear = wear(backpack(pick), offhand(null), 40, EstimationState.empty());
        assertEquals(PICK, wear.toolSpecifier());
        assertEquals(0, wear.toMake(), "131 点撑得住 40 格，不现做");
        assertEquals(40, wear.blocks(), "这一段磨掉的耐久就是报价里要挖的格数");
    }

    @Test
    void 耐久不够时现做一把_磨损照挖的格数记() {
        BackpackStack pick = new BackpackStack(PICK, 1, 1, true, false, false, false, null, 20, 131);
        ToolWear wear = wear(backpack(pick), offhand(null), 40, EstimationState.empty());
        assertEquals(1, wear.toMake(), "身上 20 点撑不住 40 格");
        assertEquals(40, wear.blocks(), "新做的补上差数，这一段总磨损仍是 40 格");
    }

    @Test
    void 差得多时要现做几把_按一把能挖的格数向上取整() {
        BackpackStack pick = new BackpackStack(PICK, 1, 1, true, false, false, false, null, 20, 131);
        ToolWear wear = wear(backpack(pick), offhand(null), 110, EstimationState.empty());
        assertEquals(1, wear.toMake(), "差 90 格，131 点耐久的一把就够");
        ToolWear two = wear(backpack(pick), offhand(null), 170, EstimationState.empty());
        assertEquals(2, two.toMake(), "差 150 格要两把");
    }

    @Test
    void 推演账里磨掉的耐久换算出的剩余优先于真身_前面步骤挖过的按扣过的算() {
        BackpackStack pick = new BackpackStack(PICK, 1, 1, true, false, false, false, null, 131, 131);
        // 推演账里磨掉 111 点：换算出的剩余是 20 点，不按真身的 131 点算。
        EstimationState worn = EstimationState.empty().addToolWear(PICK, 111, 0);
        ToolWear wear = wear(backpack(pick), offhand(null), 30, worn);
        assertEquals(1, wear.toMake(), "换算出只剩 20 点，撑不住 30 格");
        // 推演账里没记过的工具照旧读真身。
        assertFalse(judge(backpack(pick), offhand(null), 30, EstimationState.empty()).isEmpty());
        ToolWear fresh = wear(backpack(pick), offhand(null), 30, EstimationState.empty().addToolWear(SHOVEL, 5, 0));
        assertEquals(0, fresh.toMake(), "记的是别的工具，这件镐仍按真身算");
    }

    @Test
    void 推演账里现做过新刀时按满耐久补回_旧刀磨掉的账不压新刀() {
        // 真身 20 点、推演里磨掉 20 点又现做一把 131 点：挖完手上已是新做那把，剩余按新刀算，不出现负数。
        BackpackStack pick = new BackpackStack(PICK, 1, 1, true, false, false, false, null, 20, 131);
        EstimationState renewed = EstimationState.empty().addToolWear(PICK, 20, 1);
        ToolWear wear = wear(backpack(pick), offhand(null), 30, renewed);
        assertEquals(0, wear.toMake(), "新刀 131 点撑得住 30 格，不再现做");
        assertEquals(Optional.of(131), DiggingDurability.heldToolUsesLeft(
                backpack(pick), offhand(null), TOOLS, STONE, renewed), "换算出的剩余是新刀的满耐久");
    }

    @Test
    void 背包里没有够格的工具时看副手_都没有就给空() {
        BackpackStack offPick = new BackpackStack(PICK, 1, 1, true, false, false, false, null, 50, 131);
        ToolWear wear = wear(backpack(), offhand(offPick), 30, EstimationState.empty());
        assertEquals(0, wear.toMake(), "副手上的镐撑得住 30 格");
        // 主背包里只有不够格的东西、副手也空着：返回空，不算做工具的时间。
        BackpackStack sword = new BackpackStack("minecraft:wooden_sword", 1, 1, true, false, false, false);
        assertTrue(judge(backpack(sword), offhand(null), 30, EstimationState.empty()).isEmpty());
    }

    @Test
    void 这类方块身上那件够格的工具剩多少次_只认第一件够格的() {
        // 「一件工具还能挖几格」全仓从这一处读：两把镐在身上时只认第一把（动手磨的就是它），
        // 不把第二把的耐久也合进来；推演账里磨掉的按换算算；没有够格的工具为空。
        BackpackStack first = new BackpackStack(PICK, 1, 1, true, false, false, false, null, 50, 131);
        BackpackStack second = new BackpackStack(PICK, 1, 1, true, false, false, false, null, 131, 131);
        assertEquals(Optional.of(50), DiggingDurability.heldToolUsesLeft(
                backpack(first, second), offhand(null), TOOLS, STONE, EstimationState.empty()));
        EstimationState worn = EstimationState.empty().addToolWear(PICK, 30, 0);
        assertEquals(Optional.of(20), DiggingDurability.heldToolUsesLeft(
                backpack(first, second), offhand(null), TOOLS, STONE, worn), "第一件真身 50 磨掉 30，剩 20");
        // 主背包没有够格的、副手上有：按副手那把算；都没有为空。
        BackpackStack offPick = new BackpackStack(PICK, 1, 1, true, false, false, false, null, 50, 131);
        assertEquals(Optional.of(50), DiggingDurability.heldToolUsesLeft(
                backpack(), offhand(offPick), TOOLS, STONE, EstimationState.empty()));
        assertEquals(Optional.empty(), DiggingDurability.heldToolUsesLeft(
                backpack(), offhand(null), TOOLS, STONE, EstimationState.empty()));
    }

    @Test
    void 正好挖完时换算出的剩余是零_不出负数() {
        BackpackStack pick = new BackpackStack(PICK, 1, 1, true, false, false, false, null, 40, 131);
        ToolWear wear = wear(backpack(pick), offhand(null), 40, EstimationState.empty());
        assertEquals(0, wear.toMake());
        assertEquals(Optional.of(0), DiggingDurability.heldToolUsesLeft(
                backpack(pick), offhand(null), TOOLS, STONE,
                EstimationState.empty().addToolWear(PICK, 40, 0)), "40 点磨掉 40 点正好用完");
        BackpackStack low = new BackpackStack(PICK, 1, 1, true, false, false, false, null, 10, 131);
        ToolWear edge = wear(backpack(low), offhand(null), 200, EstimationState.empty());
        assertEquals(2, edge.toMake(), "差得多时现做几把");
    }
}
