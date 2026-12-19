// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.sources;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;

import org.maiwithu.maicraft.behavior.acquire.cook.WorkstationRecipe;
import org.maiwithu.maicraft.behavior.acquire.cook.SetsUpWorkstation;
import org.maiwithu.maicraft.behavior.acquire.engine.ReadsItemTags;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceContext;
import org.maiwithu.maicraft.behavior.acquire.spi.WantedItem;
import org.maiwithu.maicraft.behavior.worldmemory.MemoryRecord;
import org.maiwithu.maicraft.kernel.ability.EstimationState;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;

/**
 * 估算推演里的配方结算：按配方一次出几件、做够要的件数要做几次，批量算出成品与原料的净变化。
 * 只算配方自身的账，不碰真实背包；原料里能互换的写法照原样记下，由推演账按标签对上。
 */
final class RecipeEstimateChanges {

    private RecipeEstimateChanges() {}

    /** 按报价认的那条配方算这一步的净变化；回留着烧的那一炉只多出成品，原料早就下过。 */
    static Optional<Map<String, Long>> changes(List<WorkstationRecipe> candidates, String recipeId, int count,
            Predicate<WorkstationRecipe> stillCooking, Predicate<WorkstationRecipe> consumesStation) {
        Optional<WorkstationRecipe> recipe = candidates.stream()
                .filter(candidate -> candidate.id().equals(recipeId)).findFirst();
        return recipe.map(found -> {
            Map<String, Long> result = stillCooking.test(found) ? output(found, count) : crafted(found, count);
            if (consumesStation.test(found)) result.merge(found.kind().blockType(), -1L, Long::sum);
            return result;
        });
    }

    /** 摆设施前要带的设施方块：身边或推演里已有一件就不再要，没有才列一条。 */
    static Optional<ItemRequest> stationToBring(WorkstationRecipe.Kind kind, int carried, EstimationState before,
            ReadsItemTags tags) {
        if (!kind.placeable()) return Optional.empty();
        WantedItem wanted = WantedItem.ofItem(kind.blockType());
        if ((long) carried + ProjectedStock.netMatching(wanted, before, tags) > 0) return Optional.empty();
        return Optional.of(new ItemRequest(wanted, 1, "就地摆放的" + kind.displayName()));
    }

    /** 这一步就地放下就不收回的设施（熔炉这类）：记下位置，后面步骤直接复用，不再另摆一台。 */
    static List<EstimationState.Station> placedStations(List<WorkstationRecipe> candidates, String recipeId,
            WorldPosition at, Predicate<WorkstationRecipe> stillCooking, Predicate<WorkstationRecipe> hasStation) {
        Optional<WorkstationRecipe> recipe = candidates.stream()
                .filter(candidate -> candidate.id().equals(recipeId)).findFirst();
        if (recipe.isEmpty()) return List.of();
        WorkstationRecipe found = recipe.get();
        if (stillCooking.test(found) || hasStation.test(found) || !found.kind().placeable() || !found.kind().cooks()) {
            return List.of();
        }
        return List.of(new EstimationState.Station(found.kind().blockType(), at));
    }

    /** 这次用哪台记得的设施：工作台离得远、又能就地摆一张时不用它，报价与动手看的是同一个结论。 */
    static Optional<MemoryRecord> handyStation(WorkstationRecipe.Kind kind, SourceContext context,
            RememberedStations stations, SetsUpWorkstation placer) {
        Optional<MemoryRecord> station = stations.nearest(kind, context.characterAt());
        boolean mayPlace = placer != null && context.permissions().changeBlocks() != Permissions.BlockChanges.NONE;
        if (station.isPresent() && kind == WorkstationRecipe.Kind.CRAFTING && mayPlace
                && RememberedStations.distance(station.get().position(), context.characterAt())
                        > RecipeSource.HANDY_CRAFTING_TABLE_BLOCKS) {
            return Optional.empty();
        }
        return station;
    }

    // 做够件数要做的次数按整次算：要 1 块木板也得合一次，多出来的 3 块留在包里。
    static Map<String, Long> crafted(WorkstationRecipe recipe, int count) {
        long times = ((long) count + recipe.resultCount() - 1) / recipe.resultCount();
        Map<String, Long> changes = new LinkedHashMap<>();
        changes.merge(recipe.result().specifier(), times * recipe.resultCount(), Long::sum);
        for (WorkstationRecipe.IngredientStack ingredient : recipe.ingredients()) {
            changes.merge(ingredient.item().specifier(), -times * ingredient.count(), Long::sum);
        }
        return changes;
    }

    private static Map<String, Long> output(WorkstationRecipe recipe, int count) {
        Map<String, Long> changes = new LinkedHashMap<>();
        changes.merge(recipe.result().specifier(), (long) count, Long::sum);
        return changes;
    }

    /** 报价风险说明：这条配方做这么多次共要哪些原料；要烧的再说明还要燃料。 */
    static String riskNote(WorkstationRecipe recipe, int times) {
        StringBuilder note = new StringBuilder("还要备齐原料：");
        for (WorkstationRecipe.IngredientStack ingredient : recipe.ingredients()) {
            note.append(ingredient.describe()).append("×").append(ingredient.count() * times).append(" ");
        }
        if (recipe.kind().cooks()) {
            note.append("；").append(recipe.kind().displayName()).append("烧").append(times).append("次还要燃料");
        }
        return note.toString().trim();
    }
}
