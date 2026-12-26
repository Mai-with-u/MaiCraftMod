// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.sources;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import org.maiwithu.maicraft.behavior.acquire.OffhandContents;
import org.maiwithu.maicraft.behavior.acquire.ReadsItemTags;
import org.maiwithu.maicraft.behavior.acquire.cook.WorkstationRecipe;
import org.maiwithu.maicraft.behavior.acquire.cook.ReadsRecipes;
import org.maiwithu.maicraft.behavior.acquire.engine.CarriedItems;
import org.maiwithu.maicraft.behavior.acquire.spi.WantedItem;
import org.maiwithu.maicraft.game.player.BackpackView;

/**
 * 能做出一样东西的候选做法，照身上的现货逐条对照缺几样：给 lookup 查配方时用的只读清单。
 * 每条带配方注册 ID（obtain 的 recipe 参数点名就用它）、在哪种设施上做、做一次出几件、
 * 要按配方做几次、逐样原料要几件身上有几件还差几件——"差 2 个 minecraft:netherite_scrap"就照这样写。
 *
 * <p>对照的只是背包与副手的现货；身上没有的不代表拿不到，obtain 会照它自己的办法从箱子、
 * ME 网络这些来路补齐，所以缺多少在这里只作参考，不拦着点名或下结论。
 */
public final class RecipeCandidates {

    private final ReadsRecipes recipes;
    private final BackpackView backpack;
    private final OffhandContents offhand;
    private final ReadsItemTags tags;

    public RecipeCandidates(ReadsRecipes recipes, BackpackView backpack, OffhandContents offhand, ReadsItemTags tags) {
        this.recipes = Objects.requireNonNull(recipes, "recipes");
        this.backpack = Objects.requireNonNull(backpack, "backpack");
        this.offhand = Objects.requireNonNull(offhand, "offhand");
        this.tags = Objects.requireNonNull(tags, "tags");
    }

    /** 逐条候选：配方 ID、设施、产出与做够 count 件的原料对照。 */
    public record Candidate(String recipeId, String station, String resultItem, int resultCount, int times,
            List<Ingredient> ingredients) {
        public Candidate {
            ingredients = List.copyOf(ingredients);
        }

        /** 各样原料还差的件数加起来：0 就是身上现货够做。 */
        public int missingTotal() {
            return ingredients.stream().mapToInt(Ingredient::missing).sum();
        }
    }

    /** 一格原料的对照：要什么、做够要的件数要几件、身上有几件、还差几件。 */
    public record Ingredient(String specifier, List<String> choices, int needed, int carried, int missing) {
        public Ingredient {
            choices = List.copyOf(choices);
        }
    }

    /** 能做出想要的东西的全部候选，按配方表里的先后；不挑路也不问价，只照身上的现货对照缺多少。 */
    public List<Candidate> of(WantedItem wanted, int count) {
        List<Candidate> candidates = new ArrayList<>();
        for (WorkstationRecipe recipe : recipes.recipesProducing(wanted)) {
            int times = recipe.timesFor(count);
            List<Ingredient> ingredients = new ArrayList<>();
            for (WorkstationRecipe.IngredientStack stack : recipe.ingredients()) {
                int needed = stack.count() * times;
                int carried = carriedOf(stack);
                ingredients.add(new Ingredient(stack.item().specifier(),
                        stack.choices().size() > 1 ? stack.choices() : List.of(), needed, carried,
                        Math.max(0, needed - carried)));
            }
            candidates.add(new Candidate(recipe.id(), recipe.kind().displayName(),
                    recipe.result().specifier(), recipe.resultCount(), times, ingredients));
        }
        return candidates;
    }

    // 这一格原料身上有几件：可以互换的几样都算数（身上那张白床就能拿去换颜色），与备料检查同一把算法。
    private int carriedOf(WorkstationRecipe.IngredientStack stack) {
        int total = 0;
        for (WantedItem option : stack.options()) {
            total += CarriedItems.matching(backpack, offhand, option, tags);
        }
        return total;
    }
}
