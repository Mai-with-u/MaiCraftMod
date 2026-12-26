// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.mcp.knowledge;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.recipe.RecipeLookup;
import org.maiwithu.maicraft.behavior.recipe.ShownIngredient;
import org.maiwithu.maicraft.behavior.recipe.ShownRecipe;
import org.maiwithu.maicraft.behavior.recipe.ShownStack;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 配方页给模型的物品 ID 短名写法：输入、产出与工作站的 ID 裸写原版前缀，模组前缀保留，
 * 同一页撞名回全名；页头点名的物品与原始定义保留全名不动。
 */
class RecipePagesTest {

    private static ShownRecipe recipe(JsonObject definition, ShownStack output, ShownStack... inputs) {
        return new ShownRecipe("create:mixing/any", "create:mixing", "搅拌",
                List.of(ShownStack.item("create:basin", "工作盆", 1)),
                List.of(inputs).stream().map(ShownIngredient::of).toList(),
                List.of(), List.of(output), definition);
    }

    // 第一类组的第一条配方行：配方页的 categories 在页对象上，用途页的在分节对象里。
    private static JsonObject firstRecipeRow(JsonObject holdingCategories) {
        return holdingCategories.getAsJsonArray("categories").get(0).getAsJsonObject()
                .getAsJsonArray("recipes").get(0).getAsJsonObject();
    }

    private static JsonObject firstCategory(JsonObject holdingCategories) {
        return holdingCategories.getAsJsonArray("categories").get(0).getAsJsonObject();
    }

    @Test
    void 配方页的原版物品ID裸写_页头与原始定义保留全名() {
        JsonObject definition = new JsonObject();
        definition.addProperty("type", "create:mixing");
        JsonObject ingredient = new JsonObject();
        ingredient.addProperty("item", "minecraft:iron_ingot");
        definition.add("ingredient", ingredient);
        RecipeLookup.Answer answer = new RecipeLookup.Answer("emi", List.of(
                recipe(definition,
                        ShownStack.item("create:andesite_alloy", "安山合金", 1),
                        ShownStack.item("minecraft:iron_ingot", "铁锭", 1))), List.of());

        JsonObject page = RecipePages.making("create:andesite_alloy", "安山合金", answer, List.of());

        assertEquals("create:andesite_alloy", page.get("item").getAsString(),
                "页头是调用方点名要回查的物品，保留全名");
        JsonObject category = firstCategory(page);
        assertEquals("create:basin",
                category.getAsJsonArray("workstations").get(0).getAsJsonObject().get("item").getAsString(),
                "工作站 ID 同样短名化，模组的保留前缀");
        JsonObject row = firstRecipeRow(page);
        assertEquals("iron_ingot",
                row.getAsJsonArray("inputs").get(0).getAsJsonObject().get("item").getAsString(),
                "原版原料 ID 裸写不带 minecraft: 前缀");
        assertEquals("create:andesite_alloy",
                row.getAsJsonArray("outputs").get(0).getAsJsonObject().get("item").getAsString());
        assertEquals("minecraft:iron_ingot",
                row.getAsJsonObject("definition").getAsJsonObject("ingredient").get("item").getAsString(),
                "原始定义照查看器给的原样转抄，不改写");
    }

    @Test
    void 同一页里模组撞了同名时原版那条保留全名() {
        RecipeLookup.Answer answer = new RecipeLookup.Answer("emi", List.of(
                recipe(null,
                        ShownStack.item("minecraft:iron_ingot", "铁锭", 1),
                        ShownStack.item("mymod:iron_ingot", "铁锭", 1))), List.of());

        JsonObject page = RecipePages.making("minecraft:iron_ingot", "铁锭", answer, List.of());

        JsonObject row = firstRecipeRow(page);
        assertEquals("minecraft:iron_ingot",
                row.getAsJsonArray("outputs").get(0).getAsJsonObject().get("item").getAsString(),
                "撞了名的原版 ID 保留全名");
        assertEquals("mymod:iron_ingot",
                row.getAsJsonArray("inputs").get(0).getAsJsonObject().get("item").getAsString(),
                "模组 ID 照旧全名");
    }

    @Test
    void 用途页的物品ID同样短名化() {
        // 用途页的配方行压成一句话（只有名字没有 ID），带 ID 的是工作站条目与页头。
        ShownRecipe smelting = new ShownRecipe("minecraft:smelting/copper_ingot", "minecraft:smelting", "冶炼",
                List.of(ShownStack.item("minecraft:furnace", "熔炉", 1)),
                List.of(ShownIngredient.of(ShownStack.item("minecraft:copper_ore", "铜矿石", 1))),
                List.of(), List.of(ShownStack.item("minecraft:copper_ingot", "铜锭", 1)), null);
        RecipeLookup.Answer asWorkstation = new RecipeLookup.Answer("emi", List.of(smelting), List.of());

        JsonObject page = RecipePages.uses("minecraft:furnace", "熔炉",
                new RecipeLookup.Answer("", List.of(), List.of()), asWorkstation, List.of());

        assertEquals("minecraft:furnace", page.get("item").getAsString(), "页头保留全名");
        JsonObject workstations = page.getAsJsonObject("as_workstation").getAsJsonArray("categories")
                .get(0).getAsJsonObject().getAsJsonArray("workstations").get(0).getAsJsonObject();
        assertEquals("furnace", workstations.get("item").getAsString(), "工作站 ID 裸写不带 minecraft: 前缀");
    }
}
