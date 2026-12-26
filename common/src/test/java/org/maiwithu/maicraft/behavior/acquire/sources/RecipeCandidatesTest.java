// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.sources;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.acquire.FakeBackpack;
import org.maiwithu.maicraft.behavior.acquire.FakeOffhand;
import org.maiwithu.maicraft.behavior.acquire.FakeTags;
import org.maiwithu.maicraft.behavior.acquire.cook.ReadsRecipes;
import org.maiwithu.maicraft.behavior.acquire.cook.WorkstationRecipe;
import org.maiwithu.maicraft.behavior.acquire.spi.WantedItem;

/** 候选做法清单：逐条照身上现货对照缺几件，配方 ID 给 obtain 的 recipe 参数点名用。 */
class RecipeCandidatesTest {

    private final FakeBackpack backpack = new FakeBackpack(36);
    private final FakeOffhand offhand = new FakeOffhand();
    private final FakeTags tags = new FakeTags();

    private static final WorkstationRecipe DIRECT = new WorkstationRecipe("minecraft:netherite_ingot",
            WorkstationRecipe.Kind.CRAFTING, WantedItem.ofItem("minecraft:netherite_ingot"), 1,
            List.of(new WorkstationRecipe.IngredientStack(WantedItem.ofItem("minecraft:netherite_scrap"), 4),
                    new WorkstationRecipe.IngredientStack(WantedItem.ofItem("minecraft:gold_ingot"), 4)), true);

    private static final WorkstationRecipe FROM_BLOCK = new WorkstationRecipe(
            "minecraft:netherite_ingot_from_netherite_block",
            WorkstationRecipe.Kind.SMELTING, WantedItem.ofItem("minecraft:netherite_ingot"), 9,
            List.of(new WorkstationRecipe.IngredientStack(WantedItem.ofItem("minecraft:netherite_block"), 1)));

    private RecipeCandidates candidates(List<WorkstationRecipe> recipes) {
        return new RecipeCandidates((ReadsRecipes) wanted -> recipes, backpack, offhand, tags);
    }

    @Test
    void 逐条对照身上的现货_差几件写清差什么() {
        backpack.add("minecraft:netherite_scrap", 2);
        backpack.add("minecraft:gold_ingot", 4);
        List<RecipeCandidates.Candidate> list = candidates(List.of(DIRECT, FROM_BLOCK))
                .of(WantedItem.ofItem("minecraft:netherite_ingot"), 1);
        assertEquals(2, list.size());
        RecipeCandidates.Candidate direct = list.get(0);
        assertEquals("minecraft:netherite_ingot", direct.recipeId());
        assertEquals("工作台", direct.station());
        assertEquals(1, direct.times());
        assertEquals(2, direct.ingredients().size());
        assertEquals(new RecipeCandidates.Ingredient("minecraft:netherite_scrap", List.of(), 4, 2, 2),
                direct.ingredients().get(0));
        assertEquals(new RecipeCandidates.Ingredient("minecraft:gold_ingot", List.of(), 4, 4, 0),
                direct.ingredients().get(1));
        assertEquals(2, direct.missingTotal());
        // 要 9 件时按一次出 9 锭的深链只要 1 个块：块一个都没有，缺 1 写得出来。
        RecipeCandidates.Candidate fromBlock = candidates(List.of(FROM_BLOCK))
                .of(WantedItem.ofItem("minecraft:netherite_ingot"), 9).getFirst();
        assertEquals("熔炉", fromBlock.station());
        assertEquals(1, fromBlock.times());
        assertEquals(1, fromBlock.ingredients().getFirst().missing());
    }

    @Test
    void 没有做法时给空清单() {
        assertEquals(List.of(), candidates(List.of()).of(WantedItem.ofItem("minecraft:netherite_ingot"), 1));
    }
}
