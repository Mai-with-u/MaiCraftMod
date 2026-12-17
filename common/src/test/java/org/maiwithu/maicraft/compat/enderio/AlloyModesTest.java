// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.enderio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;

import com.google.gson.JsonObject;

import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.recipe.ShownRecipe;

/**
 * 模式与配方匹配的判断：alloys 拒熔炼配方、furnace 拒合金配方、all 全收；
 * 当前模式做不了时切档决策给出目标模式。
 */
class AlloyModesTest {

    private static ShownRecipe recipe(String category, JsonObject definition) {
        return new ShownRecipe(null, category, null, List.of(), List.of(), List.of(), List.of(), definition);
    }

    @Test
    void 熔炼条目按类别与is_smelting标记认() {
        assertTrue(AlloyModes.isSmeltingRecipe(recipe("minecraft:smelting", null)), "原版熔炼类别算熔炼");
        JsonObject flagged = new JsonObject();
        flagged.addProperty("is_smelting", true);
        assertTrue(AlloyModes.isSmeltingRecipe(recipe(AlloyModes.ALLOY_CATEGORY, flagged)), "带 is_smelting 标记的条目算熔炼");
        assertFalse(AlloyModes.isSmeltingRecipe(recipe(AlloyModes.ALLOY_CATEGORY, null)), "同类别没标记的是合金配方");
        JsonObject unflagged = new JsonObject();
        unflagged.addProperty("is_smelting", false);
        assertFalse(AlloyModes.isSmeltingRecipe(recipe(AlloyModes.ALLOY_CATEGORY, unflagged)));
    }

    @Test
    void 三档模式各收各的_alloys拒熔炼_furnace拒合金_all全收() {
        assertTrue(AlloyModes.accepted(AlloyModes.FURNACE, true));
        assertFalse(AlloyModes.accepted(AlloyModes.FURNACE, false), "furnace 模式拒合金配方");
        assertTrue(AlloyModes.accepted(AlloyModes.ALLOYS, false));
        assertFalse(AlloyModes.accepted(AlloyModes.ALLOYS, true), "alloys 模式拒熔炼配方");
        assertTrue(AlloyModes.accepted(AlloyModes.ALL, true));
        assertTrue(AlloyModes.accepted(AlloyModes.ALL, false));
    }

    @Test
    void 做不了时切到覆盖配方的那一档_做得了不切() {
        assertEquals(Optional.of(AlloyModes.ALLOYS), AlloyModes.targetMode(AlloyModes.FURNACE, false),
                "furnace 做合金：切到 alloys");
        assertEquals(Optional.of(AlloyModes.FURNACE), AlloyModes.targetMode(AlloyModes.ALLOYS, true),
                "alloys 做熔炼：切到 furnace");
        assertEquals(Optional.empty(), AlloyModes.targetMode(AlloyModes.ALL, false), "all 全收，不用切");
        assertEquals(Optional.empty(), AlloyModes.targetMode(AlloyModes.FURNACE, true), "本来就做得了，不切");
    }
}
