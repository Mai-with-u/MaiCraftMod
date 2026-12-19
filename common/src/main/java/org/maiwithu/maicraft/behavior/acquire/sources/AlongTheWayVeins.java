// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.sources;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.BiFunction;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.IntFunction;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.ToIntFunction;

import net.minecraft.core.BlockPos;

import org.maiwithu.maicraft.behavior.acquire.cook.ReadsToolRequirements;
import org.maiwithu.maicraft.behavior.acquire.engine.AlongTheWayMining;
import org.maiwithu.maicraft.behavior.acquire.engine.CarriedItems;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemNeeds;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.behavior.acquire.engine.OffhandContents;
import org.maiwithu.maicraft.behavior.acquire.engine.ReadsItemTags;
import org.maiwithu.maicraft.behavior.acquire.field.DropsFrom;
import org.maiwithu.maicraft.behavior.acquire.mining.Campground;
import org.maiwithu.maicraft.behavior.acquire.mining.DiggingDurability;
import org.maiwithu.maicraft.behavior.acquire.mining.FailedSpots;
import org.maiwithu.maicraft.behavior.acquire.mining.MinableSpot;
import org.maiwithu.maicraft.behavior.acquire.mining.PermittedSpots;
import org.maiwithu.maicraft.behavior.acquire.mining.ScansMinables;
import org.maiwithu.maicraft.behavior.acquire.mining.SurfaceMiningPolicy;
import org.maiwithu.maicraft.behavior.acquire.spi.AcquisitionCost;
import org.maiwithu.maicraft.behavior.acquire.spi.AlongTheWaySpending;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceContext;
import org.maiwithu.maicraft.behavior.acquire.spi.WantedItem;
import org.maiwithu.maicraft.behavior.permission.PermissionCheck;
import org.maiwithu.maicraft.game.player.BackpackView;
import org.maiwithu.maicraft.kernel.ability.EstimationState;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.Interruptibility;
import org.maiwithu.maicraft.kernel.task.TaskRecords;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 一趟采掘里的顺路采集：主需求挖它的矿时，同一张要货单里还缺的几样、预留还差的几样，
 * 在采掘现场里看得见的矿各挑一片，交给顺路采集的取舍判断——比较「不采，以后专门补齐」和
 * 「采了、回到主需求那片、以后补齐剩下」谁省时间，划算才并进这一批挖。
 *
 * <p>只挑本来就要走到、现场看得见的（与主需求过同一套视线、保护、许可与营地检查，不复制判断）：
 * 长程挖矿、挖楼梯、碰运气挖这些不知道下一站在哪的做法不带；没带预算账（问价时、别的来源）不做；
 * 缺合用工具要另外备的、以后怎么补问不出代价的、判断说不划算的，都不顺手采，主需求照常。
 */
final class AlongTheWayVeins {

    /**
     * 顺手采的折刻全从拿东西代价的同一把尺子推：挖一格捡起来、换一次手（换到合用的工具再换回来）
     * 都按一个动作折（ {@link AcquisitionCost#ticksPerAction}）。
     * 类别：C 玩家常识（点一下、挖一格、换一次手是一样量级的麻烦）；来源：AcquisitionCost 的动作折格
     * 与走路折刻，不是新定的数。
     */
    private static int digTicksGuess(int digs) {
        return (int) Math.round(digs * AcquisitionCost.ticksPerAction());
    }

    private static int switchTicksGuess() {
        return (int) Math.round(AcquisitionCost.ticksPerAction());
    }

    private final ScansMinables minables;
    private final ReadsToolRequirements tools;
    private final PermissionCheck permission;
    private final BackpackView backpack;
    private final OffhandContents offhand;
    private final ReadsItemTags tags;
    private final ItemNeeds needs;
    private final FailedSpots failedSpots;
    /** 营地范围判断是启动一侧挂上、还可能换的：每次挑矿时现读。 */
    private final Supplier<Campground> campground;
    /** 与主需求共用的两道筛：去建筑档案与在役机器保护区上的格、这次任务允许搜的半径。 */
    private final BiFunction<List<MinableSpot>, String, List<MinableSpot>> outsideBuildings;
    private final ToIntFunction<SourceContext> searchRadius;

    AlongTheWayVeins(ScansMinables minables, ReadsToolRequirements tools, PermissionCheck permission,
            BackpackView backpack, OffhandContents offhand, ReadsItemTags tags, ItemNeeds needs,
            FailedSpots failedSpots, Supplier<Campground> campground,
            BiFunction<List<MinableSpot>, String, List<MinableSpot>> outsideBuildings,
            ToIntFunction<SourceContext> searchRadius) {
        this.minables = minables;
        this.tools = tools;
        this.permission = permission;
        this.backpack = backpack;
        this.offhand = offhand;
        this.tags = tags;
        this.needs = needs;
        this.failedSpots = failedSpots;
        this.campground = campground;
        this.outsideBuildings = outsideBuildings;
        this.searchRadius = searchRadius;
    }

    /** 一趟顺手采下来的账：并进主批次的格子、换过的连锁判断，与收场时要记的那一笔（没采为 null）。 */
    record Merged(List<BlockPos> cells, Predicate<BlockPos> chain, Settlement settlement) {}

    /** 收场时要记的一笔：预算账、取舍结论、结果里"试过的办法"那一句与记账口。 */
    record Settlement(AlongTheWaySpending spending, AlongTheWayMining.Choice choice, String tried,
            TaskRecords records) {}

    /**
     * 把这一趟顺手采的矿并进主批次：现场看得见的候选经取舍判断，划算才加格子、放宽连锁判断；
     * 记账留给收场（ {@link #settlesOnFinish}）——动手时不记，失败重试不再重复记账、
     * 不再各添一条一模一样的「顺路采了」。一处都没采时原样返回主批次。
     *
     * @param chainableOf 给一样想要的东西造连锁挖判断（连锁挖到的格能不能挖）；顺手采的样各造各的
     */
    Merged merge(ItemRequest request, SourceContext context, List<MinableSpot> mainBatch,
            List<BlockPos> baseCells, Predicate<BlockPos> baseChain,
            Function<ItemRequest, Predicate<BlockPos>> chainableOf) {
        Take take = pick(request, context, mainBatch);
        if (take == null) {
            return new Merged(baseCells, baseChain, null);
        }
        List<BlockPos> cells = new ArrayList<>(baseCells);
        cells.addAll(take.cells());
        Predicate<BlockPos> chain = baseChain;
        for (ItemRequest extra : take.wanteds()) {
            chain = chain.or(chainableOf.apply(extra));
        }
        return new Merged(cells, chain,
                new Settlement(take.spending(), take.choice(), take.tried(), context.records()));
    }

    /**
     * 顺手采那一步的收场：整批挖完捡起、这一步收场才算采成，这时把多付的刻记上预算账、
     * 记一句「顺路采了」；没采成（失败收场）不记账，只把试过说出去。同一样的重复尝试合并计数，
     * 不再各添一条一模一样的。
     */
    Action settlesOnFinish(Action inner, Settlement settlement) {
        return new Action() {
            @Override public ActionStatus tick(TickContext tick) {
                ActionStatus status = inner.tick(tick);
                if (status instanceof ActionStatus.Done) settle(settlement, true);
                else if (status instanceof ActionStatus.Failed) settle(settlement, false);
                return status;
            }

            @Override public void pause() { inner.pause(); }
            @Override public void close() { inner.close(); }
            @Override public Interruptibility interruptibility() { return inner.interruptibility(); }
            @Override public String describe() { return inner.describe(); }
        };
    }

    // 一条收场账：采成了才花预算；试过的按样合并计数（记在这次拿东西的预算账里，一次拿东西一本），
    // 同样的原因只说一条（带次数）。
    private void settle(Settlement settlement, boolean mined) {
        if (mined) settlement.spending().spend(settlement.choice().addedTicks());
        if (settlement.records() == null) return;
        int count = settlement.spending().recordTry(settlement.tried());
        settlement.records().attempt(settlement.tried(), settlement.choice().reason()
                + (count > 1 ? "；同样的顺路采这一片共试了 " + count + " 次" : ""));
    }

    /**
     * 挑出这一趟顺手采哪几处：为缺口清单里每一样，在采掘现场里看得见的矿挑一片，
     * 带上挖与换手的折刻、保底产出、占格与耗耐久，连同以后专门补齐它的代价一起交给取舍判断。
     */
    private Take pick(ItemRequest request, SourceContext context, List<MinableSpot> mainBatch) {
        AlongTheWaySpending spending = context.alongTheWay();
        if (spending == null || context.alsoWanted().isEmpty() || mainBatch.isEmpty()) return null;
        String dimension = context.characterAt().dimension();
        String mainBlockType = mainBatch.getFirst().blockType();
        Optional<String> mainRequired = tools.toolRequired(mainBlockType);
        List<AlongTheWayMining.Gap> gaps = new ArrayList<>();
        List<AlongTheWayMining.Batch> batches = new ArrayList<>();
        List<ItemRequest> wanteds = new ArrayList<>();
        List<List<MinableSpot>> slices = new ArrayList<>();
        Integer spareDurability = null;
        Map<String, Integer> spareByBlockType = new LinkedHashMap<>();
        for (ItemRequest extra : context.alsoWanted()) {
            if (extra.wanted().specifier().equals(request.wanted().specifier())) continue;
            List<MinableSpot> seen = sameTripSpots(extra.wanted(), extra.dropsFrom(), context);
            if (seen.isEmpty()) continue;
            List<MinableSpot> slice = SurfaceMiningPolicy.batchOf(seen, extra.count());
            String blockType = slice.getFirst().blockType();
            Optional<String> required = tools.toolRequired(blockType);
            // 缺合用的工具就得另外备一件，不是顺手的事：这一样不顺路采。
            if (required.isPresent() && !CarriedItems.hasToolThatSuffices(backpack, offhand, blockType, tools)) {
                continue;
            }
            int digs = slice.size();
            // 以后专门补齐它的代价：问价不拿，问出多少格按走路尺子折回刻；问不出价是以后怎么补不知道，不参与省时的账。
            Long laterCostTicks = needs.cheapestCost(extra.just(extra.count()), context.permissions(), false)
                    .map(blocks -> Math.round(blocks * AcquisitionCost.ticksPerBlock())).orElse(null);
            gaps.add(new AlongTheWayMining.Gap(extra.wanted().specifier(), extra.wanted().describe(),
                    extra.count(), laterCostTicks));
            // 与主需求要的不是同一把工具时记一次换手（换过去再换回来）。
            batches.add(new AlongTheWayMining.Batch(extra.wanted().describe(), at(slice.getFirst().pos(), dimension),
                    digTicksGuess(digs),
                    required.isPresent() && !required.equals(mainRequired) ? switchTicksGuess() : 0,
                    Map.of(extra.wanted().specifier(), digs), 1, digs));
            wanteds.add(extra);
            slices.add(slice);
            // 顺路挖的格数得装进动手磨的那一件工具扣掉主需求之后剩的耐久里：按第一件够格的工具读
            // （与耐久估算同一把尺子），动手路径没有推演账，读真身。几样候选共用同一种方块（同一把工具）时
            // 主需求要挖的格数只扣一次；顺路各片自己的格数由取舍判断按各批的耐久再核。
            int spare = spareByBlockType.computeIfAbsent(blockType, type ->
                    DiggingDurability.heldToolUsesLeft(backpack, offhand, tools, type, EstimationState.empty())
                            .map(left -> left - request.count()).orElse(0));
            if (spareDurability == null || spare < spareDurability) spareDurability = spare;
        }
        if (gaps.isEmpty()) return null;
        AlongTheWayMining.Choice choice = AlongTheWayMining.choose(context.characterAt(),
                at(mainBatch.getFirst().pos(), dimension), gaps, batches,
                backpack.freeSlots(), spareDurability,
                new AlongTheWayMining.Budget(spending.mainRemainingTicks(), spending.usedTicks()));
        if (choice.taken().isEmpty()) return null;
        List<BlockPos> cells = new ArrayList<>();
        for (List<MinableSpot> slice : slices) {
            for (MinableSpot spot : slice) cells.add(spot.pos());
        }
        StringBuilder tried = new StringBuilder("顺路采了");
        for (int i = 0; i < choice.taken().size(); i++) {
            if (i > 0) tried.append("、");
            tried.append(choice.taken().get(i).describe()).append(" ×")
                    .append(choice.taken().get(i).yield().values().iterator().next());
        }
        return new Take(cells, wanteds, spending, choice, tried.toString());
    }

    /** 一趟顺手采挑中的账：挖的格子、哪几样、预算账、取舍结论与"试过的办法"那一句。 */
    private record Take(List<BlockPos> cells, List<ItemRequest> wanteds, AlongTheWaySpending spending,
            AlongTheWayMining.Choice choice, String tried) {}

    // 与主需求同一套现场筛出来的、这一趟能顺手挖的格：过视线闸（不透视）、去建筑档案与刚失败的格、
    // 避开营地平地、过许可与保护，只留一挖就掉想掉的东西的。
    private List<MinableSpot> sameTripSpots(WantedItem wanted, DropsFrom dropsFrom, SourceContext context) {
        String dimension = context.characterAt().dimension();
        List<MinableSpot> spots = SurfaceMiningPolicy.prioritizeExposed(
                SurfaceMiningPolicy.outsideCampFlatGround(
                        withoutFailed(outsideBuildings.apply(minables.minable(wanted, dropsFrom,
                                context.characterAt(), searchRadius.applyAsInt(context)), dimension), dimension),
                        dimension, campground.get()),
                context.characterAt());
        return PermittedSpots.screen(spots, MinableSpot::pos, MinableSpot::blockType,
                context.permissions(), permission).allowed().stream().filter(spot -> !spot.byChance()).toList();
    }

    // 刚试过做不成的那几格这一阵不挑（与主需求共用同一份账，不另写一遍）。
    private List<MinableSpot> withoutFailed(List<MinableSpot> spots, String dimension) {
        return spots.stream().filter(spot -> !failedSpots.recent(dimension, spot.pos())).toList();
    }

    private static WorldPosition at(BlockPos pos, String dimension) {
        return new WorldPosition(pos.getX(), pos.getY(), pos.getZ(), dimension);
    }
}
