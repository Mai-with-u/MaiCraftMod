// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.sources;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Predicate;

import org.maiwithu.maicraft.behavior.acquire.cook.FurnaceLeaving;
import org.maiwithu.maicraft.behavior.acquire.cook.WorkstationRecipe;
import org.maiwithu.maicraft.behavior.acquire.cook.SetsUpWorkstation;
import org.maiwithu.maicraft.behavior.acquire.ReadsItemTags;
import org.maiwithu.maicraft.behavior.acquire.spi.AcquisitionCost;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceContext;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceQuote;
import org.maiwithu.maicraft.behavior.acquire.spi.WantedItem;
import org.maiwithu.maicraft.behavior.worldmemory.MemoryRecord;
import org.maiwithu.maicraft.kernel.ability.EstimationState;
import org.maiwithu.maicraft.kernel.ability.GoalEstimate;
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
            Predicate<WorkstationRecipe> stillCooking, Predicate<WorkstationRecipe> consumesStation,
            Predicate<WorkstationRecipe> leavesCooking) {
        Optional<WorkstationRecipe> recipe = candidates.stream()
                .filter(candidate -> candidate.id().equals(recipeId)).findFirst();
        return recipe.map(found -> {
            Map<String, Long> result;
            if (stillCooking.test(found)) result = output(found, count);
            else if (leavesCooking.test(found)) result = ingredientsOnly(found, count);
            else result = crafted(found, count);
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

    /**
     * 这一步之后世界里的设施状态：放下不收回的记下位置；装炉先走的把完成时刻与成品记在设施上；
     * 回来取走正在烧的那一炉后清掉批次；复用已有的普通炉子不改变它的位置。
     */
    static List<EstimationState.Station> afterStations(List<WorkstationRecipe> candidates, String recipeId, int count,
            SourceContext context, long stepTicks, Predicate<WorkstationRecipe> liveCooking,
            Function<WorkstationRecipe.Kind, Optional<WorldPosition>> stationAt) {
        Optional<WorkstationRecipe> recipe = candidates.stream()
                .filter(candidate -> candidate.id().equals(recipeId)).findFirst();
        if (recipe.isEmpty() || liveCooking.test(recipe.get())) return List.of();
        WorkstationRecipe found = recipe.get();
        Optional<EstimationState.Station> cooking = projectedCook(found, context);
        if (cooking.isPresent()) return List.of(cooking.get().collected());
        if (!found.kind().cooks()) return List.of();
        Optional<WorldPosition> existing = stationAt.apply(found.kind());
        if (existing.isEmpty() && !found.kind().placeable()) return List.of();
        WorldPosition at = existing.orElse(context.characterAt());
        int times = found.timesFor(count);
        if (!leavesCooking(found, times, context)) {
            return existing.isPresent() ? List.of() : List.of(new EstimationState.Station(found.kind().blockType(), at));
        }
        long ready = context.projection().elapsedTicks() + stepTicks + cookTicks(found, times);
        // 批次标识与成品写法记这条配方自己的 ID 与成品：回来取货时靠它们认出还是这一炉。
        return List.of(new EstimationState.Station(found.kind().blockType(), at,
                new EstimationState.Station.Batch(found.id(), found.result().specifier(),
                        times * found.resultCount(), ready)));
    }

    /** 推演里这台炉子正在烧同一条配方的批次；没有为空。 */
    static Optional<EstimationState.Station> projectedCook(WorkstationRecipe recipe, SourceContext context) {
        return context.projection().station(recipe.kind().blockType())
                .filter(EstimationState.Station::making)
                .filter(station -> station.batch().id().equals(recipe.id())
                        && station.batch().productSpecifier().equals(recipe.result().specifier()));
    }

    /** 一炉还要烧多少刻。 */
    static long cookTicks(WorkstationRecipe recipe, int times) {
        return (long) recipe.kind().plannedCookTicks() * times;
    }

    /** 这一场能装好炉就走、又烧得够久：先装炉，到点再回来取。 */
    static boolean leavesCooking(WorkstationRecipe recipe, int times, SourceContext context) {
        return context.leavesLongCooking() && cookTicks(recipe, times) > FurnaceLeaving.LEAVE_AFTER_TICKS;
    }

    /** 报价里要站着等的刻数：装炉先走的不在炉边等，完成时刻记在推演设施上。 */
    static long waitTicks(WorkstationRecipe recipe, int times, SourceContext context) {
        return leavesCooking(recipe, times, context) ? 0 : cookTicks(recipe, times);
    }

    /** 回来取推演里还在烧的那一炉：按到达时刻算还要等多久，路上区块不一定继续烧，说明里讲清以现场为准。 */
    static SourceQuote.Offer retrievalOffer(String source, WorkstationRecipe recipe, ItemRequest request,
            EstimationState.Station cooking, SourceContext context) {
        double distance = RememberedStations.distance(cooking.at(), context.characterAt());
        int actions = 6 + recipe.ingredients().size();
        long arrivalTicks = Math.round(new AcquisitionCost(distance, actions).workBlocks()
                / GoalEstimate.BLOCKS_PER_SECOND * 20);
        long wait = Math.max(0, cooking.batch().readyAtElapsedTicks() - (context.projection().elapsedTicks() + arrivalTicks));
        String risk = "回 (" + cooking.at().x() + ", " + cooking.at().y() + ", " + cooking.at().z() + ") 的"
                + recipe.kind().displayName() + "取还在烧的" + recipe.result().describe()
                + "；路上的区块不一定继续烧炉子，到点以现场为准";
        return new SourceQuote.Offer(source, Math.min(request.count(), cooking.batch().productCount()),
                new AcquisitionCost(distance, actions).withWait(wait), risk, recipe.id()).at(cooking.at());
    }

    /** 附近没有现成设施、就地摆一台的报价；要烧很久时说明装炉先走，不在炉边等。 */
    static SourceQuote.Offer placementOffer(String source, WorkstationRecipe recipe, int count, SourceContext context,
            double shortfall) {
        int times = recipe.timesFor(count);
        boolean leaves = leavesCooking(recipe, times, context);
        String placing = recipe.kind().cooks()
                ? "，会在身边放一个（消耗一个）并记下位置" + (leaves ? "，装炉先走，到点回来取" : "")
                : "，会在身边放一个，做完挖下来收回背包";
        return new SourceQuote.Offer(source, count,
                new AcquisitionCost(0, 8 + recipe.ingredients().size(), shortfall)
                        .withWait(waitTicks(recipe, times, context)),
                "附近没有" + recipe.kind().displayName() + placing, recipe.id());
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
            // 牛奶桶这类原料做成东西后容器还给回来，批量把返还的容器也记进推演账。
            ingredient.returns().ifPresent(returned ->
                    changes.merge(returned, times * ingredient.count(), Long::sum));
        }
        return changes;
    }

    private static Map<String, Long> output(WorkstationRecipe recipe, int count) {
        Map<String, Long> changes = new LinkedHashMap<>();
        changes.merge(recipe.result().specifier(), (long) count, Long::sum);
        return changes;
    }

    // 装炉先走：这一炉的原料已经放进炉子、从背包扣掉，成品还没进包。
    private static Map<String, Long> ingredientsOnly(WorkstationRecipe recipe, int count) {
        long times = recipe.timesFor(count);
        Map<String, Long> changes = new LinkedHashMap<>();
        for (WorkstationRecipe.IngredientStack ingredient : recipe.ingredients()) {
            changes.merge(ingredient.item().specifier(), -times * ingredient.count(), Long::sum);
        }
        return changes;
    }

    /** 报价风险说明：这条配方做这么多次共要哪些原料；要烧的再说明还要燃料；装炉先走的说明何时回来取。 */
    static String riskNote(WorkstationRecipe recipe, int times, SourceContext context) {
        StringBuilder note = new StringBuilder("还要备齐原料：");
        for (WorkstationRecipe.IngredientStack ingredient : recipe.ingredients()) {
            note.append(ingredient.describe()).append("×").append(ingredient.count() * times).append(" ");
        }
        if (recipe.kind().cooks()) {
            note.append("；").append(recipe.kind().displayName()).append("烧").append(times).append("次还要燃料");
        }
        if (leavesCooking(recipe, times, context)) {
            long minutes = Math.max(1, (cookTicks(recipe, times) + 1199) / 1200);
            note.append("；装炉先走，约 ").append(minutes).append(" 分钟后回来取");
        }
        return note.toString().trim();
    }
}
