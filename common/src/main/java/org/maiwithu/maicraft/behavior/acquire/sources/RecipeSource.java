// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.sources;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import org.maiwithu.maicraft.behavior.acquire.spi.AcquisitionCost;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemNeeds;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemSource;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceContext;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceQuote;
import org.maiwithu.maicraft.behavior.permission.PermissionCheck;
import org.maiwithu.maicraft.behavior.worldmemory.MemoryRecord;
import org.maiwithu.maicraft.behavior.worldmemory.WorldMemory;
import org.maiwithu.maicraft.game.player.BackpackView;
import org.maiwithu.maicraft.game.player.GearSlotName;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.ability.EstimationState;
import org.maiwithu.maicraft.kernel.ability.GoalEstimate;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.Interruptibility;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.behavior.acquire.spi.AcquireVia;
import org.maiwithu.maicraft.behavior.acquire.spi.WantedItem;
import org.maiwithu.maicraft.behavior.acquire.spi.StepwiseActions;
import org.maiwithu.maicraft.behavior.acquire.sources.RecipeShortfall;
import org.maiwithu.maicraft.behavior.acquire.ReadsItemTags;
import org.maiwithu.maicraft.behavior.acquire.OffhandContents;
import org.maiwithu.maicraft.behavior.acquire.engine.MaterialPreference;
import org.maiwithu.maicraft.behavior.acquire.sources.LooksBeforeChoosing;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.sources.IngredientChoice;
import org.maiwithu.maicraft.behavior.acquire.engine.CarriedItems;
import org.maiwithu.maicraft.behavior.acquire.cook.WorkstationRecipe;
import org.maiwithu.maicraft.behavior.acquire.cook.FurnacesLeftCooking;
import org.maiwithu.maicraft.behavior.acquire.cook.LeftCooking;
import org.maiwithu.maicraft.behavior.acquire.sources.TakesBackPlacedStation;
import org.maiwithu.maicraft.behavior.acquire.sources.StationFallbacks;
import org.maiwithu.maicraft.behavior.acquire.cook.SetsUpWorkstation;
import org.maiwithu.maicraft.behavior.acquire.sources.RememberedStations;
import org.maiwithu.maicraft.behavior.acquire.cook.RecipeRuns;
import org.maiwithu.maicraft.behavior.acquire.cook.ReadsRecipes;
import org.maiwithu.maicraft.behavior.acquire.cook.ReadsFuels;

/**
 * 做出来的来源：合成、烧炼、石切台同走一条路——配方从世界真实的配方管理器读（含模组配方），
 * 设施从世界记忆里记过的工作站里找（用过一台才会记得一台）。原料缺多少、烧炼要多少燃料，
 * 递归回到拿到物品的引擎去弄，用途标签写清是为谁备的，备完了去设施上动手做。
 *
 * <p>备料弄不全不白跑：某样原料弄不来，先把身上的料够做的件数做掉（要 16 根火把、木炭只够 8 根，就先做 8 根），
 * 引擎按拿到几件、还差几件报部分完成，弄不来的原因一并交代；身上的料连一份都不够才以备料的原因失败。
 * 某样原料弄不来、身上连一份的量都没有时当场放弃这个做法，不再去弄其余原料（没有羊毛就不去砍做床板的木头）。
 * 一格收好几样的原料（给床换颜色要"别的颜色的任一张床"）身上有哪样用哪样，缺了挑最省的那样去弄。
 * 附近没有工作台、石切台、锻造台时就地摆一台，做完就挖回背包；熔炉放下就留着。obtain 这一场一炉要烧很久时
 * 装好炉就走，回来再要同一样东西时先回留着烧的那台取，不先去备料，取完还缺的下一轮再按还差多少备。
 * 锻造台上要升级的那件背包里没有、身上正穿着时，先脱下来再升级（见 {@link TakesOffWornGear}）。
 */
public final class RecipeSource implements ItemSource {

    /** 找工作站的半径：再远就不算顺手，宁可去采原料。 */
    public static final int SEARCH_RADIUS_BLOCKS = 64;
    /**
     * 记得的工作台比这远就不跑过去了：一张工作台只要四块木板，玩家会就地再摆一张，
     * 不会为做一把镐子走回几十格外的老地方（路上还要搭路、绕悬崖）。熔炉、石切台造价高，照旧走过去用。
     */
    public static final int HANDY_CRAFTING_TABLE_BLOCKS = 16;

    /** 失败降级时最多挨个试几种做法：木板十来种木头，再多也不一直试下去。 */
    private static final int MAX_VARIANTS = 12;
    /** 一趟最多做几份：分批做，料不够时中间件和最后一步交替用料，不把共用的料先全做成中间件。 */
    static final int MAX_CRAFTS_PER_RUN = 16;
    /** 烧炼一趟最多烧几份：一炉，投入口一格放得下一组。 */
    static final int COOKS_PER_RUN = 64;
    /** 现做时身上每缺一件原料报价加几格（和"说不准有没有"同一把尺子）：野外现成的床先拆回来，不先打三只羊做一张。 */
    public static final double SHORTFALL_BLOCKS_PER_ITEM = 32;
    /** 候选配方很多（如含数十种木头的抽屉标签）时，先按本地缺料与偏好初筛，最多对前这么多种逐条远端问价，防单刻卡顿。 */
    private static final int MAX_PRICED_CANDIDATES = 24;

    private final Set<WorkstationRecipe.Kind> kinds;
    private final ReadsRecipes recipes;
    private final WorldMemory memory;
    /** 烧炼要备的燃料：身上能烧的够不够、不够时备木板还是煤。 */
    private final FuelShortfall fuel;
    private final RecipeRuns runs;
    private final BackpackView backpack;
    private final OffhandContents offhand;
    private final ReadsItemTags tags;
    private final ItemNeeds needs;
    /** 就地摆工作站的接口；没接上时附近没有设施就如实说没有，不放。 */
    private final SetsUpWorkstation placer;
    /** 锻造台上要升级的那件只穿在身上时先脱下来；没接上时不碰身上穿的。 */
    private final TakesOffWornGear worn;
    private final PermissionCheck permission;
    /** 可以互换的原料怎么数、缺了去弄哪一样。 */
    private final IngredientChoice choice;
    /** 记得的工作站：挑哪台、烧炉子正忙时换哪几台。 */
    private final RememberedStations stations;
    /** 点名的配方（obtain 的 recipe 参数）：硬选择找那一条，走不成说清卡在哪层。 */
    private final NamedRecipe named;
    /** 装炉就走留下的那几台：回来再要同一样东西时先回那台；没接上时从来没留下过。 */
    private FurnacesLeftCooking leftCooking = new FurnacesLeftCooking(FurnacesLeftCooking.SetsTimers.NONE);
    /** 拿东西的引擎此刻在推进的那一串请求（外层在前）；没接上为空串。 */
    private Supplier<List<ItemRequest>> chain = List::of;
    /** 做法不拿来当原料的那段外层（外层在前，到最近一次备工具为止）；没单独接上时整串都算。 */
    private Supplier<List<ItemRequest>> outerWanted = () -> chain.get();
    /**
     * 正在给一批做法算材料可得性：算它要向引擎问价，引擎会回来问本来源自己的报价，
     * 里层那一次不再算可得性、也不再划掉原料拿不到的做法，按配方注册顺序直接给出去，
     * 免得两条做法互相问价问个没完。只在当前线程的依次推进里用，进出成对。
     */
    private boolean pricingIngredients;

    /** 只做给定几种配方的来源：合成一条路（含石切台），烧炼一条路，锻造台一条路，分开登记才分得开 via。 */
    public RecipeSource(Set<WorkstationRecipe.Kind> kinds, ReadsRecipes recipes, WorldMemory memory, ReadsFuels fuels,
            RecipeRuns runs, BackpackView backpack, OffhandContents offhand, ReadsItemTags tags, ItemNeeds needs,
            SetsUpWorkstation placer, PermissionCheck permission, TakesOffWornGear worn) {
        if (kinds.isEmpty()) throw new IllegalArgumentException("来源至少要认一种配方");
        this.kinds = Set.copyOf(kinds);
        this.recipes = recipes;
        this.memory = memory;
        this.fuel = new FuelShortfall(backpack, fuels, tags);
        this.runs = runs;
        this.backpack = backpack;
        this.offhand = offhand;
        this.tags = tags;
        this.needs = needs;
        this.choice = new IngredientChoice(backpack, offhand, tags, needs);
        this.placer = placer;
        this.permission = permission;
        this.worn = worn;
        this.stations = new RememberedStations(memory, placer, SEARCH_RADIUS_BLOCKS);
        this.named = new NamedRecipe(recipes, this.kinds, this.stations);
    }

    /** 不碰身上穿的：合成、烧炼两条路用不上脱盔甲。 */
    public RecipeSource(Set<WorkstationRecipe.Kind> kinds, ReadsRecipes recipes, WorldMemory memory, ReadsFuels fuels,
            RecipeRuns runs, BackpackView backpack, OffhandContents offhand, ReadsItemTags tags, ItemNeeds needs,
            SetsUpWorkstation placer, PermissionCheck permission) {
        this(kinds, recipes, memory, fuels, runs, backpack, offhand, tags, needs, placer, permission, null);
    }

    /** 认所有种类配方、不就地摆设施的来源：就地摆放与种类分路接入前的老写法。 */
    public RecipeSource(ReadsRecipes recipes, WorldMemory memory, ReadsFuels fuels, RecipeRuns runs,
            BackpackView backpack, OffhandContents offhand, ReadsItemTags tags, ItemNeeds needs) {
        this(Set.of(WorkstationRecipe.Kind.CRAFTING, WorkstationRecipe.Kind.SMELTING, WorkstationRecipe.Kind.BLASTING,
                        WorkstationRecipe.Kind.SMOKING, WorkstationRecipe.Kind.STONECUTTING),
                recipes, memory, fuels, runs, backpack, offhand, tags, needs, null, null);
    }

    @Override public String describe() {
        if (smithingOnly()) return "锻造台上升级";
        return kinds.contains(WorkstationRecipe.Kind.SMELTING) && !kinds.contains(WorkstationRecipe.Kind.CRAFTING)
                ? "烧炼" : "自己做";
    }

    // 只认锻造台的那一份：途径与说法都单独一条。
    private boolean smithingOnly() {
        return kinds.equals(Set.of(WorkstationRecipe.Kind.SMITHING));
    }

    /** 接上拿东西的引擎：它此刻在推进的那一串请求，备料时不把外层正要的东西当原料用掉。 */
    public void watchChain(Supplier<List<ItemRequest>> chain) {
        this.chain = Objects.requireNonNull(chain, "chain");
    }

    /**
     * 接上拿东西的引擎：整串用来挑偏好的材料；做法不拿来当原料的只看 outerWanted 那一段（到最近一次备工具为止），
     * 为做一把工具可以花掉更外层正在拿的东西。
     */
    public void watchChain(Supplier<List<ItemRequest>> chain, Supplier<List<ItemRequest>> outerWanted) {
        watchChain(chain);
        this.outerWanted = Objects.requireNonNull(outerWanted, "outerWanted");
    }

    /** 接上装炉就走留下的那几台：和烧炉子的动作记的是同一份。 */
    public void watchLeftCooking(FurnacesLeftCooking leftCooking) {
        this.leftCooking = Objects.requireNonNull(leftCooking, "leftCooking");
    }

    @Override public AcquireVia via() {
        if (smithingOnly()) return AcquireVia.SMITH;
        return kinds.contains(WorkstationRecipe.Kind.CRAFTING) ? AcquireVia.CRAFT : AcquireVia.SMELT;
    }

    @Override public SourceQuote quote(ItemRequest request, SourceContext context) {
        Ranked ranked = ranked(request, context);
        if (ranked.candidates().isEmpty()) {
            return new SourceQuote.Unavailable(describe(), emptyReason(request, context));
        }
        // 有的原料还没看清现场（方块没扫完），材料可得性排不出先后：答还在看现场让引擎等一等再问，
        // 不按配方注册顺序捡一个就定——眼前满林的树还没看全，就挑了"记得的深箱"那条做法。
        if (ranked.stillLooking()) {
            return new SourceQuote.NotYet(describe(), "有做出" + request.wanted().describe()
                    + "的做法，但有的原料附近的方块还没扫完，这一刻排不出先做哪种");
        }
        // 装炉就走留下的那一炉还在烧：回来按那条配方、那台炉子报价，不先去备料，缺的原料不加价。
        WorkstationRecipe recipe = ranked.candidates().stream()
                .filter(candidate -> leftFor(candidate, context).isPresent()
                        || RecipeEstimateChanges.projectedCook(candidate, context).isPresent())
                .findFirst().orElse(ranked.candidates().getFirst());
        Optional<LeftCooking> back = leftFor(recipe, context);
        if (back.isPresent()) {
            return new SourceQuote.Offer(describe(), request.count(),
                    new AcquisitionCost(RememberedStations.distance(back.get().furnace(), context.characterAt()),
                            6 + recipe.ingredients().size())
                            .withWait(RecipeEstimateChanges.cookTicks(recipe, recipe.timesFor(request.count()))),
                    "回 " + back.get().where() + " 的" + recipe.kind().displayName() + "取留着烧的那一炉", recipe.id())
                    .at(back.get().furnace());
        }
        Optional<EstimationState.Station> projectedCook = RecipeEstimateChanges.projectedCook(recipe, context);
        if (projectedCook.isPresent()) {
            return RecipeEstimateChanges.retrievalOffer(describe(), recipe, request, projectedCook.get(), context);
        }
        // 身上缺几件原料就把先去弄它们的麻烦算进报价：缺料的做法排在现成的、近的来路后面。
        double shortfall = missingFor(recipe, request.count()) * SHORTFALL_BLOCKS_PER_ITEM;
        // 摆得进 2×2 的合成在背包合成格里做：不用找工作台，也不用先摆一个，新世界开局做木板、工作台就靠它。
        if (inInventory(recipe)) {
            return new SourceQuote.Offer(describe(), request.count(),
                    new AcquisitionCost(0, 4 + recipe.ingredients().size(), shortfall),
                    "在背包的合成格里做，不用工作台", recipe.id())
                    .at(context.characterAt());
        }
        Optional<WorldPosition> station = stationAt(recipe.kind(), context);
        if (station.isEmpty()) {
            return placementQuote(recipe, request.count(), context, shortfall);
        }
        int times = recipe.timesFor(request.count());
        return new SourceQuote.Offer(describe(), request.count(),
                new AcquisitionCost(RememberedStations.distance(station.get(), context.characterAt()),
                        6 + recipe.ingredients().size(), shortfall)
                        .withWait(RecipeEstimateChanges.waitTicks(recipe, times, context)),
                RecipeEstimateChanges.riskNote(recipe, times, context), recipe.id())
                .at(station.get());
    }

    // 一条能走的做法都没有时的说明：配方本来有（也不反噬要的东西）、但缺的原料都被确认拿不到的，
    // 直说配方原料无从取得，不再含糊成"没有配方"；其余照旧说没有做法的原因（游戏里没有配方、或没记得设施）。
    private String emptyReason(ItemRequest request, SourceContext context) {
        if (request.designatesRecipe()) return named.unavailableReason(request.wanted(), request.recipe());
        List<WorkstationRecipe> withoutRecipe = recipes.recipesProducing(request.wanted()).stream()
                .filter(recipe -> kinds.contains(recipe.kind()))
                .filter(recipe -> recipe.kind().placeable() || findStation(recipe.kind(), context).isPresent())
                .filter(recipe -> !choice.eatsWhatIsWanted(recipe, request.wanted()))
                .filter(recipe -> !consumesOuterWanted(recipe, request))
                .toList();
        if (!withoutRecipe.isEmpty()
                && withoutRecipe.stream().allMatch(recipe -> ingredientsAllUnobtainable(recipe, request))) {
            return "有做出" + request.wanted().describe() + "的配方，但配方原料无从取得，一条也做不了";
        }
        return StationFallbacks.noRecipeReason(request.wanted(), recipes.recipesProducing(request.wanted()), kinds);
    }

    // 估算时问：照报价挑中的那条配方做够件数，身上还缺的原料逐样列出（挑哪一样和动手备料时一样），
    // 烧炼再加上身上不够时要去弄的燃料。工作台、熔炉这类就地摆的设施不列：报价的说明里已经写着要摆一个。
    @Override public List<ItemRequest> missingIngredients(ItemRequest request, SourceQuote.Offer offer, SourceContext context) {
        return missingIngredients(request, offer, context, EstimationState.empty());
    }

    // 带前面步骤推演的估算：推演里已经备好的原料不再要，会被前面步骤用掉的照实补上。
    @Override public List<ItemRequest> missingIngredients(ItemRequest request, SourceQuote.Offer offer,
            SourceContext context, EstimationState before) {
        Optional<WorkstationRecipe> recipe = ranked(request, context).candidates().stream().filter(candidate -> candidate.id().equals(offer.hint())).findFirst();
        if (recipe.isEmpty()) return List.of();
        // 回留着烧的那台取：不先去备料，没有要先去弄的。
        if (leftFor(recipe.get(), context).isPresent()
                || RecipeEstimateChanges.projectedCook(recipe.get(), context).isPresent()) return List.of();
        int times = recipe.get().timesFor(request.count());
        List<ItemRequest> missing = new ArrayList<>(new RecipeShortfall(recipe.get(), context, choice, needs, backpack,
                offhand, tags, this::pick).stillMissing(times, before));
        if (recipe.get().kind().cooks()) fuel.need(recipe.get(), times)
                .flatMap(needed -> ProjectedStock.reduce(needed, before, tags)).ifPresent(missing::add);
        if (!inInventory(recipe.get()) && stationAt(recipe.get().kind(), context).isEmpty()) {
            RecipeEstimateChanges.stationToBring(recipe.get().kind(), CarriedItems.matching(backpack, offhand,
                    WantedItem.ofItem(recipe.get().kind().blockType()), tags), before, tags).ifPresent(missing::add);
        }
        // 锻造台上要升级的那件穿在身上：动手时脱下来用，不算还要去弄的。
        List<GearSlotName> wornSlots = wornToTakeOff(recipe.get(), times);
        return wornSlots.isEmpty() ? missing : worn.notWorn(missing, wornSlots);
    }

    // 估算时问这一步做完推演账的净变化：按挑中的配方批量结算成品与整份原料，回留炉只多成品。
    @Override public Optional<Map<String, Long>> estimatedStockChanges(ItemRequest request, SourceQuote.Offer offer,
            SourceContext context) {
        return RecipeEstimateChanges.changes(ranked(request, context).candidates(), offer.hint(), request.count(),
                found -> leftFor(found, context).isPresent()
                        || RecipeEstimateChanges.projectedCook(found, context).isPresent(),
                // 背包合成不用工作台，临时工作台用完收回，只有新放下留在世界里的炉子才占用库存。
                found -> found.kind().cooks() && leftFor(found, context).isEmpty()
                        && stationAt(found.kind(), context).isEmpty(),
                found -> leftFor(found, context).isEmpty()
                        && RecipeEstimateChanges.projectedCook(found, context).isEmpty()
                        && RecipeEstimateChanges.leavesCooking(found, found.timesFor(request.count()), context));
    }

    // 估算时问这一步会把哪台设施留在世界：就地放下的熔炉这类，位置记在推演里供后面步骤复用。
    @Override public List<EstimationState.Station> estimatedStations(ItemRequest request, SourceQuote.Offer offer,
            SourceContext context) {
        long stepTicks = Math.round(offer.cost().workBlocks() / GoalEstimate.BLOCKS_PER_SECOND * 20);
        return RecipeEstimateChanges.afterStations(ranked(request, context).candidates(), offer.hint(),
                request.count(), context, stepTicks, found -> leftFor(found, context).isPresent(),
                kind -> stationAt(kind, context));
    }

    @Override public Optional<Action> begin(ItemRequest request, SourceQuote.Offer offer, SourceContext context) {
        List<WorkstationRecipe> candidates = ranked(request, context).candidates();
        WorkstationRecipe recipe = candidates.stream()
                .filter(candidate -> candidate.id().equals(offer.hint()))
                .findFirst()
                .orElse(null);
        if (recipe == null) {
            // 报价时还在、动手时查不到了：交回空，由引擎换路。
            return Optional.empty();
        }
        // 锻造台上要升级的那件背包里没有、身上正穿着：先脱下来放进背包，再按背包里现在的东西排做法、备料、动手，
        // 不然备料会去另做一件（钻石胸甲要八颗钻石），身上那件原样穿着。
        List<GearSlotName> wornSlots = wornToTakeOff(recipe, Math.min(recipe.timesFor(request.count()),
                MAX_CRAFTS_PER_RUN));
        if (!wornSlots.isEmpty()) {
            // 脱下 → 升级 → 穿回原来那一格：升级好的是配方产出的那件。
            return Optional.of(worn.thenRun(wornSlots, recipe.result().itemId(), context.records(), () -> {
                List<WorkstationRecipe> now = ranked(request, context).candidates();
                WorkstationRecipe same = now.stream().filter(candidate -> candidate.id().equals(recipe.id()))
                        .findFirst().orElse(recipe);
                return run(variantsFor(same, now), request, context);
            }));
        }
        // 回留着烧的那台取、或报价许过的"正等着烧完回那台取"：就按那条配方，不换别的做法。
        if (leftFor(recipe, context).isPresent() || RecipeEstimateChanges.projectedCook(recipe, context).isPresent()) {
            return Optional.of(attempt(recipe, request, context));
        }
        // 点名的配方：只做这一条，缺料时按这条配方报缺什么，不换别的做法（硬选择）。
        if (request.designatesRecipe()) {
            return Optional.of(new HonorsNamedRecipe(recipe, attempt(recipe, request, context)));
        }
        List<WorkstationRecipe> variants = variantsFor(recipe, candidates);
        // 排头两种原料一样近（多半是身上的 AE 终端这五分钟没开过，每种木头都报"看一眼"）：先打开看一眼再挑，
        // 不按配方表的顺序先试橡木、去砍附近的橡树。原先 AE 里堆着云杉原木，照样跑去砍橡树。
        if (variants.size() > 1 && missingIngredientDistance(variants.get(0), request, context)
                == missingIngredientDistance(variants.get(1), request, context)) {
            Optional<Action> look = firstMissing(variants.get(0), request, context)
                    .flatMap(ingredient -> needs.lookAround(ingredient, context.permissions()));
            if (look.isPresent()) {
                return Optional.of(new LooksBeforeChoosing(look.get(),
                        () -> run(variantsFor(recipe, ranked(request, context).candidates()),
                                request, context)));
            }
        }
        return Optional.of(run(variants, request, context));
    }

    // 这条配方做 times 次时，背包里缺、要从身上脱下来的盔甲格：只有锻造台、接上了脱盔甲的接口才看，别的配方一律不碰身上穿的。
    private List<GearSlotName> wornToTakeOff(WorkstationRecipe recipe, int times) {
        if (worn == null || recipe.kind() != WorkstationRecipe.Kind.SMITHING) return List.of();
        return worn.wornToTakeOff(recipe, times, choice::carried);
    }

    private Action run(List<WorkstationRecipe> variants, ItemRequest request, SourceContext context) {
        Action inner = variants.size() <= 1 ? attempt(variants.getFirst(), request, context)
                : new TriesRecipeVariants(request, variants, variant -> attempt(variant, request, context),
                        backpack, offhand, tags);
        // 点名的配方失败时结论句点名是它没做成：结果里一眼看出是硬选择的选择对象缺料，不是引擎自己挑错了路。
        return request.designatesRecipe() ? new HonorsNamedRecipe(variants.getFirst(), inner) : inner;
    }

    // 这种做法缺的第一样原料，按还缺几件发请求；什么都不缺给空。
    private Optional<ItemRequest> firstMissing(WorkstationRecipe variant, ItemRequest request, SourceContext context) {
        for (WorkstationRecipe.IngredientStack ingredient : variant.ingredients()) {
            int needed = ingredient.count() * variant.timesFor(request.count());
            int carried = choice.carried(ingredient);
            if (carried < needed) {
                return Optional.of(new ItemRequest(pick(ingredient, needed - carried, context), needed - carried,
                        "补" + variant.result().describe() + "的原料"));
            }
        }
        return Optional.empty();
    }

    // 这一格缺了去弄哪一样：可以互换的原料身上有的先用，没有挑最省的；现做缺几件按这个来源最省的做法算。
    private WantedItem pick(WorkstationRecipe.IngredientStack ingredient, int needed, SourceContext context) {
        return choice.pick(ingredient, needed, context, (asked, at) -> ranked(asked, at).candidates().stream()
                .mapToInt(recipe -> missingFor(recipe, asked.count())).min().orElse(Integer.MAX_VALUE));
    }

    // 排好的候选都作数：按报价排好的先后挨个试，排头缺料弄不来就换下一条，不再只并"缺得一样多"的那一档——
    // 深链（块拆锭）缺 1 件确认弄不来，失败后原料就在网里的直配方也要轮得到，不把"自己做"整条划掉（场107 下界合金锭）。
    // 先后就用此刻排好的那份：材料可得性里已经把"缺的近的先试"算进问价，报价之后看过的现场（AE 开过一眼）
    // 也跟着新问价重排，不钉死报价那一刻的头名。报价特别许过的那条（回留炉取货）begin 里已单独接住，不进这个序列。
    private List<WorkstationRecipe> variantsFor(WorkstationRecipe recipe, List<WorkstationRecipe> candidates) {
        List<WorkstationRecipe> variants = new ArrayList<>(candidates);
        // 排头是报价许过的那条、重算后掉出了候选（就在这一刻被防环或拿不到过滤掉）：把它放回头位，不冒出没许过的。
        if (!variants.contains(recipe)) variants.addFirst(recipe);
        return variants.size() > MAX_VARIANTS ? new ArrayList<>(variants.subList(0, MAX_VARIANTS)) : variants;
    }

    // 这种做法缺的原料最近要走多远：逐样问引擎（只问价不拿），缺几样时最远的那样算远近；
    // 有一样问不出（来源还没看清现场，或哪个来源都给不了）就整条按问不出算，排在问得出的后面。
    private double missingIngredientDistance(WorkstationRecipe variant, ItemRequest request, SourceContext context) {
        double farthest = 0;
        for (WorkstationRecipe.IngredientStack ingredient : variant.ingredients()) {
            int needed = ingredient.count() * variant.timesFor(request.count());
            int carried = choice.carried(ingredient);
            if (carried >= needed) continue;
            Optional<Double> distance = needs.nearestDistanceBlocks(
                    new ItemRequest(pick(ingredient, needed - carried, context), needed - carried,
                            "补" + variant.result().describe() + "的原料"),
                    context.permissions());
            if (distance.isEmpty()) return Double.MAX_VALUE;
            farthest = Math.max(farthest, distance.get());
        }
        return farthest;
    }

    // 用拿得到的配方排个先后，像玩家一样先看手头：原料身上缺得最少的那种优先（要"任意木板"、背包里有云杉原木，
    // 就做云杉木板，不去找竹子）；缺得一样多时，摆得进背包合成格的优先，再挑原料种类最少的。
    // 拿要的东西本身当原料、做一次又不净多出来的配方不算做法：给床换个颜色、给羊毛染色，做完身上的床、羊毛一件没多；
    // 净多出来的照样算（一个锻造模板加七颗钻石复制成两个）。
    // 缺的原料全被确认拿不到的做法也不算：引擎这一场里已经为它白跑过一圈，再报只会原地转圈。
    // 能用的做法按先后排：高炉、烟熏炉这类只用现成的，附近没记得一台就不算做法（不会为了快一倍去凑一台）；
    // 缺料一样、原料一样时烧得快的在前——记得高炉就把矿石拿去高炉烧，没有照旧用熔炉。
    private Ranked ranked(ItemRequest request, SourceContext context) {
        // 点名了按哪条配方做：硬选择只有这一条，不排序、不给备选、也不套防环的过滤（点名本身就是要这条）；
        // 点名的配方不存在、不产出该物品、不属于这个来源的设施种类或没有可用设施时给空，原因由 emptyReason 说明。
        if (request.designatesRecipe()) {
            return new Ranked(named.usable(request.wanted(), request.recipe(), context)
                    .map(List::of).orElse(List.of()), false);
        }
        List<WorkstationRecipe> candidates = recipes.recipesProducing(request.wanted()).stream()
                .filter(recipe -> kinds.contains(recipe.kind()))
                .filter(recipe -> recipe.kind().placeable() || findStation(recipe.kind(), context).isPresent())
                .filter(recipe -> !choice.eatsWhatIsWanted(recipe, request.wanted()))
                .filter(recipe -> !consumesOuterWanted(recipe, request))
                .filter(recipe -> !ingredientsAllUnobtainable(recipe, request))
                .toList();
        if (candidates.isEmpty()) return new Ranked(candidates, false);
        // 里层问价回来的那一次（重入短路）：不再算材料可得性，按配方注册顺序给出去；
        // 这趟是降级报价，引擎从帧栈认出重入，绝不写入共享缓存。
        if (pricingIngredients) {
            return new Ranked(candidates, false);
        }
        // 候选极多（如大标签展开数十上百种变体）时，先按零成本本地启发（非缺料同类改造、材料偏好、缺料少、背包可做）初排，
        // 仅对最靠前的 MAX_PRICED_CANDIDATES 条做远端原料问价；预算耗尽即止损，其余候选按最贵兜底。
        List<WorkstationRecipe> toPrice = candidates.size() <= MAX_PRICED_CANDIDATES ? candidates
                : candidates.stream()
                        .sorted(Comparator.<WorkstationRecipe>comparingInt(candidate -> choice.remakeNeedingMaterials(
                                        candidate, request.wanted(),
                                        () -> missingFor(candidate, request.count())) ? 1 : 0)
                                .thenComparing(MaterialPreference.first(preferred(request), tags, this::preferReachable))
                                .thenComparingInt(candidate -> missingFor(candidate, request.count()))
                                .thenComparingInt(candidate -> inInventory(candidate) ? 0 : 1)
                                .thenComparingInt(candidate -> candidate.ingredients().size()))
                        .limit(MAX_PRICED_CANDIDATES)
                        .toList();
        // 材料可得性逐条算好再排：排法会在比较里反复取同一条的档，逐次问价会把引擎问上很多遍。
        Map<WorkstationRecipe, Double> prices = new HashMap<>();
        boolean stillLooking = false;
        pricingIngredients = true;
        try {
            for (WorkstationRecipe candidate : toPrice) {
                // 额度或耗时预算耗尽时立即停止继续展开剩余候选（例如大食物标签），余下按最贵兜底。
                if (needs.quoteBudgetExhausted()) break;
                // 预算耗尽后剩余候选的原料问价会被引擎拒绝并按最贵垫底；这趟报价不完整
                // 由引擎在帧结束时凭额度耗尽自己认定，来源不必标脏。
                Availability priced = availabilityOf(candidate, request, context);
                prices.put(candidate, priced.worst());
                stillLooking |= priced.stillLooking();
            }
        } finally {
            pricingIngredients = false;
        }
        List<WorkstationRecipe> sorted = candidates.stream()
                .sorted(Comparator.<WorkstationRecipe>comparingInt(candidate -> choice.remakeNeedingMaterials(
                                candidate, request.wanted(),
                                () -> missingFor(candidate, request.count())) ? 1 : 0)
                        .thenComparing(MaterialPreference.first(preferred(request), tags, this::preferReachable))
                        // 原料可得性档位在问价之前：全在手的最好，缺的都还有来路的其次，缺的弄不来（含问不出价兜底）垫底。
                        // 缺几件不再直接压过可得性：深链缺 1 件但确认弄不来，排不到缺 8 件、原料就在网里的直配方前面。
                        .thenComparingInt(candidate -> availabilityTier(candidate, request, prices))
                        // 材料可得性在缺几件之前：缺一样近处的料，好过缺一样要出门深挖的。
                        .thenComparingDouble(candidate -> prices.getOrDefault(candidate, Double.MAX_VALUE))
                        .thenComparingInt((WorkstationRecipe candidate) -> missingFor(candidate, request.count()))
                        .thenComparingInt(candidate -> inInventory(candidate) ? 0 : 1)
                        .thenComparingInt(candidate -> candidate.ingredients().size())
                        .thenComparingInt(candidate -> candidate.kind().plannedCookTicks()))
                .toList();
        return new Ranked(sorted, stillLooking);
    }

    // 原料可得性的三档：全在手 > 缺的都还有来路 > 缺的弄不来。第二档看问价：每样缺的都问得出把这点弄进背包的价
    // （箱子、ME 网络、挖得到的矿都算），第三档是问不出价的——确认拿不到，或预算耗尽来不及问（按最贵兜底的老规矩垫底）。
    private int availabilityTier(WorkstationRecipe candidate, ItemRequest request,
            Map<WorkstationRecipe, Double> prices) {
        if (missingFor(candidate, request.count()) == 0) return 0;
        return prices.getOrDefault(candidate, Double.MAX_VALUE) < Double.MAX_VALUE ? 1 : 2;
    }

    // 倾向的材料还在主播拿得到的地方吗：身上有，或还没被引擎确认拿不到（问得出价、ME 网络里有的都算数）。
    // 确认弄不来的点名材料不再拔高用它缺料的做法，压过原料现成的做法。
    private boolean preferReachable(WantedItem option) {
        return CarriedItems.matching(backpack, offhand, option, tags) > 0 || !needs.knownUnobtainable(option);
    }

    /** 排好先后的做法，加上"先后排没排得出来"：有原料还没看清现场时，排出来的先后不作数。 */
    private record Ranked(List<WorkstationRecipe> candidates, boolean stillLooking) {}
    /** 一条做法的材料可得性：最贵那样原料的价，加上"有没有原料只是还没看清现场、价还没问出来"。 */
    private record Availability(double worst, boolean stillLooking) {}
    // 材料可得性：每样缺的原料按"把这一点弄进背包最省的一条路要花多少"算，缺的几样里最贵的定整条做法的档；
    // 身上都有的不缺算 0，问不出价的整条按最贵算垫底，但照旧报价。空背包要镐子：木镐的原料是近处树上
    // 就有的原木，金镐的金矿要出门往深处找，木镐排在金镐前面。问价走引擎只问价不拿，会回到本来源自己的
    // 报价：外层 pricingIngredients 挡住里层再算，收得住。价问不出还要分清是不是"还没看清现场"：方块没扫完
    // 时价空着只是暂时的，记下来让报价改答"还在看现场"，不把眼前的树排到几十格外深箱的后面。
    private Availability availabilityOf(WorkstationRecipe recipe, ItemRequest request, SourceContext context) {
        int times = recipe.timesFor(request.count());
        double worst = 0;
        boolean stillLooking = false;
        for (WorkstationRecipe.IngredientStack ingredient : recipe.ingredients()) {
            if (needs.quoteBudgetExhausted()) {
                worst = Double.MAX_VALUE;
                break;
            }
            int needed = ingredient.count() * times;
            int carried = choice.carried(ingredient);
            if (carried >= needed) continue;
            ItemRequest ask = new ItemRequest(pick(ingredient, needed - carried, context), needed - carried,
                    "补" + recipe.result().describe() + "的原料");
            ItemNeeds.PriceQuote priceQuote = needs.priceOf(ask, context.permissions(), true);
            if (priceQuote.cost().isEmpty()) {
                // 问不出价：真没有来路的按最贵垫底；只是还没看清现场的记下来，让报价改答"还在看现场"。
                stillLooking |= priceQuote.stillLooking();
                worst = Double.MAX_VALUE;
                continue;
            }
            worst = Math.max(worst, priceQuote.cost().get());
        }
        return new Availability(worst, stillLooking);
    }

    // 这条做法缺的每样原料是不是都已被确认拿不到：引擎问遍了各来源都没拿到的那样，再往这条做法上备料只会
    // 原地转圈。可以互换的几样里还有一样没被确认拿不到，就当还有来路，照旧报价（动手时挑得了别的样）。
    private boolean ingredientsAllUnobtainable(WorkstationRecipe recipe, ItemRequest request) {
        int times = recipe.timesFor(request.count());
        boolean anyMissing = false;
        for (WorkstationRecipe.IngredientStack ingredient : recipe.ingredients()) {
            int needed = ingredient.count() * times;
            if (choice.carried(ingredient) >= needed) continue;
            anyMissing = true;
            if (!ingredient.options().stream().allMatch(needs::knownUnobtainable)) return false;
        }
        return anyMissing;
    }

    // LLM 说的材料倾向：这次请求点的，加上外层还在做的请求点的（备料时沿配方链往下传）。
    private Set<String> preferred(ItemRequest request) {
        Set<String> prefer = new HashSet<>(request.prefer());
        for (ItemRequest outer : chain.get()) prefer.addAll(outer.prefer());
        return prefer;
    }

    // 照一种配方做的一整串：摆得进背包合成格的在背包里做，否则到设施上做（没有就先摆一个）。
    // 一次最多做 MAX_CRAFTS_PER_RUN 份，做完由引擎清点、还差再来：料不够时不会先把共用的料全做成中间件，
    // 最后一步没料可用（实机要 50 个大齿轮，13 根原木全做成了齿轮，只出了 1 个大齿轮）。
    // 烧炼一趟最多一炉（一组）：装炉就走时一次装满一炉，回来取完再装下一炉。
    private Action attempt(WorkstationRecipe recipe, ItemRequest request, SourceContext context) {
        int times = Math.min(recipe.timesFor(request.count()), recipe.kind().cooks() ? COOKS_PER_RUN : MAX_CRAFTS_PER_RUN);
        if (inInventory(recipe)) {
            return assembleInInventory(recipe, times, context);
        }
        // 装炉就走留下的那一炉还在烧：先回那台取，不先去备料；取完、装上身上有的，还缺的下一轮按还差多少再备。
        Optional<LeftCooking> back = leftFor(recipe, context);
        if (back.isPresent()) {
            return runs.runAtAnyOf(recipe, stations.nearestFirst(recipe.kind(), back.get().furnace(), context.characterAt()),
                    times, context.permissions(), context.records(), context.leavesLongCooking())
                    .orElseGet(() -> StationFallbacks.nothingToDo(recipe));
        }
        Optional<WorldPosition> station = stationAt(recipe.kind(), context);
        return assemble(recipe, station.orElse(null), times, context);
    }

    // 外层正要的东西不拿来当这一步的原料（判断在 IngredientChoice）；确实因外层防环剔除了候选配方时通知问价记忆：
    // 本子问题依赖外层路径，不写入无环通用缓存。
    private boolean consumesOuterWanted(WorkstationRecipe recipe, ItemRequest request) {
        if (choice.consumesOuterWanted(recipe, request, outerWanted.get())) {
            needs.markOuterDependency();
            return true;
        }
        return false;
    }

    // 照这条配方做够要的件数，身上还缺几件原料（各种原料缺的加起来）。
    private int missingFor(WorkstationRecipe recipe, int count) {
        int times = recipe.timesFor(count);
        int missing = 0;
        for (WorkstationRecipe.IngredientStack ingredient : recipe.ingredients()) {
            missing += Math.max(0, ingredient.count() * times - choice.carried(ingredient));
        }
        return missing;
    }

    // 这条配方在不在背包合成格里做：合成配方摆得进 2×2，且动手的那一层做得了背包合成。
    private boolean inInventory(WorkstationRecipe recipe) {
        return recipe.kind() == WorkstationRecipe.Kind.CRAFTING && recipe.fitsInInventory() && runs.craftsInInventory();
    }

    // 背包合成的一整串：缺的原料逐项去弄，然后打开背包在合成格里做，不走工作台。
    private Action assembleInInventory(WorkstationRecipe recipe, int times, SourceContext context) {
        RecipeShortfall shortfall = new RecipeShortfall(recipe, context, choice, needs, backpack, offhand, tags, this::pick);
        List<Action> steps = shortfall.ingredients(times, context.permissions());
        Optional<Action> run = runs.runInInventory(recipe, times, context.records());
        if (run.isEmpty()) {
            return steps.isEmpty() ? StationFallbacks.nothingToDo(recipe)
                    : new StepwiseActions("为「做" + recipe.result().describe() + "」备原料", steps.toArray(Action[]::new));
        }
        steps.add(topUp(recipe, shortfall, times, context.permissions()));
        steps.add(shortfall.explaining(run.get()));
        return new StepwiseActions("备齐原料后在背包里做" + recipe.result().describe(), steps.toArray(Action[]::new));
    }

    // 备料的一整串：缺的原料逐项去弄，烧炼再备燃料，没有设施就先摆一个，最后到设施上做。
    // 备齐后差一点就在关口再补一轮（见 topUp），不带着缺口去动手。
    private Action assemble(WorkstationRecipe recipe, WorldPosition station, int times, SourceContext context) {
        Permissions permissions = context.permissions();
        RecipeShortfall shortfall = new RecipeShortfall(recipe, context, choice, needs, backpack, offhand, tags, this::pick);
        List<Action> steps = shortfall.ingredients(times, permissions);
        if (recipe.kind().cooks()) {
            fuel.need(recipe, times).ifPresent(fuelItem -> steps.add(shortfall.tolerant(fuelItem, null, 0, permissions)));
        }
        // 备完料先看够不够做一份：一份都不够就不去摆设施、不走过去，以备料的原因收场。
        steps.add(topUp(recipe, shortfall, times, permissions));
        if (station == null && !recipe.kind().placeable()) {
            // 报价时记得的高炉、烟熏炉动手时不见了：不会为它去摆一台，整串以问题收场，由引擎换别的路（熔炉照旧能用）。
            steps.add(StationFallbacks.stationGone(recipe.kind()));
            return new StepwiseActions("记得的" + recipe.kind().displayName() + "不见了",
                    steps.toArray(Action[]::new));
        }
        if (station == null) {
            // 附近没有记住的设施：先去弄一个设施方块、在身边放下，再到新设施上做。
            // 动手那一步等摆完才认新设施的位置（它的记录是摆台这一步才写下的），少这一步就只剩摆台、不做东西。
            // 工作台、石切台站在跟前一口气做完：做完就把这台收回背包；熔炉要关着界面等它烧，放下就留着。
            AtomicReference<WorldPosition> placedAt = new AtomicReference<>();
            steps.addAll(placeSteps(recipe, permissions, placedAt));
            Action run = shortfall.explaining(new RunsAtPlacedStation(runs, recipe, times, permissions, context.records(),
                    context.leavesLongCooking(), () -> stations.placed(recipe.kind(), placedAt.get())));
            steps.add(recipe.kind().cooks() ? run : new TakesBackPlacedStation(run, recipe.kind(), placedAt,
                    permissions, context.records(), placer, memory, backpack, () -> CarriedItems.matching(backpack,
                            offhand, WantedItem.ofItem(recipe.kind().blockType()), tags)));
            return new StepwiseActions("就地摆下" + recipe.kind().displayName() + "再做"
                    + recipe.result().describe(), steps.toArray(Action[]::new));
        }
        // 烧炉子时把记得的同种炉子都按远近交过去：挑中的那台点开发现在烧别人的东西，关上换下一台。
        Optional<Action> run = recipe.kind().cooks()
                ? runs.runAtAnyOf(recipe, stations.nearestFirst(recipe.kind(), station, context.characterAt()), times,
                        permissions, context.records(), context.leavesLongCooking())
                : runs.run(recipe, station, times, permissions, context.records());
        if (run.isEmpty()) {
            // 备齐了也动不了手（设施没了、界面进不去）：整串放弃，由引擎换别的路。
            return steps.isEmpty()
                    ? StationFallbacks.nothingToDo(recipe)
                    : new StepwiseActions("为「做" + recipe.result().describe() + "」备原料",
                            steps.toArray(Action[]::new));
        }
        steps.add(shortfall.explaining(run.get()));
        return new StepwiseActions("备齐原料后去" + recipe.kind().displayName() + "做"
                + recipe.result().describe(), steps.toArray(Action[]::new));
    }

    // 备完料的关口：身上的料够做一份就往下走；不够就把还缺的再备一轮——先备出来的中间产物被后面的
    // 步骤用掉时（做木棍用掉镐头要的木板），差的那点在这里照实补上，手上的原料还有就先补，不说原料不够。
    // 补一轮一件没多（缺的那样真弄不来）才以备料的原因收场，不围着同一处空转。
    private Action topUp(WorkstationRecipe recipe, RecipeShortfall shortfall, int times, Permissions permissions) {
        return new Action() {
            private Action round;
            private int lastMissing = -1;

            @Override public ActionStatus tick(TickContext tick) {
                int missing = missingFor(recipe, recipe.resultCount());
                if (missing == 0) return ActionStatus.done();
                if (round == null) {
                    // 上一轮备完还是缺这么多：缺的那样真弄不来，不再围着它空转。
                    if (missing == lastMissing) {
                        return ActionStatus.failed(gateProblem(recipe, shortfall));
                    }
                    lastMissing = missing;
                    List<Action> steps = shortfall.ingredients(times, permissions);
                    if (steps.isEmpty()) return ActionStatus.failed(gateProblem(recipe, shortfall));
                    round = steps.size() == 1 ? steps.getFirst()
                            : new StepwiseActions("再补一轮做" + recipe.result().describe() + "缺的原料",
                                    steps.toArray(Action[]::new));
                }
                ActionStatus status = round.tick(tick);
                if (status instanceof ActionStatus.Done) {
                    round = null;
                    return ActionStatus.progressed();
                }
                return status;
            }

            @Override public void pause() {
                if (round != null) round.pause();
            }

            @Override public void close() {
                if (round != null) round.close();
            }

            @Override public Interruptibility interruptibility() {
                return round == null ? Interruptibility.WORKING : round.interruptibility();
            }

            @Override public String describe() {
                return round == null ? "看身上的料够不够做" + recipe.result().describe() : round.describe();
            }
        };
    }

    // 关口的失败说明：备料时记下过弄不来的就说缺哪几样；一步都没记过（步骤都做成了、量还是不够）就直说身上不够。
    private Problem gateProblem(WorkstationRecipe recipe, RecipeShortfall shortfall) {
        return shortfall.missing.isEmpty()
                ? Problem.of(Problem.Kind.NEED_ITEM, "身上的原料不够做一份" + recipe.result().describe())
                : shortfall.problem();
    }

    // 摆一个设施要的几步：身上没有设施方块就先去弄一个，然后在身边放下。摆不了（没接上）时给一个当场说明问题的动作。
    // 真放下了，落在哪一格写进 placedAt：做完合成按这一格收回。
    private List<Action> placeSteps(WorkstationRecipe recipe, Permissions permissions,
            AtomicReference<WorldPosition> placedAt) {
        String blockType = recipe.kind().blockType();
        List<Action> steps = new ArrayList<>();
        int carried = CarriedItems.matching(backpack, offhand, WantedItem.ofItem(blockType), tags);
        if (carried < 1) {
            steps.add(needs.actionFor(new ItemRequest(WantedItem.ofItem(blockType), 1,
                    "就地摆放的工作站"), permissions));
        }
        // 接口没接上、或现场放不下时，这一步以问题收场，整串停在摆台之前，不冒充做成了。
        Optional<Action> placing = placer == null ? Optional.empty() : placer.placeNearby(blockType, placedAt::set);
        if (placing.isEmpty()) {
            steps.add(StationFallbacks.cannotPlace(recipe.kind()));
        } else {
            placing.ifPresent(steps::add);
        }
        return steps;
    }

    // 报价时没找到记住的设施：能就地摆就报"摆一个再做"，摆不了就如实说没有设施。
    private SourceQuote placementQuote(WorkstationRecipe recipe, int count, SourceContext context, double shortfall) {
        if (placer == null) {
            return new SourceQuote.Unavailable(describe(),
                    "有配方（" + recipe.id() + "），但没记得附近有" + recipe.kind().displayName()
                            + "；用过一次才会记得它在哪");
        }
        if (context.permissions().changeBlocks() == Permissions.BlockChanges.NONE) {
            return new SourceQuote.Unavailable(describe(),
                    "有配方（" + recipe.id() + "），附近没有" + recipe.kind().displayName()
                            + "，就地放一个需要改方块的许可，这次的许可不给");
        }
        return RecipeEstimateChanges.placementOffer(describe(), recipe, count, context, shortfall);
    }

    // 装炉就走留下、还在烧这条配方的那一台（这一维度里，近的先）；没有为空。现场确认炉子不在了就不往那里跑。
    private Optional<LeftCooking> leftFor(WorkstationRecipe recipe, SourceContext context) {
        if (!recipe.kind().cooks()) return Optional.empty();
        WorldPosition at = context.characterAt();
        // 问价（包括预览）只排除已失效的位置，不能把一次查看记成取过货或撤掉计时。
        return leftCooking.cooking(recipe.result().itemId(), at.dimension()).stream()
                // 旧炉子里的那一批留给回访，继续考虑在工地生火。
                .filter(cooking -> !memory.inRetiredBase(cooking.furnace(), at.dimension()))
                .filter(cooking -> cooking.recipeId().equals(recipe.id()))
                .filter(cooking -> placer == null || !placer.gone(cooking.furnace(), recipe.kind().blockType()))
                .min(Comparator.comparingDouble(cooking -> RememberedStations.distance(cooking.furnace(), at)));
    }

    private Optional<WorldPosition> stationAt(WorkstationRecipe.Kind kind, SourceContext context) {
        Optional<EstimationState.Station> projected = context.projection().station(kind.blockType());
        return projected.map(EstimationState.Station::at)
                .filter(at -> !memory.inRetiredBase(at, context.characterAt().dimension()))
                .or(() -> RecipeEstimateChanges
                .handyStation(kind, context, stations, placer).map(MemoryRecord::position));
    }

    private Optional<MemoryRecord> findStation(WorkstationRecipe.Kind kind, SourceContext context) {
        return stations.nearest(kind, context.characterAt());
    }

}
