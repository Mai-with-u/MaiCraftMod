// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.sources;

import java.util.Optional;
import java.util.Set;

import org.maiwithu.maicraft.behavior.acquire.cook.WorkstationRecipe;
import org.maiwithu.maicraft.behavior.acquire.cook.ReadsRecipes;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceContext;
import org.maiwithu.maicraft.behavior.acquire.spi.WantedItem;

/**
 * 点名的配方（obtain 的 recipe 参数）：硬选择——从配方表里找出点名的那条，只查两道：
 * 它属于这个来源认的设施种类（via），设施有着落（能就地摆的随时算有着落，只用现成的要记得一台）。
 * 防环的几个过滤不套：点名本身就是要这条，做一次净不净多、当不当原料，由它自己的收场如实交代。
 * 找不出时说清卡在哪一层：没有这条配方（或它不产出该物品）、设施种类对不上，或没有可用设施。
 */
final class NamedRecipe {

    private final ReadsRecipes recipes;
    private final Set<WorkstationRecipe.Kind> kinds;
    private final RememberedStations stations;

    NamedRecipe(ReadsRecipes recipes, Set<WorkstationRecipe.Kind> kinds, RememberedStations stations) {
        this.recipes = recipes;
        this.kinds = kinds;
        this.stations = stations;
    }

    /** 点名的那条走得成就给它；走不成给空，原因用 {@link #unavailableReason} 说。 */
    Optional<WorkstationRecipe> usable(WantedItem wanted, String named, SourceContext context) {
        return recipes.recipesProducing(wanted).stream()
                .filter(recipe -> recipe.id().equals(named))
                .filter(recipe -> kinds.contains(recipe.kind()))
                .filter(recipe -> recipe.kind().placeable()
                        || stations.nearest(recipe.kind(), context.characterAt()).isPresent())
                .findFirst();
    }

    /** 点名的那条走不成的说明：没有这条配方（或它不产出该物品）、设施种类不对（via），或没有可用设施。 */
    String unavailableReason(WantedItem wanted, String named) {
        Optional<WorkstationRecipe.Kind> kind = recipes.recipesProducing(wanted).stream()
                .filter(recipe -> recipe.id().equals(named)).findFirst().map(WorkstationRecipe::kind);
        if (kind.isEmpty()) {
            return "指定的配方 " + named + " 不存在，或不做出 " + wanted.describe()
                    + "；配方 ID 以 lookup 查到的候选清单为准";
        }
        if (!kinds.contains(kind.get())) {
            return "指定的配方 " + named + " 是在" + kind.get().displayName() + "上做的，这条途径做不了它；"
                    + "要它就换对应的 via，或不点名配方";
        }
        return "指定的配方 " + named + " 要在" + kind.get().displayName() + "上做，附近没有可用的"
                + kind.get().displayName();
    }
}
