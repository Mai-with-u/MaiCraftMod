// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.sources;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

import net.minecraft.core.BlockPos;

import org.maiwithu.maicraft.behavior.acquire.spi.AcquisitionCost;
import org.maiwithu.maicraft.behavior.acquire.spi.AlongTheWaySpending;
import org.maiwithu.maicraft.behavior.acquire.spi.FailedOnlyAtSpots;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemNeeds;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemSource;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceContext;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceQuote;
import org.maiwithu.maicraft.behavior.acquire.spi.ToolWear;
import org.maiwithu.maicraft.behavior.permission.PermissionCheck;
import org.maiwithu.maicraft.behavior.permission.StructureProtection;
import org.maiwithu.maicraft.game.player.BackpackStack;
import org.maiwithu.maicraft.game.player.BackpackView;
import org.maiwithu.maicraft.game.interaction.DigTool;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.TaskRecords;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.kernel.task.Interruptibility;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.behavior.acquire.spi.AcquireVia;
import org.maiwithu.maicraft.behavior.acquire.mining.ScansMinables;
import org.maiwithu.maicraft.behavior.acquire.mining.PermittedSpots;
import org.maiwithu.maicraft.behavior.acquire.mining.OreHeights;
import org.maiwithu.maicraft.behavior.acquire.mining.MinableSpot;
import org.maiwithu.maicraft.behavior.acquire.mining.Campground;
import org.maiwithu.maicraft.behavior.acquire.mining.ClientStairsDown;
import org.maiwithu.maicraft.behavior.acquire.mining.DugPits;
import org.maiwithu.maicraft.behavior.acquire.mining.PitBackfill;
import org.maiwithu.maicraft.behavior.acquire.mining.SurfaceMiningPolicy;
import org.maiwithu.maicraft.behavior.acquire.mining.DiggingDurability;
import org.maiwithu.maicraft.behavior.acquire.mining.DigsStairsDown;
import org.maiwithu.maicraft.behavior.acquire.mining.CollectsBlocks;
import org.maiwithu.maicraft.behavior.acquire.mining.DropOdds;
import org.maiwithu.maicraft.behavior.acquire.mining.PlacesBlockBeside;
import org.maiwithu.maicraft.behavior.acquire.engine.AlongTheWayMining;
import org.maiwithu.maicraft.behavior.acquire.engine.ReadsItemTags;
import org.maiwithu.maicraft.behavior.acquire.spi.WantedItem;
import org.maiwithu.maicraft.behavior.acquire.spi.StepwiseActions;
import org.maiwithu.maicraft.behavior.acquire.engine.OffhandContents;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.mining.FailedRoutes;
import org.maiwithu.maicraft.behavior.acquire.mining.FailedSpots;
import org.maiwithu.maicraft.behavior.acquire.engine.CarriedItems;
import org.maiwithu.maicraft.behavior.acquire.cook.ReadsWorkTools;
import org.maiwithu.maicraft.behavior.acquire.cook.WorkTools;
import org.maiwithu.maicraft.behavior.acquire.field.DropsFrom;
import org.maiwithu.maicraft.behavior.acquire.mining.ToolMaking;
import org.maiwithu.maicraft.behavior.acquire.mining.WorkToolStock;
import org.maiwithu.maicraft.behavior.acquire.cook.ReadsToolRequirements;

/**
 * 采掘的来源：挖掉会掉出想要的东西的方块（矿石、地表的石头这类），只算看得见的——不透视，埋在石头里的不算。
 * 石头是例外：谁都知道它埋在脚下，附近看不见时就从脚下往下挖楼梯去找，挖够了停在楼梯底。
 * 知道在哪几层生成的矿（铁、钻石、下界的远古残骸这类，见 OreHeights）附近看不见时长程挖矿：往下挖台阶到矿最多的那层
 * （各层一样多的下界金矿、石英就地横挖），再横着挖通道，看见了就挖；装了连锁挖时台阶、通道一行一行连锁挖，矿整脉连锁挖。
 * 那种矿只在别的维度生成（在主世界要远古残骸）就说清在哪个维度哪几层，先过去再要。
 * 做出来的加工品（铁锭、木板这类）没有方块直接掉它，明确回答"这里给不了"，
 * 不装作能挖；模组矿掉什么客户端读不到，LLM 用掉落线索（drops_from）点名的方块也当作会掉它去挖，
 * 掉没掉以挖完进包的为准；挖矿要的工具（合用的镐）缺了就先按同一套需求去弄，用途标签写清是采掘要用的。
 * 挖哪几格由许可说了算：别人搭的、玩家放的，一格都不动。
 * 走不到跟前、挖不下来的格记一阵（见 FailedSpots），这一阵里先挑别的格、别的树、别的矿；
 * 一次动手只坏在这几格时告诉引擎换别处还能接着拿，不把整个采掘划掉。
 * 概率掉落（砾石出燧石、草出种子、树叶出树苗，以及线索点名、掉没掉说不准的方块）交给碰运气挖（见 ChanceDigging）：
 * 报价按期望算要挖几块，挖一块没出不收场，挖到期望的三倍还不够才如实说；身上的砾石能放在脚边再挖。
 */
public final class MiningSource implements ItemSource {

    /** 找矿的半径：再远就该走跨区出行，不在这里顺手挖。 */
    public static final int SEARCH_RADIUS_BLOCKS = 48;
    /** 往下挖楼梯找的那种石头：要什么工具按它算。 */
    private static final String BURIED_STONE = "minecraft:stone";
    /** 往下挖楼梯的代价估计：土层一般三四格厚，挖到石头前大概要挖这么多级。 */
    private static final int STAIRS_STEPS_GUESS = 4;
    /** 长程挖矿到了那一层以后横着挖多远能看见矿的估计。 */
    private static final int PROSPECT_TUNNEL_GUESS = 32;
    /** 长程挖矿每走一步看多远：通道壁、挖穿的洞里露出来的矿。 */
    private static final int SIGHT_RADIUS_BLOCKS = 24;

    private final ScansMinables minables;
    private final CollectsBlocks collects;
    private final DigsStairsDown stairs;
    private final ReadsToolRequirements tools;
    private final PermissionCheck permission;
    private final BackpackView backpack;
    private final OffhandContents offhand;
    private final ItemNeeds needs;
    /** 成批干活前该先备哪把效率工具；没接上时照旧只在挖不了时备工具。 */
    private ReadsWorkTools workTools = ReadsWorkTools.NONE;
    /** 备建议用的工具前过的料账；料读的就是这台来源的背包与问价。 */
    private WorkToolStock workToolStock;
    /** 拿东西的引擎此刻在推进的那一串请求：正在为做这把工具挖料时，不再要求先有这把工具。 */
    private Supplier<List<ItemRequest>> chain = List::of;
    /** 刚试过做不成的格：记一阵，先挑别处。 */
    private final FailedSpots failedSpots;
    /** 同一趟顺手采的取舍：缺口清单里还缺的几样，现场看得见又划算的并进同一批挖。 */
    private final AlongTheWayVeins alongTheWay;
    /** 刚试过走不通的采掘路线：记一阵，改报原因让引擎换路（见 FailedRoutes）。 */
    private final FailedRoutes failedRoutes;
    /** 按标签要东西时数身上有几件用。 */
    private final ReadsItemTags tags;
    /** 砾石放在脚边再挖；为 null 时不放，只挖天然的。 */
    private final PlacesBlockBeside placer;
    /** 营地范围判断：床、箱子、工作台旁边的平地不就地往下挖；没接上时 everywhere 都允许。 */
    private Campground campground = Campground.NOWHERE;
    /** 地面竖坑核查与收工回填读取接口；没接上时只采掘不查坑。 */
    private ClientStairsDown.Site surfaceSite;
    private DugPits dugPits;

    /** @param placer 把身上的砾石放在脚边再挖；为 null 时不放 */
    public MiningSource(ScansMinables minables, CollectsBlocks collects, DigsStairsDown stairs,
            ReadsToolRequirements tools, PermissionCheck permission, BackpackView backpack, OffhandContents offhand,
            ReadsItemTags tags, ItemNeeds needs, PlacesBlockBeside placer) {
        this(minables, collects, stairs, tools, permission, backpack, offhand, tags, needs, placer,
                System::currentTimeMillis);
    }

    /** @param clock 记"刚试过做不成"用的时刻（毫秒）；测试给可拨的钟 */
    public MiningSource(ScansMinables minables, CollectsBlocks collects, DigsStairsDown stairs,
            ReadsToolRequirements tools, PermissionCheck permission, BackpackView backpack, OffhandContents offhand,
            ReadsItemTags tags, ItemNeeds needs, PlacesBlockBeside placer, LongSupplier clock) {
        this.failedSpots = new FailedSpots(clock);
        this.failedRoutes = new FailedRoutes(clock);
        this.workToolStock = new WorkToolStock(workTools, minables, needs, backpack, offhand, tags);
        this.alongTheWay = new AlongTheWayVeins(minables, tools, permission, backpack, offhand, tags,
                needs, this::siteScreen, MiningSource::searchRadius);
        this.minables = minables;
        this.collects = collects;
        this.stairs = stairs;
        this.tools = tools;
        this.permission = permission;
        this.backpack = backpack;
        this.offhand = offhand;
        this.tags = tags;
        this.needs = needs;
        this.placer = placer;
    }

    /** 接上效率工具的读取接口与引擎正在推进的请求串：成批砍树、挖石头前先备一把石制工具。 */
    public void prepareWorkTools(ReadsWorkTools workTools, Supplier<List<ItemRequest>> chain) {
        this.workTools = Objects.requireNonNull(workTools, "workTools");
        this.workToolStock = new WorkToolStock(workTools, minables, needs, backpack, offhand, tags);
        this.chain = Objects.requireNonNull(chain, "chain");
    }

    /** 接上营地范围与地面竖坑回填账本：不在营地平地往下挖，平地掏出深坑时收工顺手回填并记入结果。 */
    public void guardCampgroundAndPits(Campground campground, ClientStairsDown.Site surfaceSite, DugPits dugPits) {
        this.campground = Objects.requireNonNull(campground, "campground");
        this.surfaceSite = surfaceSite;
        this.dugPits = dugPits;
    }

    @Override public String describe() {
        return "采掘";
    }

    @Override public AcquireVia via() {
        return AcquireVia.MINE;
    }

    @Override public SourceQuote quote(ItemRequest request, SourceContext context) {
        if (!minables.anyBlockDrops(request.wanted(), request.dropsFrom())) {
            // 原版对照里没有、也没给掉落线索：多半是做出来的；模组方块挖得到的，客户端读不到掉落表，要 LLM 用线索点名。
            return new SourceQuote.Unavailable(describe(),
                    "没有方块直接掉出" + request.wanted().describe()
                            + "——它是做出来的就去合成或烧炼；是挖哪种模组方块得来的，用 drops_from 写上那种方块");
        }
        String dimension = context.characterAt().dimension();
        List<MinableSpot> seen = minables.minable(request.wanted(), request.dropsFrom(), context.characterAt(),
                searchRadius(context));
        List<MinableSpot> outside = outsideBuildings(seen, dimension);
        List<MinableSpot> unfailed = outsideFailed(outside, dimension);
        List<MinableSpot> spots = SurfaceMiningPolicy.prioritizeExposed(
                SurfaceMiningPolicy.outsideCampFlatGround(unfailed, dimension, campground), context.characterAt());
        if (spots.isEmpty() && !minables.scanComplete()) {
            // 附近的方块还没扫完：说不准有没有，让引擎等一会儿再问，不把没扫完当成没有。
            return new SourceQuote.NotYet(describe(), "附近的方块还没扫完，这一刻说不准有没有会掉出"
                    + request.wanted().describe() + "的");
        }
        if (spots.isEmpty() && minables.buriedUnderfoot(request.wanted())) {
            return stairsQuote(request, context);
        }
        Optional<Deposit> deposit = spots.isEmpty() ? deposit(request, context) : Optional.empty();
        if (deposit.isPresent()) return prospectQuote(request, context, deposit.get());
        // 附近看不见砾石，但身上带着、许可准放：放在脚边再挖也能碰出燧石。
        Optional<ChanceDigging.PlaceBack> placeBack = placeBack(request, context);
        boolean canPlaceNow = placeBack.isPresent() && carried(placeBack.get().what().blockType()) > 0;
        if (spots.isEmpty() && canPlaceNow) return chanceQuote(request, context, List.of(), placeBack);
        if (spots.isEmpty()) return emptySpotsUnavailable(request, context, seen, outside, unfailed);
        PermittedSpots.Screen<MinableSpot> screened = PermittedSpots.screen(spots, MinableSpot::pos,
                MinableSpot::blockType, context.permissions(), permission);
        // 一挖就掉的先挖；只有概率掉落的（砾石、草、树叶）按碰运气挖报价。天然的不许挖但身上的砾石能放下再挖也算。
        List<MinableSpot> certain = screened.allowed().stream().filter(spot -> !spot.byChance()).toList();
        if (certain.isEmpty() && (!screened.allowed().isEmpty() || canPlaceNow)) {
            return chanceQuote(request, context, screened.allowed(), placeBack);
        }
        if (screened.allowed().isEmpty()) {
            return new SourceQuote.NeedsApproval(describe(), screened.firstRefusal());
        }
        // 动作数按要挖的格数算：一挖就掉的每格一件，要几件挖几格，看得见的再多也只挖要的那几格。
        // 不按看得见的全部格数算——那样树林里原木越多这条路反倒越"贵"，会舍下眼前的树去远处箱子拿。
        int digs = Math.min(request.count(), certain.size());
        return new SourceQuote.Offer(describe(), certain.size(),
                new AcquisitionCost(distanceToNearest(certain, context), digs),
                riskNote(certain.getFirst().blockType()))
                .digging(new SourceQuote.Digging(digs, certain.getFirst().blockType()));
    }

    // 筛完没有可挖候选时，按被营地地面、建筑档案、近期失败或跨维度生成挡住的先后给出准确原因。
    private SourceQuote.Unavailable emptySpotsUnavailable(ItemRequest request, SourceContext context,
            List<MinableSpot> seen, List<MinableSpot> outside, List<MinableSpot> unfailed) {
        int radius = searchRadius(context);
        String what = request.wanted().describe();
        if (!unfailed.isEmpty()) {
            return new SourceQuote.Unavailable(describe(), "半径 " + radius + " 格内看得见的 " + unfailed.size()
                    + " 格会掉出" + what + "的地面都在床、箱子或工作台旁边的营地范围内，不在营地地面就地往下挖坑；走出营地或放大搜索半径再取");
        }
        if (!seen.isEmpty() && outside.isEmpty()) {
            StructureProtection hit = structureOf(seen.getFirst(), context.characterAt().dimension());
            return new SourceQuote.Unavailable(describe(), "半径 " + radius + " 格内看得见的 " + seen.size() + " 格会掉出" + what
                    + "的方块都" + hit.describe()
                    + "，不拆建筑或机器当材料；真要拆就用 gather 点名那一格，或者换个地方找");
        }
        if (!seen.isEmpty()) {
            return new SourceQuote.Unavailable(describe(), "半径 " + radius + " 格内看得见的 " + seen.size() + " 格会掉出" + what
                    + "的方块刚试过都走不到跟前或挖不下来，" + FailedSpots.REMEMBER_MILLIS / 60_000
                    + " 分钟内先不挑它们；换个站位、垫脚或挖开路再试");
        }
        Optional<OreHeights.Band> elsewhere = bandElsewhere(request, context);
        if (elsewhere.isPresent()) {
            OreHeights.Band band = elsewhere.get();
            return new SourceQuote.Unavailable(describe(), "半径 " + radius + " 格内看得见的地方没有会掉出" + what
                    + "的方块；" + band.name() + "只在 " + band.dimension() + " 生成（" + band.describe()
                    + "），角色现在在 " + context.characterAt().dimension() + "，先用 travel 去 " + band.dimension() + " 再要");
        }
        return new SourceQuote.Unavailable(describe(), "半径 " + radius + " 格内看得见的地方没有会掉出" + what
                + "的方块（只算地图上自然长的：机器零件、房子、平台这些搭出来的不拆）；埋在石头里的看不见，要先下矿洞、挖开或换个地方看看");
    }

    @Override public Optional<Action> begin(ItemRequest request, SourceQuote.Offer offer, SourceContext context) {
        // 动手前重新扫一遍：问价到动手之间矿可能被挖走了，以现场为准；现场筛与顺路采集共用一份。
        String dimension = context.characterAt().dimension();
        List<MinableSpot> spots = siteScreen(minables.minable(request.wanted(), request.dropsFrom(),
                context.characterAt(), searchRadius(context)), context);
        if (spots.isEmpty() && !minables.scanComplete()) {
            // 还没扫完就不动手：交回空，引擎重新问价时会等它扫完。
            return Optional.empty();
        }
        if (spots.isEmpty() && minables.buriedUnderfoot(request.wanted())) {
            // 这一片刚试过路线走不通：不动手，引擎按问价时的"换别的路"交代处理。
            WorldPosition here = context.characterAt();
            if (failedRoutes.recent(here.dimension(), here.x(), here.z())) return Optional.empty();
            // 往下挖楼梯要边走边挖脚下的天然方块，挖哪一格由路决定，点名工具在这里没有可作用的对象，按自动挑走。
            return Optional.of(digStairs(request, context.permissions(), here));
        }
        Optional<Deposit> deposit = spots.isEmpty() ? deposit(request, context) : Optional.empty();
        if (deposit.isPresent()) return prospect(request, context, deposit.get());
        PermittedSpots.Screen<MinableSpot> screened = PermittedSpots.screen(spots, MinableSpot::pos,
                MinableSpot::blockType, context.permissions(), permission);
        // 看得见的只有概率掉落的：碰运气挖，挖一块没出不收场；天然的不许挖、身上有砾石能放下再挖也走这条。
        List<MinableSpot> certain = screened.allowed().stream().filter(spot -> !spot.byChance()).toList();
        if (certain.isEmpty()) {
            Optional<ChanceDigging.PlaceBack> placeBack = placeBack(request, context);
            boolean canPlaceNow = placeBack.isPresent() && carried(placeBack.get().what().blockType()) > 0;
            return screened.allowed().isEmpty() && !canPlaceNow ? Optional.empty()
                    : Optional.of(chanceDig(request, context, screened.allowed(), placeBack));
        }
        Permissions permissions = context.permissions();
        List<Action> steps = new ArrayList<>();
        // 一批：从最近的一格起把相邻的同种方块连成一片，要几件挖几格（一格至少掉一件，不把附近的矿一口气挖光）；
        // 原木只沿竖向连——像真人砍一棵树、挖一片矿，整批挖完再捡，不挖一格捡一格。挖少了引擎清点后会再来。
        List<MinableSpot> batch = batchOf(certain, request.count());
        String blockType = batch.getFirst().blockType();
        // 点名了工具就只认那一件：不再先备要求的工具、也不先做一把顺手的，挖不动就照实报。
        Optional<Action> required = context.digTool() == null ? toolStep(blockType, request, permissions)
                : Optional.empty();
        if (required.isPresent()) {
            steps.add(required.get());
        } else if (context.digTool() == null) {
            batch = suggestWorkTool(blockType, request, context, certain, batch, steps);
        }
        // 走过去、挖掉、整批挖完捡起掉出来的东西：不隔空挖，也不把矿丢在地上。装了连锁挖时整条矿脉、
        // 整根树干一下挖掉（可能比要的多，像玩家用连锁那样），掉落物集中在挖的那一格，挖完一起捡。
        // 走不到跟前、挖不下来的那一格记一阵，并记在这一串动作上：整串只坏在这几格时，引擎换别处接着拿。
        // 同一趟顺手采：这一张要货单里还缺的几样、预留还差的几样，现场看得见的矿经取舍判断划算才并进这一批。
        SpotWork[] work = new SpotWork[1];
        List<BlockPos> batchCells = new ArrayList<>(batch.stream().map(MinableSpot::pos).toList());
        Predicate<BlockPos> chain = chainable(request, context.characterAt(), searchRadius(context), permissions);
        AlongTheWayVeins.Merged merged = alongTheWay.merge(request, context, batch, batchCells, chain,
                extra -> chainable(extra, context.characterAt(), searchRadius(context), permissions));
        Optional<Action> collect = collectBatch(collects, merged.cells(), permissions, merged.chain(),
                merged.trackSkipped(cell -> work[0].note(dimension, cell)), context.digTool(), context.records());
        if (collect.isEmpty()) {
            // 收的入口接不上，一步都还没动：整串放弃，由引擎换别的路。
            return Optional.empty();
        }
        Action collectStep = SurfaceMiningPolicy.isLog(blockType)
                ? collect.get()
                : PitBackfill.wrapSurfaceBatch(collect.get(), merged.cells(), surfaceSite, dugPits);
        // 顺手采的账在收场记：整批挖完捡起（回填收尾）才算采成，失败重试不重复记账。
        if (merged.settlement() != null) collectStep = alongTheWay.settlesOnFinish(collectStep, merged.settlement());
        steps.add(collectStep);
        work[0] = new SpotWork(new StepwiseActions("挖出" + request.wanted().describe(), steps.toArray(Action[]::new)));
        return Optional.of(work[0]);
    }

    // 放下再挖：没出时掉方块自己的（砾石），接上了放方块的入口、许可准在这里放方块才做。身上有没有砾石每一批再看：
    // 一开始没有，挖了天然的砾石也就有了。
    private Optional<ChanceDigging.PlaceBack> placeBack(ItemRequest request, SourceContext context) {
        if (placer == null) return Optional.empty();
        for (ScansMinables.PlaceAndDig what : minables.placeAndDig(request.wanted())) {
            if (permission.blockAllowed(context.permissions(), PermissionCheck.WorldAction.PLACE_BLOCK,
                    context.characterAt(), what.blockType()).isEmpty()) {
                return Optional.of(new ChanceDigging.PlaceBack(what, placer));
            }
        }
        return Optional.empty();
    }

    // 本可以放下再挖、却不许放时说一句为什么，写进没挖够时的说明；用不上放下再挖为空串。
    private String placeBackNote(ItemRequest request, SourceContext context) {
        List<ScansMinables.PlaceAndDig> candidates = minables.placeAndDig(request.wanted());
        if (candidates.isEmpty() || placer == null) return "";
        String blockType = candidates.getFirst().blockType();
        return permission.blockAllowed(context.permissions(), PermissionCheck.WorldAction.PLACE_BLOCK,
                        context.characterAt(), blockType)
                .map(problem -> "；挖出来的" + blockType + "本可以放在脚边再挖，但" + problem.message())
                .orElse("");
    }

    private int carried(String itemId) {
        return CarriedItems.matching(backpack, offhand, WantedItem.ofItem(itemId), tags);
    }

    // 概率掉落的报价：按期望要挖几块算动作数（燧石 10% 就是十块），写明每块的机会、最多挖几块、会不会放在脚边再挖。
    // 放得了就能一直放下再挖，按要的件数报；只挖天然的按看得见的块数乘机会估，至少一件。
    private SourceQuote chanceQuote(ItemRequest request, SourceContext context, List<MinableSpot> allowed,
            Optional<ChanceDigging.PlaceBack> placeBack) {
        DropOdds odds = allowed.isEmpty() ? placeBack.orElseThrow().what().odds() : allowed.getFirst().odds();
        String blockType = allowed.isEmpty() ? placeBack.orElseThrow().what().blockType() : allowed.getFirst().blockType();
        int expected = ChanceDigging.expectedDigs(request.count(), odds);
        int limit = ChanceDigging.digLimit(request.count(), odds);
        int obtainable = placeBack.isPresent() ? request.count()
                : (int) Math.max(1, Math.min(request.count(), Math.floor(allowed.size() * odds.perBlock())));
        double distance = allowed.isEmpty() ? 0 : distanceToNearest(allowed, context);
        String how = odds.guessed()
                ? "线索点名的" + blockType + "掉没掉说不准，挖一块看一块，最多挖 " + limit + " 块"
                : "挖一块不一定出：" + blockType + "出" + request.wanted().describe() + odds.describe() + "，要 "
                        + request.count() + " 件按期望挖约 " + expected + " 块，最多挖 " + limit + " 块";
        String placing = placeBack.map(back -> "；挖出来的" + back.what().blockType() + "会放在脚边接着挖").orElse("");
        return new SourceQuote.Offer(describe(), obtainable, new AcquisitionCost(distance, expected),
                how + placing + missingToolNote(blockType))
                .digging(new SourceQuote.Digging(expected, blockType));
    }

    // 碰运气挖：从看得见的概率方块（或身上能放下再挖的砾石）挖起，挖一块没出不收场，挖到期望的三倍还不够才如实说。
    // 线索点名的模组矿要合用的镐时先备好；概率表里的砾石、草、树叶空手就能挖。
    private Action chanceDig(ItemRequest request, SourceContext context, List<MinableSpot> allowed,
            Optional<ChanceDigging.PlaceBack> placeBack) {
        Permissions permissions = context.permissions();
        WorldPosition center = context.characterAt();
        String dimension = center.dimension();
        int radius = searchRadius(context);
        DropOdds odds = allowed.isEmpty() ? placeBack.orElseThrow().what().odds() : allowed.getFirst().odds();
        String blockType = allowed.isEmpty() ? placeBack.orElseThrow().what().blockType() : allowed.getFirst().blockType();
        ChanceDigging.Scene scene = new ChanceDigging.Scene() {
            // 每一批重新扫：挖掉的没了、刚试过做不成的这一阵不挑、许可不准的不挖，按离刚挖那格远近排。
            @Override public List<MinableSpot> spots(BlockPos from) {
                List<MinableSpot> fresh = withoutFailed(
                        minables.minable(request.wanted(), request.dropsFrom(), center, radius), dimension);
                return PermittedSpots.screen(fresh, MinableSpot::pos, MinableSpot::blockType, permissions, permission)
                        .allowed().stream().filter(MinableSpot::byChance)
                        .sorted(Comparator.comparingDouble(spot -> spot.pos().distSqr(from))).toList();
            }

            // 概率表里的方块挖的时候不拿剪刀、精准采集；线索点名、说不准的照常挖，装了连锁挖时整条连锁挖。
            // 走不到、挖不下来的格记一阵，这一阵先挑别处。
            @Override public Optional<Action> collect(List<BlockPos> cells, boolean guessed, Consumer<BlockPos> givenUp) {
                Consumer<BlockPos> noting = cell -> {
                    failedSpots.note(dimension, cell);
                    givenUp.accept(cell);
                };
                return guessed
                        ? collectBatch(collects, cells, permissions,
                                chainable(request, center, radius, permissions), noting, context.digTool(),
                                context.records())
                        : collectForChanceDrops(collects, cells, permissions, noting, context.digTool(),
                                context.records());
            }

            @Override public int carriedWanted() {
                return CarriedItems.matching(backpack, offhand, request, tags);
            }

            @Override public int carried(String itemId) {
                return MiningSource.this.carried(itemId);
            }
        };
        ChanceDigging digging = new ChanceDigging(request.wanted().describe(), request.count(), odds, scene,
                placeBack.orElse(null), placeBackNote(request, context),
                new BlockPos(center.x(), center.y(), center.z()), context.records());
        // 点名了工具就只认那一件：不再先备要求的工具，挖不动就照实报。
        Optional<Action> tool = context.digTool() == null ? toolStep(blockType, request, permissions)
                : Optional.empty();
        return tool.isEmpty() ? digging : new SpotWork(new StepwiseActions("碰运气挖" + request.wanted().describe(),
                tool.get(), digging), digging);
    }

    /**
     * 看得见的候选过一遍现场筛（主需求动手与顺路采集共用这一份）：去建筑档案与在役机器保护上的格、
     * 刚试过做不成的格、营地平地，再按露头面与远近排；许可与"排除碰运气挖"由调用方按各自的用法过。
     */
    List<MinableSpot> siteScreen(List<MinableSpot> spots, SourceContext context) {
        String dimension = context.characterAt().dimension();
        return SurfaceMiningPolicy.prioritizeExposed(
                SurfaceMiningPolicy.outsideCampFlatGround(
                        outsideFailed(outsideBuildings(spots, dimension), dimension), dimension, campground),
                context.characterAt());
    }

    // 刚试过做不成的那几格这一阵不挑，建筑档案与在役机器保护上的格也去掉：缺材料时自己挑点不拆房子，
    // 点名那一格才动（gather 不走这里）。
    private List<MinableSpot> withoutFailed(List<MinableSpot> spots, String dimension) {
        return outsideBuildings(outsideFailed(spots, dimension), dimension);
    }

    // 刚试过做不成的那几格：与主需求共用同一份账，不另写一遍。
    private List<MinableSpot> outsideFailed(List<MinableSpot> spots, String dimension) {
        return spots.stream().filter(spot -> !failedSpots.recent(dimension, spot.pos())).toList();
    }

    // 不在已登记建筑档案或在役机器档案结构保护区上的那些格。
    List<MinableSpot> outsideBuildings(List<MinableSpot> spots, String dimension) {
        return spots.stream().filter(spot -> !structureOf(spot, dimension).protects()).toList();
    }

    // 这一格受哪一路结构保护（建筑档案或在役世界机器）；不在结构保护区里为 NONE。
    private StructureProtection structureOf(MinableSpot spot, String dimension) {
        BlockPos pos = spot.pos();
        return permission.structureBlockAt(new WorldPosition(pos.getX(), pos.getY(), pos.getZ(), dimension));
    }

    /**
     * 采掘的一串动作：挖的那一步里跳过的格记一阵；整串失败时只坏在这几格（一格都没挖下来、都记下了），
     * 就告诉引擎换别处还能接着拿。备工具、往下挖楼梯这些失败不是哪一格的事，照旧按整个来源走不通算。
     */
    private final class SpotWork extends ForwardingAction implements FailedOnlyAtSpots {
        private final Action inner;
        /** 碰运气挖自己判断是不是只坏在几处；为 null 时按记下过几格判断。 */
        private final FailedOnlyAtSpots judge;
        private int noted;

        SpotWork(Action inner) {
            this(inner, null);
        }

        SpotWork(Action inner, FailedOnlyAtSpots judge) {
            this.inner = inner;
            this.judge = judge;
        }

        @Override protected Action wrapped() {
            return inner;
        }

        // 一格做不成：记进这一阵不挑的格里，也记在这一串上。
        void note(String dimension, BlockPos cell) {
            failedSpots.note(dimension, cell);
            noted++;
        }

        @Override public boolean onlyThoseSpotsFailed() {
            return judge != null ? judge.onlyThoseSpotsFailed() : noted > 0;
        }

        @Override public ActionStatus tick(TickContext context) {
            return inner.tick(context);
        }
    }

    // 附近看不见石头：从脚下往下挖楼梯去找。要挖天然方块，change_blocks 不到 natural 就说清要开哪一档；
    // 代价按"就在脚下、挖几级楼梯"估，石头里一级挖三格，要几件大约再挖几格。
    private SourceQuote stairsQuote(ItemRequest request, SourceContext context) {
        // 这一片刚试过"家里走不出去"的楼梯路线：这一阵不再选它，改报原因让引擎换路或让 LLM 先把人带到空地。
        WorldPosition here = context.characterAt();
        if (failedRoutes.recent(here.dimension(), here.x(), here.z())) {
            return new SourceQuote.Unavailable(describe(), "刚在这片营地里试过挖楼梯，"
                    + FailedRoutes.REMEMBER_MILLIS / 60_000 + " 分钟内不再选这条路线（营地的覆盖里走不到家外能站的天然地面）；"
                    + "先走到营地外的空地上再要，或换别的路");
        }
        Permissions.BlockChanges changes = context.permissions().changeBlocks();
        if (changes == Permissions.BlockChanges.NONE || changes == Permissions.BlockChanges.TEMPORARY) {
            return new SourceQuote.NeedsApproval(describe(), Problem.of(Problem.Kind.NEED_APPROVAL,
                    "附近看不见石头；往脚下挖楼梯去找要挖天然方块，这次任务的 change_blocks 只是 " + changes.name(),
                    "把 change_blocks 提到 natural 或 any"));
        }
        return new SourceQuote.Offer(describe(), request.count(),
                new AcquisitionCost(STAIRS_STEPS_GUESS, STAIRS_STEPS_GUESS + request.count()),
                "附近看不见石头，从脚下往下挖楼梯去找，挖出来的土一并捡起，挖够了停在楼梯底；"
                        + riskNote(BURIED_STONE))
                .digging(new SourceQuote.Digging(request.count(), BURIED_STONE));
    }

    /** 长程挖矿要找的矿：哪种矿石、生成范围、在哪一层横着挖。 */
    private record Deposit(String ore, OreHeights.Band band, int workingY) {}

    // 附近看不见、但知道这种矿在哪几层生成：同一个维度、角色没在生成范围以下（不往上爬）才长程挖。
    // 在主世界还站在地表、浅坑里时（头顶盖不到 8 格），先往下挖到地表下面再横着挖，不在地上开沟。
    private Optional<Deposit> deposit(ItemRequest request, SourceContext context) {
        Optional<String> ore = minables.depositOre(request.wanted());
        if (ore.isEmpty()) return Optional.empty();
        Optional<OreHeights.Band> band = OreHeights.of(ore.get());
        if (band.isEmpty()) return Optional.empty();
        String dimension = context.characterAt().dimension();
        if (dimension != null && !dimension.equals(band.get().dimension())) return Optional.empty();
        OptionalInt workingY = OreHeights.workingY(band.get(), context.characterAt().y(),
                minables.surfaceY(context.characterAt()));
        if (workingY.isEmpty()) return Optional.empty();
        return Optional.of(new Deposit(ore.get(), band.get(), workingY.getAsInt()));
    }

    // 要的矿知道在哪几层生成、却在另一个维度：给出那个范围，说清先过去；同一个维度、不知道在哪层的为空。
    private Optional<OreHeights.Band> bandElsewhere(ItemRequest request, SourceContext context) {
        String dimension = context.characterAt().dimension();
        if (dimension == null) return Optional.empty();
        return minables.depositOre(request.wanted()).flatMap(OreHeights::of)
                .filter(band -> !dimension.equals(band.dimension()));
    }

    // 长程挖矿的报价：要挖天然方块，change_blocks 不到 natural 就说清要开哪一档；代价按往下几级加一段通道估。
    private SourceQuote prospectQuote(ItemRequest request, SourceContext context, Deposit deposit) {
        Permissions.BlockChanges changes = context.permissions().changeBlocks();
        if (changes == Permissions.BlockChanges.NONE || changes == Permissions.BlockChanges.TEMPORARY) {
            return new SourceQuote.NeedsApproval(describe(), Problem.of(Problem.Kind.NEED_APPROVAL,
                    "附近看不见" + deposit.band().name() + "；长程挖矿要挖天然方块，这次任务的 change_blocks 只是 " + changes.name(),
                    "把 change_blocks 提到 natural 或 any"));
        }
        int depth = Math.max(0, context.characterAt().y() - deposit.workingY());
        return new SourceQuote.Offer(describe(), request.count(),
                new AcquisitionCost(depth + PROSPECT_TUNNEL_GUESS, depth + PROSPECT_TUNNEL_GUESS),
                prospectPlan(context, deposit) + "，看见了就挖；" + riskNote(deposit.ore()))
                // 沿矿层挖通道、看见了才挖：知道在哪几层，不知道在哪一格，估算按"要出去找"分档。
                .outToSearch();
    }

    // 说给 LLM 听的打算：往下挖到哪层、还是在这一层横着挖。
    private static String prospectPlan(SourceContext context, Deposit deposit) {
        String where = deposit.band().describe();
        return deposit.workingY() < context.characterAt().y()
                ? "附近看不见；" + where + "，往下挖三格高的台阶到 Y=" + deposit.workingY() + "，再横着挖两格高的通道找"
                : "附近看不见；" + where + "，就在这一层（Y=" + deposit.workingY() + "）横着挖两格高的通道找";
    }

    // 长程挖矿：先备好挖这种矿的镐，往下挖台阶、横着挖通道，看见了就把看见的那一片挖了捡起来；
    // 看见的那片够不着、挖不下来的格记一阵，整串只坏在那几格时引擎换别处接着拿。
    private Optional<Action> prospect(ItemRequest request, SourceContext context, Deposit deposit) {
        Permissions permissions = context.permissions();
        String dimension = context.characterAt().dimension();
        SpotWork[] work = new SpotWork[1];
        DigsStairsDown.Tunnel tunnel = new DigsStairsDown.Tunnel(deposit.workingY(), deposit.band().minY(),
                blockType -> minables.dropsWanted(request.wanted(), request.dropsFrom(), blockType), request.count(),
                feet -> !inSight(request, at(feet, dimension), permissions).isEmpty(),
                feet -> mineInSight(request, at(feet, dimension), permissions,
                        cell -> work[0].note(dimension, cell), context.digTool(), context.records()));
        // 挖通道的每一格由路决定，不是目标方块，点名工具在这里没有可作用的对象：楼梯照旧自动挑。
        Optional<Action> digging = stairs.tunnelToward(tunnel, permissions);
        if (digging.isEmpty()) return Optional.empty();
        List<Action> steps = new ArrayList<>();
        // 点名了工具就不再先备一把；照点名的挖，不够格如实报。
        if (context.digTool() == null) toolStep(deposit.ore(), request, permissions).ifPresent(steps::add);
        steps.add(digging.get());
        work[0] = new SpotWork(new StepwiseActions("长程挖矿找" + request.wanted().describe(), steps.toArray(Action[]::new)));
        return Optional.of(work[0]);
    }

    // 站在通道里看得见的、许可准挖的那几格要的矿；刚试过做不成的这一阵不算看见。
    private List<MinableSpot> inSight(ItemRequest request, WorldPosition here, Permissions permissions) {
        List<MinableSpot> spots = withoutFailed(
                minables.minable(request.wanted(), request.dropsFrom(), here, SIGHT_RADIUS_BLOCKS), here.dimension());
        return PermittedSpots.screen(spots, MinableSpot::pos, MinableSpot::blockType, permissions, permission).allowed();
    }

    // 看见了：从最近那格起连一批，整脉连锁挖了、挖完一起捡；看见的都不许挖为空。跳过的格交给 givenUp 记下。
    private Optional<Action> mineInSight(ItemRequest request, WorldPosition here, Permissions permissions,
            Consumer<BlockPos> givenUp, DigTool digTool, TaskRecords records) {
        List<MinableSpot> seen = inSight(request, here, permissions);
        if (seen.isEmpty()) return Optional.empty();
        List<BlockPos> batch = batchOf(seen, request.count()).stream().map(MinableSpot::pos).toList();
        return collectBatch(collects, batch, permissions,
                chainable(request, here, SEARCH_RADIUS_BLOCKS, permissions), givenUp, digTool, records);
    }

    // 点名了工具就走带点名的那条路，没点名仍用原来的成批收：测试替身与别的接口只实现旧签名，
    // 无条件走新重载会把没点名的活儿也变成一格一格收，改掉原来的调用序列。
    private static Optional<Action> collectBatch(CollectsBlocks collects, List<BlockPos> cells,
            Permissions permissions, Predicate<BlockPos> chainable, Consumer<BlockPos> givenUp, DigTool digTool,
            TaskRecords records) {
        return collects.collectBatch(cells, permissions, chainable, givenUp, digTool, records);
    }

    private static Optional<Action> collectForChanceDrops(CollectsBlocks collects, List<BlockPos> cells,
            Permissions permissions, Consumer<BlockPos> givenUp, DigTool digTool, TaskRecords records) {
        return collects.collectForChanceDrops(cells, permissions, givenUp, digTool, records);
    }

    private static WorldPosition at(BlockPos feet, String dimension) {
        return new WorldPosition(feet.getX(), feet.getY(), feet.getZ(), dimension);
    }

    // 先备好挖石头的镐（身上没有才去弄），再往下挖楼梯；挖到会掉想要东西的方块才算数。
    // 路线级失败（人在营地里走不出去这类）记入失败路线：下轮不再把人带回营地原样重来。
    private Action digStairs(ItemRequest request, Permissions permissions, WorldPosition here) {
        List<Action> steps = new ArrayList<>();
        toolStep(BURIED_STONE, request, permissions).ifPresent(steps::add);
        steps.add(stairs.digDown(blockType -> minables.dropsWanted(request.wanted(), request.dropsFrom(), blockType),
                request.count(), permissions));
        return new NotesRouteFailure(new StepwiseActions("往下挖楼梯找" + request.wanted().describe(),
                steps.toArray(Action[]::new)), here, failedRoutes);
    }

    /** 连通矿脉或地形从本次搜索半径边缘自然往外延伸时允许顺带并入连锁的余量（格）。 */
    private static final int CHAIN_SPILL_BLOCKS = 16;

    /**
     * 连锁挖一起挖到的每一格都要过：地图上自然长的、挖了掉要的东西、许可准挖、不拆建筑档案里的房子；
     * 选区从搜索半径边缘顺势伸出去一截（{@link #CHAIN_SPILL_BLOCKS} 格以内）的天然地形，只要不在自家或营地范围里，
     * 也一并放行，不因矿脉末端超出计划半径而整批拒掉；非原木地面采掘一律不许漫进自家或营地地面。
     */
    private Predicate<BlockPos> chainable(ItemRequest request, WorldPosition here, int radius, Permissions permissions) {
        double maxRadius = (double) radius + CHAIN_SPILL_BLOCKS;
        double maxDistSqr = maxRadius * maxRadius;
        return pos -> {
            double dx = pos.getX() - here.x();
            double dy = pos.getY() - here.y();
            double dz = pos.getZ() - here.z();
            if (dx * dx + dy * dy + dz * dz > maxDistSqr) return false;
            Optional<String> blockType = minables.minableAt(request.wanted(), request.dropsFrom(), pos);
            if (blockType.isEmpty()) return false;
            WorldPosition at = new WorldPosition(pos.getX(), pos.getY(), pos.getZ(), here.dimension());
            if (permission.structureBlockAt(at).protects()) return false;
            if ((campground.covers(at) || permission.atOwnHome(at)) && !SurfaceMiningPolicy.isLog(blockType.get())) {
                return false;
            }
            return permission.blockAllowed(permissions, PermissionCheck.WorldAction.DIG_BLOCK,
                    at, blockType.get()).isEmpty();
        };
    }

    // 备一把建议用的工具前过料账：石制备不了就改备同类木制的（判断在 WorkToolStock 一处）。
    private Optional<String> affordableWorkTool(String tool, SourceContext context) {
        return workToolStock.affordable(tool, context.characterAt(), context.permissions(), searchRadius(context));
    }

    private int count(WantedItem wanted) {
        return CarriedItems.matching(backpack, offhand, wanted, tags);
    }

    // 引擎正在推进的请求里已经有要这把工具的（正在为做它挖料）：不再先要它，免得为做斧头先要斧头。
    // 正在为做这一类工具攒料（基准的那把，或者改备的同类木制的）：不再先要它，徒手干，不一层套一层地为斧头砍树。
    private boolean makingKindOf(String reference) {
        return inChain(reference) || WorkTools.stoneTier(reference) && inChain(WorkTools.woodenOf(reference));
    }

    private boolean inChain(String toolId) {
        for (ItemRequest outer : chain.get()) {
            if (outer.wanted().matches(toolId, Set.of())) return true;
        }
        return false;
    }

    /** 备工具这一步只是建议：弄不来就算了，接着徒手干。 */
    private static final class TriesFirst implements Action {
        private final Action inner;

        TriesFirst(Action inner) {
            this.inner = inner;
        }

        @Override public ActionStatus tick(TickContext context) {
            ActionStatus status = inner.tick(context);
            return status instanceof ActionStatus.Failed ? ActionStatus.done() : status;
        }

        @Override public void pause() {
            inner.pause();
        }

        @Override public void close() {
            inner.close();
        }

        @Override public Interruptibility interruptibility() {
            return inner.interruptibility();
        }

        @Override public String describe() {
            return inner.describe() + "（备不来就徒手干）";
        }
    }

    // 第一个需要工具的矿：身上没有合用的就先去弄一件；弄不来时这一步以问题失败，整串停在那里。
    // 返回 empty 表示这种方块用手就能挖，不用备工具。
    private Optional<Action> toolStep(String blockType, ItemRequest request, Permissions permissions) {
        Optional<String> required = tools.toolRequired(blockType);
        if (required.isEmpty()) {
            return Optional.empty();
        }
        if (CarriedItems.hasToolThatSuffices(backpack, offhand, blockType, tools)) {
            return Optional.empty();
        }
        WantedItem tool = new WantedItem(required.get());
        return Optional.of(needs.actionForTool(new ItemRequest(tool, 1,
                "采掘" + request.wanted().describe() + "要用的工具"), permissions, null));
    }

    // 挖得动但成批干：先备一把石制工具（砍一片树先做石斧，拿木镐挖石头先换石镐）。开局什么都没有时
    // 先徒手弄够做第一把工具的料（这一趟只挖那几件，引擎清点后再来，那时去备工具）；正在为做这把工具
    // 挖料时不再先要它。工具只是建议：备不来照样徒手干，这一批不因备工具缩小或改路。
    private List<MinableSpot> suggestWorkTool(String blockType, ItemRequest request, SourceContext context,
            List<MinableSpot> certain, List<MinableSpot> batch, List<Action> steps) {
        Optional<String> workTool = workTools.toolFor(blockType, request.count()).filter(tool -> !makingKindOf(tool));
        if (workTool.isEmpty()) return batch;
        int bootstrap = workTools.bootstrap(blockType);
        if (bootstrap > 0) return batchOf(certain, Math.min(request.count(), bootstrap));
        // 备之前过料账：石料不在手边就改备木制的或徒手干，不为建议用的工具去挖楼梯。
        affordableWorkTool(workTool.get(), context).filter(tool -> !inChain(tool)).ifPresent(tool ->
                steps.add(new TriesFirst(needs.actionForTool(new ItemRequest(WantedItem.ofItem(tool), 1,
                        "成批采掘" + request.wanted().describe() + "前先备一把顺手的工具"), context.permissions(),
                        null))));
        return batch;
    }

    /** 从排在最前的一格起连出一批：原木沿竖向连，其余优先连同层或更高处的相邻格，不够再往下一层挖。 */
    static List<MinableSpot> batchOf(List<MinableSpot> spots, int count) {
        return SurfaceMiningPolicy.batchOf(spots, count);
    }

    /** 估算用：这一段要挖的方块，用身上哪件够格的工具挖、撑不撑得住、挖完还剩多少耐久。 */
    @Override public Optional<ToolWear> estimatedDigging(ItemRequest request, SourceQuote.Offer offer,
            SourceContext context) {
        if (offer.digging() == null) return Optional.empty();
        return DiggingDurability.of(backpack, offhand, tools, offer.digging().blockType(),
                offer.digging().blocks(), context.projection());
    }

    /** 这次挖多大范围：任务给了半径就在这个范围里找（给了就不越界），没给用来源自己的默认。 */
    static int searchRadius(SourceContext context) {
        return context.radiusBlocks() == null ? SEARCH_RADIUS_BLOCKS : context.radiusBlocks();
    }

    // 一格不一定掉一件，要挖的格子按"每格掉一件"估；真掉几件以重新清点为准。
    private String riskNote(String blockType) {
        Optional<String> required = tools.toolRequired(blockType);
        boolean hasTool = CarriedItems.hasToolThatSuffices(backpack, offhand, blockType, tools);
        if (required.isPresent() && !hasTool) {
            return "还缺合用的工具（" + required.get() + "），会先去准备一件；一格不一定掉一件";
        }
        return "一格不一定掉一件，挖完以实际捡到的为准";
    }

    // 碰运气挖的报价后面补一句：挖这种方块要的工具身上没有，会先去准备一件。
    private String missingToolNote(String blockType) {
        Optional<String> required = tools.toolRequired(blockType);
        if (required.isEmpty() || CarriedItems.hasToolThatSuffices(backpack, offhand, blockType, tools)) return "";
        return "；还缺合用的工具（" + required.get() + "），会先去准备一件";
    }

    private double distanceToNearest(List<MinableSpot> spots, SourceContext context) {
        var here = context.characterAt();
        double nearest = Double.MAX_VALUE;
        for (MinableSpot spot : spots) {
            BlockPos pos = spot.pos();
            double d = Math.sqrt(Math.pow(pos.getX() - here.x(), 2)
                    + Math.pow(pos.getY() - here.y(), 2)
                    + Math.pow(pos.getZ() - here.z(), 2));
            nearest = Math.min(nearest, d);
        }
        return nearest;
    }
}
