// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.engine;

import java.util.Comparator;
import java.util.Set;
import java.util.function.Predicate;

import org.maiwithu.maicraft.behavior.acquire.ReadsItemTags;
import org.maiwithu.maicraft.behavior.acquire.spi.WantedItem;
import org.maiwithu.maicraft.behavior.acquire.cook.WorkstationRecipe;

/**
 * LLM 说的材料倾向：几种做法都行时，用到它点名的材料（物品或 # 标签）的那种排前面——它知道这个配方怎么做比较好，
 * 或者配方搜索卡在别处时指条路。只影响先后：不禁用别的做法，也不多开取材的来路。沿配方链往下传，备料时一样用。
 *
 * <p>拔高有一个条件：点名的材料得还在主播拿得到的地方（身上有，或引擎还没确认它弄不来）。
 * 照说明书点了某种材料、而那种材料哪个来路都没有时，不再拔高用它缺料的做法压过原料现成的——
 * 点名是"优先用这个"，不是"宁可缺料也用它"。
 */
public final class MaterialPreference {

    private MaterialPreference() {}

    /**
     * 排序：用到倾向材料、且那份材料拿得到的做法在前；没给倾向时不改先后。
     * reachable 答"这样材料还在主播拿得到的地方"（身上有，或没被确认拿不到——ME 网络这类来路都算数）。
     */
    public static Comparator<WorkstationRecipe> first(Set<String> prefer, ReadsItemTags tags,
            Predicate<WantedItem> reachable) {
        return Comparator.comparing((WorkstationRecipe recipe) -> !usesReachable(recipe, prefer, tags, reachable));
    }

    /**
     * 这种做法用得上倾向的材料、且用到的那份拿得到：可以互换的原料（任一张别的颜色的床）逐样看，
     * 点名白床时"别的颜色的任一张床"里拿得到白床才算用得上。确认弄不来的点名材料不拔高做法。
     */
    public static boolean usesReachable(WorkstationRecipe recipe, Set<String> prefer, ReadsItemTags tags,
            Predicate<WantedItem> reachable) {
        if (prefer.isEmpty()) return false;
        for (WorkstationRecipe.IngredientStack ingredient : recipe.ingredients()) {
            for (WantedItem item : ingredient.options()) {
                if (!reachable.test(item)) continue;
                for (String wanted : prefer) {
                    if (matches(item, new WantedItem(wanted), tags)) return true;
                }
            }
        }
        return false;
    }

    // 原料与倾向对得上：同一样物品；倾向是标签、原料物品挂着它；原料是标签、倾向的物品挂着它或就是同一个标签。
    private static boolean matches(WantedItem ingredient, WantedItem prefer, ReadsItemTags tags) {
        if (!ingredient.isTag()) return prefer.matches(ingredient.itemId(), tags.tagsOf(ingredient.itemId()));
        if (prefer.isTag()) return prefer.tagId().equals(ingredient.tagId());
        return tags.tagsOf(prefer.itemId()).contains(ingredient.tagId());
    }
}
