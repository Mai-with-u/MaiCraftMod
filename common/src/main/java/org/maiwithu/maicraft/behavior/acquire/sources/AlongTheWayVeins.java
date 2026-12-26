// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.sources;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.BiFunction;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntFunction;
import java.util.function.Predicate;
import java.util.function.ToIntFunction;

import net.minecraft.core.BlockPos;

import org.maiwithu.maicraft.behavior.acquire.cook.ReadsToolRequirements;
import org.maiwithu.maicraft.behavior.acquire.engine.AlongTheWayMining;
import org.maiwithu.maicraft.behavior.acquire.engine.CarriedItems;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemNeeds;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemNeeds.PriceQuote;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.behavior.acquire.OffhandContents;
import org.maiwithu.maicraft.behavior.acquire.ReadsItemTags;
import org.maiwithu.maicraft.behavior.acquire.field.DropsFrom;
import org.maiwithu.maicraft.behavior.acquire.mining.DiggingDurability;
import org.maiwithu.maicraft.behavior.acquire.mining.MinableSpot;
import org.maiwithu.maicraft.behavior.acquire.mining.PermittedSpots;
import org.maiwithu.maicraft.behavior.acquire.mining.ScansMinables;
import org.maiwithu.maicraft.behavior.acquire.mining.SurfaceMiningPolicy;
import org.maiwithu.maicraft.behavior.acquire.spi.AcquisitionCost;
import org.maiwithu.maicraft.behavior.acquire.spi.AlongTheWaySpending;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceContext;
import org.maiwithu.maicraft.behavior.acquire.spi.WantedItem;
import org.maiwithu.maicraft.behavior.experience.AttemptCollector;
import org.maiwithu.maicraft.behavior.experience.AttemptEnd;
import org.maiwithu.maicraft.behavior.experience.AttemptKey;
import org.maiwithu.maicraft.behavior.experience.AttemptTracker;
import org.maiwithu.maicraft.behavior.experience.CostAmount;
import org.maiwithu.maicraft.behavior.experience.CostPart;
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
    /** 与主需求共用的现场筛：去建筑档案与在役机器保护区、刚失败的格、营地平地，再按露头与远近排。 */
    private final BiFunction<List<MinableSpot>, SourceContext, List<MinableSpot>> siteScreen;
    private final ToIntFunction<SourceContext> searchRadius;
    private final AttemptCollector attempts;

    AlongTheWayVeins(ScansMinables minables, ReadsToolRequirements tools,
            PermissionCheck permission,
            BackpackView backpack, OffhandContents offhand, ReadsItemTags tags, ItemNeeds needs,
            BiFunction<List<MinableSpot>, SourceContext, List<MinableSpot>> siteScreen,
            ToIntFunction<SourceContext> searchRadius, AttemptCollector attempts) {
        this.minables = minables;
        this.tools = tools;
        this.permission = permission;
        this.backpack = backpack;
        this.offhand = offhand;
        this.tags = tags;
        this.needs = needs;
        this.siteScreen = siteScreen;
        this.searchRadius = searchRadius;
        this.attempts = attempts;
    }

    /** 一趟顺手采下来的账：并进主批次的格子、换过的连锁判断，与收场时要记的那一笔（没采为 null）。 */
    record Merged(List<BlockPos> cells, Predicate<BlockPos> chain, Settlement settlement) {
        // 失败记忆会过期，只在这次动手里额外记下跳过的格子，供收场说明原因。
        Consumer<BlockPos> trackSkipped(Consumer<BlockPos> note) {
            if (settlement == null) return note;
            return cell -> {
                settlement.skipped().add(cell.immutable());
                note.accept(cell);
            };
        }
    }

    /** 收场时要记的一笔：预算账、取舍结论、选中的各片（收场时核对净新增）与记账口。 */
    record Settlement(AlongTheWaySpending spending, AlongTheWayMining.Choice choice, List<Candidate> taken,
            Set<BlockPos> skipped, TaskRecords records, String dimension, WorldPosition here, String mainItem) {}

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
        // 顺路采完接着挖主矿，收场时落在主任务一侧，和报价的终点一致。
        List<BlockPos> cells = new ArrayList<>(take.cells());
        cells.addAll(baseCells);
        Predicate<BlockPos> chain = baseChain;
        for (ItemRequest extra : take.wanteds()) {
            chain = chain.or(chainableOf.apply(extra));
        }
        return new Merged(cells, chain, new Settlement(take.spending(), take.choice(), take.taken(),
                new HashSet<>(), context.records(),
                context.characterAt() == null || context.characterAt().dimension() == null
                        ? "unknown" : context.characterAt().dimension(),
                context.characterAt(), request.wanted().specifier()));
    }

    /**
     * 顺手采那一步的收场：整批挖完捡起、这一步收场才算采成，这时把多付的刻记上预算账、
     * 按净新增记一句「顺路采了」；没采成（失败收场）不记账，按实绩把试过说出去。
     * 同一样的重复尝试合并计数，不再各添一条一模一样的。
     */
    Action settlesOnFinish(Action inner, Settlement settlement) {
        return new Action() {
            private Map<String, Integer> before;
            private ActionStatus end;
            private boolean interrupted;
            private AttemptTracker attempt;
            private long ticks;
            private long lastTick = -1;

            @Override public ActionStatus tick(TickContext tick) {
                if (end != null) return end;
                lastTick = tick.gameTick();
                if (attempt == null) {
                    attempt = beginAttempt(settlement, tick.gameTick());
                }
                ticks++;
                if (attempt != null) attempt.advance(tick.gameTick(), true);
                // 备工具结束后再清点。暂停前后的背包可能还受别的动作影响，只报这段时间的变化。
                if (before == null && settlement.records() != null) before = CarriedItems.byItem(backpack, offhand);
                ActionStatus status = inner.tick(tick);
                if (status instanceof ActionStatus.Done || status instanceof ActionStatus.Failed) {
                    end = status;
                    boolean done = status instanceof ActionStatus.Done;
                    if (attempt != null) {
                        AttemptEnd outcome = done ? AttemptEnd.DONE : AttemptEnd.BLOCKED;
                        String failure = done ? "" : status instanceof ActionStatus.Failed failed
                                ? failed.problem().kind().name() : "failed";
                        attempt.finish(Math.max(lastTick, 0), CostAmount.time(ticks), outcome, failure);
                        attempt = null;
                    }
                    if (done) settlement.spending().spend(settlement.choice().addedTicks());
                    if (before != null) {
                        recordHarvest(settlement, CarriedItems.gainedSince(before, backpack, offhand), done && !interrupted);
                    }
                }
                return status;
            }

            @Override public void pause() {
                interrupted = true;
                inner.pause();
            }
            @Override public void close() {
                // 中途撤单仍留下一次未完成记录，不能把这段花费当作成功节省，也不重复结算。
                if (attempt != null) {
                    attempt.finish(lastTick, CostAmount.time(ticks), AttemptEnd.CANCELLED, "closed");
                    attempt = null;
                }
                inner.close();
            }
            @Override public Interruptibility interruptibility() { return inner.interruptibility(); }
            @Override public String describe() { return inner.describe(); }
        };
    }

    private AttemptTracker beginAttempt(Settlement settlement, long gameTick) {
        WorldPosition here = settlement.here();
        String area = here == null ? "" : Math.floorDiv(here.x(), 64) + "/" + Math.floorDiv(here.z(), 64);
        var key = new AttemptKey(settlement.dimension(), "along_way", "merge/" + settlement.mainItem(),
                "auto", area);
        AttemptTracker tracker = attempts.begin("", "", key, settlement.choice().addedTicks(), gameTick);
        if (tracker.active()) {
            tracker.attributable(false);
            tracker.successor("missing_return_anchor");
            tracker.unknown(CostPart.HP, CostPart.HUNGER, CostPart.WEAR, CostPart.ITEMS);
            tracker.anchor(here);
        }
        return tracker;
    }

    // 一格可能掉多件，方块消失也可能一件没捡到。同一掉落物能匹配多种需要时只报一遍。
    private void recordHarvest(Settlement settlement, Map<String, Integer> gains, boolean completedTogether) {
        List<String> dug = new ArrayList<>();
        List<String> details = new ArrayList<>();
        Set<String> counted = new HashSet<>();
        for (Candidate candidate : settlement.taken()) {
            int total = candidate.spots().size();
            int failed = 0;
            int gained = 0;
            for (MinableSpot spot : candidate.spots()) {
                if (settlement.skipped().contains(spot.pos())) failed++;
                if (counted.add(spot.droppedItem())) gained += gains.getOrDefault(spot.droppedItem(), 0);
            }
            String describe = candidate.request().wanted().describe();
            String note = failed == 0 ? "" : failed == 1 ? "（有一格没挖下来）" : "（有 " + failed + " 格没挖下来）";
            if (failed == total) {
                details.add("想顺路采 " + describe + "，" + total + " 格都没挖下来");
            } else if (gained > 0) {
                dug.add(describe + " ×" + gained + note);
            } else {
                details.add("想顺路采 " + describe + "，没确认额外收获" + note);
            }
        }
        String prefix = completedTogether ? "顺路采了" : "顺路采集期间身上新增";
        if (!dug.isEmpty()) details.addFirst(prefix + String.join("、", dug));
        String tried = String.join("；", details);
        int count = settlement.spending().recordTry(tried);
        settlement.records().attempt(tried, "出发前估算：" + settlement.choice().reason()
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
        // 主任务要挖的格不再拿来报顺路产出，物品名和标签重叠时也只挖一遍。
        Set<BlockPos> mainCells = new HashSet<>();
        for (var spot : mainBatch) mainCells.add(spot.pos());
        String mainBlockType = mainBatch.getFirst().blockType();
        Optional<String> mainRequired = tools.toolRequired(mainBlockType);
        List<AlongTheWayMining.Gap> gaps = new ArrayList<>();
        Map<AlongTheWayMining.Batch, Candidate> candidates = new LinkedHashMap<>();
        Integer spareDurability = null;
        Map<String, Integer> spareByBlockType = new LinkedHashMap<>();
        List<ItemRequest> ordered = context.alsoWanted().subList(0, context.orderGapCount());
        for (ItemRequest extra : context.alsoWanted()) {
            if (extra.wanted().specifier().equals(request.wanted().specifier())) continue;
            List<MinableSpot> seen = sameTripSpots(extra.wanted(), extra.dropsFrom(), context).stream()
                    .filter(spot -> !mainCells.contains(spot.pos())).toList();
            if (seen.isEmpty()) continue;
            List<MinableSpot> slice = SurfaceMiningPolicy.batchOf(seen, extra.count());
            String blockType = slice.getFirst().blockType();
            Optional<String> required = tools.toolRequired(blockType);
            // 缺合用的工具就得另外备一件，不是顺手的事：这一样不顺路采。
            if (required.isPresent() && !CarriedItems.hasToolThatSuffices(backpack, offhand, blockType, tools)) {
                continue;
            }
            int digs = slice.size();
            gaps.add(priceGap(extra, context, ordered.contains(extra)));
            // 与主需求要的不是同一把工具时记一次换手（换过去再换回来）。
            AlongTheWayMining.Batch batch = new AlongTheWayMining.Batch(extra.wanted().describe(), at(slice.getFirst().pos(), dimension),
                    digTicksGuess(digs),
                    required.isPresent() && !required.equals(mainRequired) ? switchTicksGuess() : 0,
                    Map.of(extra.wanted().specifier(), digs), 1, digs,
                    slice.stream().map(spot -> at(spot.pos(), dimension)).toList());
            // 批次按内容等价去重：两样缺口要的东西、挖的格、位置完全相同时只留一份，不然取舍判断会
            // 把同一片矿算成两批（挖两遍、耗两份耐久）。缺口清单里真出现两份一样的要货时，采一次就够了，
            // 多余的一份下一轮清点自然还在缺口里，不会因为这里合并而漏记。
            candidates.putIfAbsent(batch, new Candidate(extra, slice));
            // 顺路挖的格数得装进动手磨的那一件工具扣掉主需求之后剩的耐久里：按第一件够格的工具读
            // （与耐久估算同一把尺子），动手路径没有推演账，读真身。几样候选共用同一种方块（同一把工具）时
            // 主需求要挖的格数只扣一次；顺路各片自己的格数由取舍判断按各批的耐久再核。
            int spare = spareByBlockType.computeIfAbsent(blockType, type ->
                    DiggingDurability.heldToolUsesLeft(backpack, offhand, tools, type, EstimationState.empty())
                            .map(left -> left - request.count()).orElse(0));
            if (spareDurability == null || spare < spareDurability) spareDurability = spare;
        }
        if (gaps.isEmpty()) return null;
        includeOtherStops(gaps, ordered, context);
        AlongTheWayMining.Choice choice = AlongTheWayMining.choose(context.characterAt(),
                at(mainBatch.getFirst().pos(), dimension), gaps, List.copyOf(candidates.keySet()),
                backpack.freeSlots(), spareDurability,
                new AlongTheWayMining.Budget(spending.mainRemainingTicks(), spending.usedTicks()));
        if (choice.taken().isEmpty()) return null;
        List<BlockPos> cells = new ArrayList<>();
        // 只有选中的矿才占了预算。要挖的格和允许连锁的掉落物都从同一批取；
        // 收场时用选中各片的掉落物核对背包的实际变化。
        List<Candidate> taken = new ArrayList<>();
        for (AlongTheWayMining.Batch batch : choice.taken()) {
            Candidate candidate = candidates.get(batch);
            taken.add(candidate);
            for (MinableSpot spot : candidate.spots()) cells.add(spot.pos());
        }
        List<ItemRequest> wanteds = taken.stream().map(Candidate::request).toList();
        return new Take(cells, wanteds, spending, choice, taken);
    }

    // 预留不是这张单子里可以顺手从箱子取的物品，不把它与同单物品合成一趟。
    private AlongTheWayMining.Gap priceGap(ItemRequest extra, SourceContext context, boolean ordered) {
        PriceQuote quote = needs.priceOf(extra, context.permissions(), false);
        Long total = quote.cost().map(blocks -> Math.round(blocks * AcquisitionCost.ticksPerBlock())).orElse(null);
        var box = ordered ? quote.stockedContainer() : null;
        return new AlongTheWayMining.Gap(extra.wanted().specifier(), extra.wanted().describe(), extra.count(),
                total, box == null ? null : box.at(),
                box == null ? 0 : Math.round(box.cost().distanceBlocks() * AcquisitionCost.ticksPerBlock()));
    }

    // 即使看不见另一种矿，只要还得去同一只箱子取那样东西，这段路就没有省下来。
    private void includeOtherStops(List<AlongTheWayMining.Gap> gaps, List<ItemRequest> ordered,
            SourceContext context) {
        Set<WorldPosition> stops = new HashSet<>();
        Set<String> priced = new HashSet<>();
        for (var gap : gaps) {
            priced.add(gap.item());
            if (gap.container() != null) stops.add(gap.container());
        }
        if (stops.isEmpty() || ordered.size() < 2) return;
        for (ItemRequest extra : ordered) {
            if (!priced.add(extra.wanted().specifier())) continue;
            var other = priceGap(extra, context, true);
            if (stops.contains(other.container())) gaps.add(other);
        }
    }

    /** 参与取舍比较的一片候选矿和它要补的缺口，选中后靠它取回现场格子。 */
    private record Candidate(ItemRequest request, List<MinableSpot> spots) {}

    /** 一趟顺手采挑中的账：挖的格子、哪几样、预算账、取舍结论与选中的各片。 */
    private record Take(List<BlockPos> cells, List<ItemRequest> wanteds, AlongTheWaySpending spending,
            AlongTheWayMining.Choice choice, List<Candidate> taken) {}

    // 与主需求同一套现场筛出来的、这一趟能顺手挖的格：过视线闸（不透视），建筑保护、刚失败的格、
    // 营地平地与排序走共用的一份现场筛，再过许可，只留一挖就掉想掉的东西的。
    private List<MinableSpot> sameTripSpots(WantedItem wanted, DropsFrom dropsFrom, SourceContext context) {
        List<MinableSpot> spots = siteScreen.apply(minables.minable(wanted, dropsFrom,
                context.characterAt(), searchRadius.applyAsInt(context)), context);
        return PermittedSpots.screen(spots, MinableSpot::pos, MinableSpot::blockType,
                context.permissions(), permission).allowed().stream().filter(spot -> !spot.byChance()).toList();
    }

    private static WorldPosition at(BlockPos pos, String dimension) {
        return new WorldPosition(pos.getX(), pos.getY(), pos.getZ(), dimension);
    }
}
