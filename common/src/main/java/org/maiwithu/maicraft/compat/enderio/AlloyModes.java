// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.enderio;

import java.util.Optional;

import org.maiwithu.maicraft.behavior.recipe.ShownRecipe;

/**
 * 合金炉模式与配方匹配的判断（纯函数）：furnace 只做熔炼、alloys 只做合金、all 全收；
 * 当前模式做不了选中的配方时给出要切到的目标档。
 */
final class AlloyModes {

    static final String FURNACE = "furnace";
    static final String ALL = "all";
    static final String ALLOYS = "alloys";

    /** 配方类别：EnderIO 自己的合金配方与从原版熔炼生成的条目都在这一类里。类别：游戏事实（EIORecipes）。 */
    static final String ALLOY_CATEGORY = "enderio:alloy_smelting";
    /** 原版熔炼配方类别；合金炉继承原版熔炼，配方查看器里它们单列一类。类别：游戏事实（原版配方注册表）。 */
    static final String SMELTING_CATEGORY = "minecraft:smelting";

    private AlloyModes() {
    }

    /** 这条配方是熔炼（is_smelting 条目或原版熔炼类别），还是合金配方。 */
    static boolean isSmeltingRecipe(ShownRecipe recipe) {
        if (SMELTING_CATEGORY.equals(recipe.category())) return true;
        // EnderIO 自己类别里的熔炼条目带 is_smelting 标记；没带标记的是合金配方。
        return ALLOY_CATEGORY.equals(recipe.category()) && recipe.definition() != null
                && recipe.definition().has("is_smelting") && recipe.definition().get("is_smelting").getAsBoolean();
    }

    /** 当前模式下这条配方做不做得：furnace 拒合金、alloys 拒熔炼、all 全收。 */
    static boolean accepted(String mode, boolean smeltingRecipe) {
        return switch (mode) {
            case FURNACE -> smeltingRecipe;
            case ALLOYS -> !smeltingRecipe;
            case ALL -> true;
            default -> false;
        };
    }

    /**
     * 当前模式做不了这条配方时，切到覆盖它的一档：熔炼切 furnace、合金切 alloys；
     * 模式已经做得了的给空，不无谓切档。
     */
    static Optional<String> targetMode(String current, boolean smeltingRecipe) {
        if (accepted(current, smeltingRecipe)) return Optional.empty();
        return Optional.of(smeltingRecipe ? FURNACE : ALLOYS);
    }
}
