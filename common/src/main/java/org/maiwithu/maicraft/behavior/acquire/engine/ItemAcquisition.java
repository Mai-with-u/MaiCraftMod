// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.engine;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;

import org.maiwithu.maicraft.behavior.acquire.OffhandContents;
import org.maiwithu.maicraft.behavior.acquire.ReadsCharacterPosition;
import org.maiwithu.maicraft.behavior.acquire.ReadsItemTags;
import org.maiwithu.maicraft.behavior.acquire.mining.ToolMaking;
import org.maiwithu.maicraft.behavior.experience.ActionCosts;
import org.maiwithu.maicraft.behavior.experience.AttemptCollector;
import org.maiwithu.maicraft.behavior.acquire.spi.WantedItem;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.spi.ReportsOpening;
import org.maiwithu.maicraft.behavior.acquire.spi.AcquireVia;
import org.maiwithu.maicraft.behavior.acquire.spi.AlongTheWaySpending;
import org.maiwithu.maicraft.behavior.acquire.spi.CookingLeftBehind;
import org.maiwithu.maicraft.behavior.acquire.spi.FailedOnlyAtSpots;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemNeeds;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemSource;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceContext;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceQuote;
import org.maiwithu.maicraft.behavior.acquire.spi.UnreachablePlaces;
import org.maiwithu.maicraft.behavior.acquire.observe.DecisionLog;
import org.maiwithu.maicraft.behavior.acquire.observe.DecisionTrace;
import org.maiwithu.maicraft.behavior.acquire.observe.RecordingRecords;
import org.maiwithu.maicraft.behavior.inventory.InventorySpace;
import org.maiwithu.maicraft.behavior.inventory.ReadsReserveShortages;
import org.maiwithu.maicraft.game.player.BackpackView;
import org.maiwithu.maicraft.kernel.ability.EstimationState;
import org.maiwithu.maicraft.kernel.ability.GoalEstimate;
import org.maiwithu.maicraft.game.interaction.DigTool;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.Interruptibility;
import org.maiwithu.maicraft.kernel.task.TaskRecords;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 拿到物品的引擎：要 N 个东西，问遍所有登记的物品来源，挑总代价最低的路，
 * 用一个来源就重新清点身上的，还缺就重新问——世界在变，箱子里说不定刚放进了货。
 *
 * <p>所有内部用途都走这一个入口，带上用途标签；合成、烧炼要原料，挖矿要工具，
 * 这些内部需求递归回到这里（深度有上限，转圈的请求当场拒绝）。
 * 背包要满时先请腾背包的模型腾地方，用途标签原样传过去。
 * need 返回的动作逐刻推进：问价、腾格子、执行来源，做完算拿到，弄不到以问题失败。
 *
 * <p>一次拿东西从最外层发起到结束算"这一次"：这一次里问遍各来源都没拿到的东西记下来，换一种做法又要到它时
 * 当场按拿不到算，不再重新问一遍（白色羊毛没有，十一种颜色的床就都不用再去找羊）。
 * 里层没拿到时只给外层一句结论，经过交给外层收着，由最外层把各层没拿到的东西摊平讲一次。
 */
public final class ItemAcquisition implements ItemNeeds, StartsAcquisition {

    /**
     * 递归备料的深度上限。原先 4 层（工具 → 锭 → 矿石），机械动力的东西一条链就超过：机械手 → 电子管 →
     * 抛光玫瑰石英 → 玫瑰石英 → 石英与红石 → 红石块，实机做机械手卡在"层数太深"。
     * 转圈有防环、这一次问遍没拿到的有记账，不会无限往下，放到 12 层够模组的中后期链。
     */
    public static final int DEFAULT_MAX_DEPTH = 12;
    /**
     * 来源还在看现场时最多等几刻再问：冷索引大半径的视野扫描要几秒到十几秒才补完，
     * 等看稳的窗口要盖住它；等太久按给不了收场。
     */
    static final int MAX_CONSULT_WAIT_TICKS = 400;
    /** 连续多刻仍在等待视野扫描时每隔这么多刻才重新全源问价一次，避免每 50ms 原样重算。 */
    static final int CONSULT_RECHECK_INTERVAL_TICKS = 5;
    /**
     * 一个来源连着几次只坏在现场几处（这棵树够不着、那块矿挖不下来）、一件没拿到，就当它这次走不通。
     * 玩家常识：连换三处都够不着，这一带先不在这条路上耗了。
     */
    static final int MAX_SPOT_FAILURES = 3;

    private final List<ItemSource> sources;
    private final BackpackView backpack;
    private final OffhandContents offhand;
    private final ReadsItemTags tags;
    private final ReadsCharacterPosition position;
    private final Optional<InventorySpace> space;
    private final int maxDepth;
    /** 决策旁路记录：默认关闭，只有显式开了调试目录的实例才写，不改变拿东西的动作。 */
    private final DecisionLog decisions;
    /** 拿东西途中有没有装好一炉就走：每推进一步看一眼，这一步留下了就整场收场。 */
    private final CookingLeftBehind cookingLeft;
    /** 估算：只问价不拿，和动手时同一套挑路。 */
    private final AcquisitionEstimates estimates;
    /** 问价不拿：来源排做法先后、挑可以互换的原料时用；动手问一轮价时由它记着这一轮问过的原料价、记下问价的账。 */
    private final PriceAsks priceAsks;
    /** 顺路采集的引擎侧：缺口清单加预留还差的几样。 */
    private final AlongTheWay alongTheWay;
    /** 扩展动作经验的收集入口：为每次真实开始的来源动作记一笔，不改变原有挑路与实测代价。 */
    private final AttemptCollector attempts;
    /**
     * 此刻正在推进的请求链，栈顶是最里层：外层的拿东西推进到来源、来源再回引擎要原料时一层层压进来，
     * 这一刻推进完就弹出。防环、限深、接外层记账口都看它。只算正在推进的：建出来还没开始做的备料动作
     * 不在链上，暂停着的另一件事也不在链上，免得它们挡住后来的请求。
     */
    private final AdvancingChain<Run> advancing =
            new AdvancingChain<>(run -> run.request, run -> run.alsoWanted.remaining(), run -> run.forTool);
    /**
     * @param sources  已登记的物品来源，启动时明确登记
     * @param backpack 背包视图：重新清点以它读到的现场为准
     * @param offhand  副手内容，清点时一并算上
     * @param tags     物品标签，按标签要东西时做匹配用
     * @param position 角色位置，问价时告诉各来源从哪里算路程
     * @param space    腾背包的模型；没接上时拿到东西前不腾格子，装不下由来源自己的失败如实上报
     * @param maxDepth 递归备料的深度上限
     */
    public ItemAcquisition(List<ItemSource> sources, BackpackView backpack, OffhandContents offhand,
            ReadsItemTags tags, ReadsCharacterPosition position, Optional<InventorySpace> space, int maxDepth) {
        this(sources, backpack, offhand, tags, position, space, maxDepth, CookingLeftBehind.NONE);
    }

    /** 同上，再接上装炉就走的记录或决策旁路记录。 */
    public ItemAcquisition(List<ItemSource> sources, BackpackView backpack, OffhandContents offhand,
            ReadsItemTags tags, ReadsCharacterPosition position, Optional<InventorySpace> space, int maxDepth,
            CookingLeftBehind cookingLeft) {
        this(sources, backpack, offhand, tags, position, space, maxDepth, cookingLeft, DecisionLog.NONE);
    }
    public ItemAcquisition(List<ItemSource> sources, BackpackView backpack, OffhandContents offhand,
            ReadsItemTags tags, ReadsCharacterPosition position, Optional<InventorySpace> space, int maxDepth,
            CookingLeftBehind cookingLeft, DecisionLog decisions) {
        this(sources, backpack, offhand, tags, position, space, maxDepth, cookingLeft, decisions,
                ReadsReserveShortages.NONE);
    }

    /** 同上，再接上预留：为主需求启动一步采掘时预留还差的几样一起算进顺路采集的缺口。 */
    public ItemAcquisition(List<ItemSource> sources, BackpackView backpack, OffhandContents offhand,
            ReadsItemTags tags, ReadsCharacterPosition position, Optional<InventorySpace> space, int maxDepth,
            CookingLeftBehind cookingLeft, DecisionLog decisions, ReadsReserveShortages reserveShortages) {
        this(sources, backpack, offhand, tags, position, space, maxDepth, cookingLeft, decisions, reserveShortages,
                new ActionCosts(), AttemptCollector.disabled());
    }

    /** 同一角色的开箱、挖矿与备料共用一份实测代价，问价不增加读数。 */
    public ItemAcquisition(List<ItemSource> sources, BackpackView backpack, OffhandContents offhand,
            ReadsItemTags tags, ReadsCharacterPosition position, Optional<InventorySpace> space, int maxDepth,
            CookingLeftBehind cookingLeft, DecisionLog decisions, ReadsReserveShortages reserveShortages,
            ActionCosts costs) {
        this(sources, backpack, offhand, tags, position, space, maxDepth, cookingLeft, decisions, reserveShortages,
                costs, AttemptCollector.disabled());
    }

    /** 生产路径另接扩展动作经验收集入口；默认构造保留给只测原行为的离线替身。 */
    public ItemAcquisition(List<ItemSource> sources, BackpackView backpack, OffhandContents offhand,
            ReadsItemTags tags, ReadsCharacterPosition position, Optional<InventorySpace> space, int maxDepth,
            CookingLeftBehind cookingLeft, DecisionLog decisions, ReadsReserveShortages reserveShortages,
            ActionCosts costs, AttemptCollector attempts) {
        this.cookingLeft = cookingLeft;
        this.decisions = decisions;
        if (attempts == null) throw new IllegalArgumentException("缺少动作经验收集入口");
        this.attempts = attempts;
        this.alongTheWay = new AlongTheWay(reserveShortages);
        this.sources = List.copyOf(sources);
        this.backpack = backpack;
        this.offhand = offhand;
        this.tags = tags;
        this.position = position;
        this.space = space;
        if (maxDepth < 1) throw new IllegalArgumentException("递归深度上限至少为 1：" + maxDepth);
        this.maxDepth = maxDepth;
        // 问价记忆按做法不拿来当原料的那段外层分开记：这段外层不同，做法剔掉的就不同。
        Supplier<List<WantedItem>> outer = () -> outerWanted().stream().map(ItemRequest::wanted).toList();
        this.priceAsks = new PriceAsks(this.sources, position, outer, costs);
        this.estimates = new AcquisitionEstimates(this.sources, position, tags, maxDepth, this.priceAsks, outer);
    }

    // 估算：只问价不拿，按此刻会走的路往下估原料。内部需求不带限定（夜里比床和武器哪个费事）。
    @Override public GoalEstimate estimate(ItemRequest request, Permissions permissions) {
        return estimates.estimate(request, permissions, Scope.ALL);
    }

    @Override public GoalEstimate estimate(ItemRequest request, Permissions permissions, EstimationState before) {
        return estimates.estimate(request, permissions, Scope.ALL, before);
    }

    // obtain 的估算：限定照这次的写法，只管最外层要的那几样；一张单子每样一份，合起来取最重的。
    @Override public GoalEstimate estimate(List<ItemRequest> requests, Permissions permissions, Scope scope) {
        return estimate(requests, permissions, scope, EstimationState.empty());
    }

    // 带前面步骤推演的估算：单子里的几样会按顺序一样样拿，后一样从前一样估完的终点和时刻起算。
    @Override public GoalEstimate estimate(List<ItemRequest> requests, Permissions permissions, Scope scope,
            EstimationState before) {
        return estimates.estimate(requests, permissions, scope, before);
    }

    /** 此刻正在拿的那一串请求，外层在前：路上垫脚不先动它们（拿石镐途中爬坡，不把要做镐的圆石垫掉）。 */
    public List<ItemRequest> inProgress() {
        return advancing.inProgress();
    }

    /** 做法不拿来当原料的那段外层（外层在前）：从最里层往外到最近一次备工具的那一层为止（含）。 */
    public List<ItemRequest> outerWanted() {
        return advancing.outerWanted();
    }

    /** 这一場拿到现在为止试过的办法与结果，由最外层那一场交代；不在拿东西的半路上时为空串。 */
    @Override public String triedSoFar() {
        Run outermost = advancing.peekLast();
        return outermost == null ? "" : Shortage.explanation(outermost.failures.deadEnds, outermost.failures.causes, outermost.unreachable().lines());
    }

    /** 这次要拿东西的动作：逐刻推进，把东西弄进背包算做完，弄不到以问题失败。途径、距离、半径都不限。 */
    public Action need(ItemRequest request, Permissions permissions) {
        return need(request, permissions, Scope.ALL, null, null);
    }

    /**
     * 一次要几样：按单子逐样推进，每样仍走原来那套问价、挑路、重新清点；已经拿够的跳过，
     * 一样弄不到不耽误别的。几样一起开箱拿的事由来源按 {@code alsoWanted} 做。
     */
    public Action needSeveral(List<ItemRequest> requests, Permissions permissions, Scope scope,
            Consumer<String> onDelivered, TaskRecords records) {
        return needSeveral(requests, permissions, scope, onDelivered, records, null);
    }

    /** 同上，并带着目标里点名的挖方块工具：途中挖方块只用那一件。 */
    public Action needSeveral(List<ItemRequest> requests, Permissions permissions, Scope scope,
            Consumer<String> onDelivered, TaskRecords records, DigTool digTool) {
        // 每样仍交给一次拿东西的动作去办，其余还缺的随它一起交给来源（开箱时顺路拿）。
        // 顺路采集的预算账整张单子一本（按单子第一样的估算定最初主线剩余耗时）：一次要几样是一次
        // 主线，逐样各起一场也不重新领——重新问价、断线回来、换到下一样，都是同一本账。
        AlongTheWay.Session budget = new AlongTheWay.Session(
                () -> estimates.estimate(requests.getFirst(), permissions, scope));
        return new SeveralNeeds(List.copyOf(requests), backpack, offhand, tags, (request, alsoWanted) -> {
            Run run = new Run(request, permissions, scope, onDelivered, records, alsoWanted, digTool);
            run.alongTheWayBudget = budget;
            return run;
        });
    }

    /** 带限定的一次拿东西，不接发起任务的记账口：途中腾地方的变化、没能确认的交互都不进任何结果。 */
    public Action need(ItemRequest request, Permissions permissions, Scope scope, Consumer<String> onDelivered) {
        return need(request, permissions, scope, onDelivered, null);
    }

    /**
     * 带限定的一次拿东西：只走指定途径、只考虑愿意走的距离、只在给定的半径里找，
     * 实际拿到东西时把途径报告给回调（结果细节 obtained_via 用它）。
     * 限定只管最外层这一次；来源备料（原料、工具、燃料）仍然问遍所有来源——
     * 指定了"烧炼"不等于烧之前连挖煤都不许。
     *
     * @param records 发起任务的记账口：来源动作里点了没能确认的交互、途中腾地方存了丢了什么，都记进去
     */
    @Override public Action need(ItemRequest request, Permissions permissions, Scope scope,
            Consumer<String> onDelivered, TaskRecords records) {
        return new Run(request, permissions, scope, onDelivered, records, List.of(), null);
    }

    /**
     * 一次拿东西的限定：只走哪些途径、愿意走多远、在多大半径里找。
     * 空的途径集合与 null 的距离、半径都表示不限。
     *
     * @param vias            允许的途径（来源自报的门户）；空集合表示除了只有点名才做的（交易）全部参与
     * @param maxDistanceBlocks 愿意为此走多远（格）；来源报的距离超过它的不参与
     * @param radiusBlocks      容器与采掘的搜索半径（格）；传给来源，给了就不越界
     * @param leavesLongCooking 一炉要烧很久时能不能装好炉就走、到点回来取：obtain 打开，连同它备料的每一层都这样；
     *                          别的能力途中缺料去拿不打开，照旧在炉边等
     */
    public record Scope(Set<String> vias, Double maxDistanceBlocks, Integer radiusBlocks, boolean leavesLongCooking) {

        /** 什么都不限：问遍所有来源，按代价挑；一炉再久也在炉边等。 */
        public static final Scope ALL = new Scope(Set.of(), null, null);

        public Scope {
            vias = Set.copyOf(vias);
        }

        /** 不装炉就走的限定：一炉再久也在炉边等。 */
        public Scope(Set<String> vias, Double maxDistanceBlocks, Integer radiusBlocks) {
            this(vias, maxDistanceBlocks, radiusBlocks, false);
        }

        /** 这条途径这次能不能参与：点名了只走点名的；没点名时按代价自己挑，只有点名才做的（交易）不参与。 */
        public boolean allows(String via) {
            return vias.isEmpty() ? !AcquireVia.onlyWhenNamed(via) : vias.contains(via);
        }
    }

    /** 来源备料时的内部需求：在一条链里时记账口从外层接过来。 */
    @Override public Action actionFor(ItemRequest request, Permissions permissions) {
        return actionFor(request, permissions, null);
    }

    /**
     * 内部需求：深度与防环在动作第一次推进时把守，转圈与过深的请求当场失败。
     * 用东西缺了要拿的、施工缺料这些从任务直接发起的，带上任务的记账口；来源备料不带，接外层的。
     */
    @Override public Action actionFor(ItemRequest request, Permissions permissions, TaskRecords records) {
        return new Run(request, permissions, Scope.ALL, null, records, List.of(), null);
    }

    /** 备一把干活用的工具：引擎记下这一层是备工具，更外层正在拿的东西这一层以里的做法可以拿来当原料。 */
    @Override public Action actionForTool(ItemRequest request, Permissions permissions, TaskRecords records) {
        Run run = new Run(request, permissions, Scope.ALL, null, records, List.of(), null);
        run.forTool = true;
        return run;
    }

    /**
     * 带"这一趟还要的另外几样"的内部需求：备料时把同一张单子里的其它几样带上，开箱时一起拿。
     * 其余与上面那个一样。
     */
    @Override public Action actionFor(ItemRequest request, Permissions permissions, TaskRecords records,
            List<ItemRequest> alsoWanted) {
        return new Run(request, permissions, Scope.ALL, null, records, alsoWanted, null);
    }

    /** 这一次拿东西里已经问遍各来源都没拿到它：看此刻在推进的这一串最外层记下的。 */
    @Override public boolean knownUnobtainable(WantedItem wanted) {
        Run outermost = advancing.peekLast();
        return outermost != null && outermost.failures.unobtainable.containsKey(wanted.specifier());
    }

    @Override public Optional<Action> lookAround(ItemRequest request, Permissions permissions) {
        return priceAsks.lookAround(request, permissions);
    }

    @Override public Optional<Double> nearestDistanceBlocks(ItemRequest request, Permissions permissions) {
        return priceAsks.nearestDistance(request, permissions);
    }

    // 问价不拿：最省的一条路的总代价；不算现做时跳过合成、烧炼。只有点名才做的途径（交易）照旧不参与。
    @Override public Optional<Double> cheapestCost(ItemRequest request, Permissions permissions, boolean includeMaking) {
        return priceAsks.ask(request, permissions, includeMaking).cost();
    }

    // 与 cheapestCost 同一遍问法：问不出价分两种——真没有来路，或只是还没看清现场；做法排先后要把这两种分开。
    @Override public boolean priceStillLooking(ItemRequest request, Permissions permissions, boolean includeMaking) {
        return priceAsks.ask(request, permissions, includeMaking).stillLooking();
    }

    // 排做法候选时一次合并取回最省代价与“还在看现场”，问不出价时不再重复第二遍全源问价。
    @Override public PriceQuote priceOf(ItemRequest request, Permissions permissions, boolean includeMaking) {
        // 直接传回同一次问价的箱位与路程，避免顺路取舍再查一遍所有来源。
        return priceAsks.ask(request, permissions, includeMaking);
    }

    @Override public boolean quoteBudgetExhausted() {
        return priceAsks.budgetExhausted();
    }

    @Override public void markOuterDependency() {
        priceAsks.markOuterDependency();
    }

    /** 一场获取的执行：清点 → 问价挑路 → 腾格子 → 用一个来源 → 再清点，直到够数或路都走完。 */
    private final class Run implements Action {

        private enum Stage { CONSULT, SPACE, RUN }

        private final ItemRequest request;
        /** 问遍来源时已经为"还在看现场"的来源等了几刻。 */
        private int consultWaits;
        /** 上轮问价期间仍在扫描现场的非制造来源探针：等待期间按刻推进建索引，同时跳过大配方重复展开。 */
        private List<PriceAsks.ScanProbe> pendingScanProbes = List.of();
        /** 记录探针时的现场指纹：背包、副手或位置变化时立刻清探针并全源重算。 */
        private String waitingFingerprint;
        private final Permissions permissions;
        private final Scope scope;
        private final Consumer<String> onDelivered;
        /** 发起任务的记账口；null 表示这次拿东西没接，途中的事实不进任何结果。备料的嵌套请求第一次推进时接外层的。 */
        private TaskRecords records;
        /** 第一次推进时核过防环与限深没有。 */
        private boolean started;
        private final AcquisitionFailures failures = new AcquisitionFailures();
        /** 只在最外层用：这一次拿东西里走不到跟前的地方，备料的每一层都不再去问，失败时在最外层合成一句说。 */
        private final UnreachablePlaces unreachable = new UnreachablePlaces();
        /** 当前来源动手前记着几处走不到的地方：多了就是这一步败在走不到跟前。 */
        private int unreachableAtStepStart;
        /** 当前来源动手前一共装炉就走过几回：多了就是这一步留下了一炉。 */
        private int leftAtStepStart;
        private AcquisitionAttempt attempt;
        private boolean childActive;
        private Stage stage = Stage.CONSULT;
        private List<QuoteRound.Chosen> plan = List.of();
        private Action step;
        /** 正在腾地方的那个动作；没在腾为 null。 */
        private Action room;
        private String stepSource;
        private String stepSourceVia;
        private int carriedAtStepStart;
        /** 当前来源动手前身上每样东西各几件：一件要的都没拿到时，比一比说得出进包的是什么。 */
        private Map<String, Integer> carriedByItemAtStepStart = Map.of();
        /** 没能确认的交互转发：只转新交回的，收尾时再问一次也不重复；每次换来源动作换一份（从头计数）。 */
        private UnconfirmedForward unconfirmed;
        /** 拿够了是身上有几件：第一次推进时身上原有的加上这次要多拿的；还没推进过为 -1。 */
        private long target = -1;
        /** 这一趟顺手还要拿的另外几样（同一次要货里还缺的）各要拿到几件；没有为空。 */
        private final AlsoWantedTargets alsoWanted;
        /** 目标里点名的挖方块工具：途中要挖方块时只用那一件；null 按每格代价自动挑。 */
        private final DigTool digTool;
        /** 这一层是为了干活备一把工具：做法不拿来当原料的那段外层看到这一层为止。 */
        private int toolTicks;
        private String toolDimension;
        private boolean forTool;
        /** 最外层这一场拿东西的旁路记录轨迹；备料的里层不重复记。 */
        private final DecisionTrace trace;
        /** 当前来源动作的扩展尝试观测：真实推进才计时，换路后另开一笔。 */
        private final AcquisitionObservation observation = new AcquisitionObservation(attempts);
        // 顺路采集的预算账：第一次启动一步采掘时按自己的估算定下，此后整场一本账，不重新领。
        private AlongTheWay.Session alongTheWayBudget;

        private Run(ItemRequest request, Permissions permissions, Scope scope, Consumer<String> onDelivered,
                TaskRecords records, List<ItemRequest> alsoWanted, DigTool digTool) {
            this.request = request;
            this.permissions = permissions;
            this.scope = scope;
            this.onDelivered = onDelivered;
            this.alsoWanted = new AlsoWantedTargets(request, alsoWanted, backpack, offhand, tags);
            this.alongTheWayBudget = new AlongTheWay.Session(
                    () -> ItemAcquisition.this.estimates.estimate(request, permissions, scope));
            this.digTool = digTool;
            this.trace = advancing.isEmpty() ? decisions.begin(request, CarriedItems.matching(backpack, offhand, request, tags)) : DecisionTrace.NONE;
            // 途中的消耗旁路抄一份进决策记录：记账口原样收每一笔，记录只抄用掉与丢掉的；
            // 发起方没接记账口也包这一层——不进结果的事实，决策记录恰恰最该记。
            this.records = trace.active() ? new RecordingRecords(records, trace) : records;
        }

        // 推进一刻：先压进"正在推进"的链，来源在这一刻里回引擎要原料时才看得见外层；推进完不管成败都弹出。
        @Override public ActionStatus tick(TickContext tick) {
            if (!started) {
                started = true;
                Problem refused = refusedByChain();
                if (refused != null) return settle(refused);
            }
            if (forTool && toolTicks++ == 0) {
                var site = position.currentPosition();
                toolDimension = site == null ? null : site.dimension();
            }
            alsoWanted.start();
            ActionStatus status;
            // 原料在内层独立报价，外层成功不能把同一段时间算第二次。
            if (advancing.peek() != null) advancing.peek().childActive = true;
            advancing.push(this);
            try {
                status = advance(tick);
            } finally {
                advancing.pop();
            }
            // 备工具的整趟账用于判断值不值得做。单个来源只记自身动作，两种估算不能叠加。
            if (forTool && attempt != null && !(status instanceof ActionStatus.Running)) {
                priceAsks.costs.record(ToolMaking.preparation(toolDimension, request.wanted().specifier()),
                        ToolMaking.MAKE_TICKS, toolTicks, status instanceof ActionStatus.Failed);
            }
            if (trace.active()) trace.observe(tick.gameTick(), status, CarriedItems.matching(backpack, offhand, request, tags), position.currentPosition());
            return status instanceof ActionStatus.Failed failed ? settle(failed.problem()) : status;
        }

        // 没拿到：在别人的备料里时，经过交给外层那一场收着，这一场只交一句结论，外层转述时不再整段套进去；
        // 自己就是最外层时交完整的说明，各层没拿到的东西已经摊平写在里面。
        private ActionStatus settle(Problem problem) {
            Run outer = advancing.peek();
            if (outer == null) return ActionStatus.failed(problem);
            outer.failures.causes.add(failures.shortage != null ? failures.shortage : new Shortage(request.wanted().specifier(),
                    request.wanted().describe(), Math.max(1, request.count()), request.purpose(), List.of(problem.message()),
                    failures.causes));
            return ActionStatus.failed(new Problem(problem.kind(), problem.headline(), problem.suggestion()));
        }

        // 第一次推进时看外层：这一次前面已经问遍各来源没拿到的，当场按拿不到算，不再问一遍；
        // 同一样东西已经在链上是转了圈，链已经到深度上限是层数太深，都当场失败；
        // 来源备料没带记账口时接住外层的，同一条链是同一个任务发起的，事实记进一处。
        private Problem refusedByChain() {
            Run outermost = advancing.peekLast();
            Shortage known = outermost == null ? null
                    : outermost.failures.unobtainable.get(request.wanted().specifier());
            List<String> active = advancing.innerFirstView().stream()
                    .map(run -> run.request.wanted().specifier()).toList();
            Problem refusal = failures.chainRefusal(request, active, known, advancing.depth(), maxDepth);
            if (refusal == null && records == null && !advancing.isEmpty()) records = advancing.peek().records;
            return refusal;
        }

        private ActionStatus advance(TickContext tick) {
            int carried = CarriedItems.matching(backpack, offhand, request, tags);
            if (target < 0) {
                // 请求的数量是"这次再多拿几件"：从第一次推进时身上原有的起算，原有的不算这次拿到的。
                target = CarriedItems.targetCount(carried, request);
            }
            // 正在用一个来源：东西进了背包也先让它把这一步做完（放好光标、关上界面这类收尾都在里面），
            // 再回来清点、记下这次走的途径；"数够就收工"只在没在用来源时判断。来源各有自己的期限，
            // 被打断、取消时照旧由 pause、close 立刻收尾，不在这里等。
            if (stage == Stage.RUN) {
                return runStep(tick);
            }
            // 腾地方腾到一半（界面开着、投掷在等确认）也先让它做完，不半路撒手。
            if (stage == Stage.SPACE && room != null) {
                return makeRoom(tick);
            }
            if (carried >= target) {
                return ActionStatus.done();
            }
            return switch (stage) {
                // 重新清点后还缺：问遍来源，世界可能已经变了，每一轮按刻号与现场指纹做同刻无环复用与扫描节流。
                case CONSULT -> consult(carried, tick.gameTick());
                case SPACE -> makeRoom(tick);
                case RUN -> runStep(tick);
            };
        }

        // 这一轮问价在这一刻里同步算完：有非制造扫描探针时每刻只推进探针保证冷索引原速建段、
        // 不反复展开大配方；无底层探针时按间隔复查；一旦探针扫完（当刻结果已在记忆中）或现场变化立刻全源重算。
        private ActionStatus consult(int carried, long gameTick) {
            String fingerprint = consultFingerprint(carried);
            if (consultWaits >= 1 && consultWaits < MAX_CONSULT_WAIT_TICKS) {
                if (!fingerprint.equals(waitingFingerprint)) {
                    pendingScanProbes = List.of();
                } else if (pendingScanProbes.isEmpty()
                        && consultWaits >= 2 && (consultWaits - 1) % CONSULT_RECHECK_INTERVAL_TICKS != 0) {
                    consultWaits++;
                    return ActionStatus.progressed();
                }
            }
            return trace.timeQuote(() -> priceAsks.duringConsult(request.just(CarriedItems.missing(target, carried)), gameTick, fingerprint, () -> {
                if (consultWaits >= 1 && consultWaits < MAX_CONSULT_WAIT_TICKS && !pendingScanProbes.isEmpty()) {
                    pendingScanProbes = priceAsks.probePendingScans(pendingScanProbes, digTool, unreachable());
                    if (!pendingScanProbes.isEmpty()) {
                        consultWaits++;
                        return ActionStatus.progressed();
                    }
                }
                return quoteAndChoose(carried, fingerprint, gameTick);
            }));
        }

        private String consultFingerprint(int carried) {
            Run outermost = advancing.peekLast();
            Set<String> knownNo = outermost == null ? Set.of() : outermost.failures.unobtainable.keySet();
            List<String> outerPrefer = new ArrayList<>();
            for (Run run : advancing.innerFirstView()) outerPrefer.addAll(run.request.prefer());
            return PriceAsks.stateFingerprint(position.currentPosition(), backpack, offhand, carried,
                    knownNo, outerPrefer, failures.excluded.size(), unreachable().size(), digTool);
        }

        // 问遍所有来源：给得了的按代价排队，给不了的记下原因，超出许可的原样带问题。
        private ActionStatus quoteAndChoose(int carried, String fingerprint, long gameTick) {
            int stillNeeded = CarriedItems.missing(target, carried);
            ItemRequest askReq = request.just(stillNeeded);
            SourceContext context = SourceContext.scoped(position.currentPosition(), permissions,
                    scope.radiusBlocks(), scope.maxDistanceBlocks()).withDigTool(digTool).withUnreachable(unreachable());
            List<QuoteRound.Answered> answers = new ArrayList<>();
            for (ItemSource source : sources) {
                if (failures.excluded.contains(source.describe())) continue;
                if (!scope.allows(source.via().name())) {
                    // via 指定了别条路：这条不参与，也不算"问过没货"，不必写进结果。
                    continue;
                }
                // 统一经带 AskFrame 追踪的记忆化入口问价：同步收集未扫完的扫描探针并防范降级/预算截断污染缓存。
                QuoteQuestion question = priceAsks.questionOf(source, askReq, permissions, false, scope);
                answers.add(new QuoteRound.Answered(source,
                        priceAsks.quoteRemembered(source, question, askReq, context)));
            }
            QuoteRound.Sorted sorted = OfferExperience.reorder(attempts, request, context, gameTick, stillNeeded,
                    QuoteRound.sort(answers, stillNeeded, scope.maxDistanceBlocks(), failures.excluded,
                            name -> failures.spotFailures.getOrDefault(name, 0)));
            // 有来源还没看清现场（视野扫描还在补新方块）：先等它看完再排做法。冷索引时看得见的来源
            // 要几秒才报得出价，拿着只有记忆来源的报价先定路，会为眼前的树绕去远处的深箱。
            // 等着看清现场算真实进展（和找东西等视野看稳一样）：这一段有上限，不记的话停滞闸短的任务
            // （用东西缺一件去拿，十秒没进展就判卡住）会在看清之前先把整件事掐掉。
            if (sorted.stillLooking() && ++consultWaits <= MAX_CONSULT_WAIT_TICKS) {
                pendingScanProbes = priceAsks.scanProbes();
                waitingFingerprint = fingerprint;
                return ActionStatus.progressed();
            }
            pendingScanProbes = List.of();
            waitingFingerprint = null;
            plan = sorted.candidates();
            if (trace.active()) trace.plan(QuoteRound.describe(plan), QuoteRound.evidenceOf(sorted.considered()));
            if (plan.isEmpty()) {
                // 等满了还在看现场、或所有来源都给不了：按各自的理由如实收场。
                return ActionStatus.failed(failures.noWayProblem(sorted.refusals(), request, scope,
                        CarriedItems.missing(target, carried), advancing.last().failures, unreachable));
            }
            consultWaits = 0;
            stage = Stage.SPACE;
            // 问完价、定下路线只是换了想法：身体没动、东西没进包，不算真实进展。
            // 算进展的话，首选来源一直接不下时每轮重新问价都会给停滞守卫续命，身体站桩也判不出卡住。
            return ActionStatus.running();
        }

        // 拿东西前先腾一格：要拿的东西本身不往外挪。腾的时候存了什么、点了没能确认的，
        // 由腾地方的动作直接记进发起任务的结果。
        private ActionStatus makeRoom(TickContext tick) {
            if (space.isEmpty()) {
                return startStep(tick.gameTick());
            }
            // 要拿的东西能全并进身上已有的半堆（挖圆石时身上已有 30 块）：不用空格，直接去拿，
            // 不为它先存箱子或丢东西。只认确切物品；按标签要的不知道会拿到哪种，照旧先腾一格。
            if (room == null && CarriedItems.fitsIntoPartialStacks(backpack, request,
                    CarriedItems.missing(target, CarriedItems.matching(backpack, offhand, request, tags)))) {
                return startStep(tick.gameTick());
            }
            if (room == null) {
                Set<String> keep = request.wanted().isTag() ? Set.of() : Set.of(request.wanted().itemId());
                room = space.get().makeRoom(1, request.purpose(), keep, permissions,
                        records != null ? records : TaskRecords.NONE);
            }
            return switch (room.tick(tick)) {
                case ActionStatus.Running running -> running;
                case ActionStatus.Done done -> {
                    room.close();
                    room = null;
                    yield startStep(tick.gameTick());
                }
                case ActionStatus.Failed failed -> {
                    room.close();
                    room = null;
                    // 腾背包如实失败：不再向调用方征求"动贵重品"的同意（同意没有通路可送回来），
                    // 腾地方的现场建议（能丢的候选、能存的容器、处置能力名）原样带上，处置后重新下达。
                    yield ActionStatus.failed(Problem.of(Problem.Kind.INVENTORY_FULL,
                            "背包腾不出来，装不下为「" + request.purpose() + "」要拿的东西：" + failed.problem().message(),
                            failed.problem().suggestion()));
                }
            };
        }

        // 推进当前来源一步；做完就回到清点，做砸了把这个来源划掉、重新问价换下一个；只坏在现场几处的不划，换别处接着拿。
        private ActionStatus runStep(TickContext tick) {
            childActive = false;
            ActionStatus status = step.tick(tick);
            attempt.advanced(childActive);
            observation.advance(tick.gameTick(), !childActive);
            // 现场同步到的件数只属于这一站。下一站会按实际进包量重新清点缺口。
            int first = !(status instanceof ActionStatus.Running) && step instanceof ReportsOpening opened
                    ? opened.firstCount().orElse(-1) : -1;
            if (first >= 0 && trace.active()) trace.opened(first, CarriedItems.missing(target, carriedAtStepStart));
            if (cookingLeft.timesLeft() > leftAtStepStart) {
                step.close();
                unconfirmed.forwardFrom(step, records);
                if (onDelivered != null && CarriedItems.matching(backpack, offhand, request, tags) > carriedAtStepStart) {
                    onDelivered.accept(stepSourceVia);
                }
                observation.leftCooking(CarriedItems.matching(backpack, offhand, request, tags), target);
                step = null;
                stage = Stage.CONSULT;
                return ActionStatus.failed(cookingLeft.lastLeft());
            }
            return switch (status) {
                case ActionStatus.Running running -> running;
                case ActionStatus.Done done -> {
                    // 来源动作里点了但没能确认结果的交互先交回，白跑与失败的归并都不吞掉它。
                    unconfirmed.forwardFrom(step, records);
                    // 白跑一趟（来源说能拿、实际一件没进背包）也划掉并记下一笔，不然会围着空箱子转圈。
                    int carried = CarriedItems.matching(backpack, offhand, request, tags);
                    attempt.finish(priceAsks.costs, false, carried > carriedAtStepStart,
                            first == 0 && plan.getFirst().offer().countUnknown());
                    observation.done(tick.gameTick(), carried, carriedAtStepStart, target,
                            first == 0 && plan.getFirst().offer().countUnknown());
                    if (carried <= carriedAtStepStart) {
                        failures.excluded.add(stepSource);
                        // 可能背包装不下，也可能是别的来源没有产出，没进货本身不能证明空箱。
                        if (trace.active()) trace.fellBack(stepSource, "no_gain");
                        failures.deadEnds.add(stepSource + "（做完了，但一件都没拿到" + CarriedItems.describeOtherGains(carriedByItemAtStepStart, backpack, offhand, request) + "）");
                    } else {
                        failures.spotFailures.remove(stepSource);
                        // 真有东西进了背包：这条途径记进 obtained_via。
                        if (onDelivered != null) onDelivered.accept(stepSourceVia);
                    }
                    stage = Stage.CONSULT;
                    yield ActionStatus.progressed();
                }
                case ActionStatus.Failed failed -> {
                    unconfirmed.forwardFrom(step, records);
                    // 只坏在现场几处（坡上那棵树顶的原木够不着、那块煤挖不下来）：来源已经把那几处记下，
                    // 换别的格、别的树、别的矿还能接着拿，不把整个来源划掉；连着几次都这样才当它这次走不通。
                    boolean onlySpots = step instanceof FailedOnlyAtSpots spots && spots.onlyThoseSpotsFailed();
                    failures.failedAt(plan.getFirst().offer(), onlySpots, first);
                    // 一件要的都没拿到、却有别的进了包（按掉落线索挖了模组矿，掉的是别的）：如实写进了什么。
                    boolean gainedWanted = CarriedItems.matching(backpack, offhand, request, tags) > carriedAtStepStart;
                    attempt.finish(priceAsks.costs, true, gainedWanted,
                            first == 0 && plan.getFirst().offer().countUnknown());
                    observation.failed(tick.gameTick(), CarriedItems.matching(backpack, offhand, request, tags),
                            carriedAtStepStart, target, first == 0 && plan.getFirst().offer().countUnknown(),
                            failed.problem().kind());
                    // 败在走不到跟前：那一处连同经过已经记下，失败时在最外层合成一句说，这里不每样原料各抄一遍。
                    if (trace.active()) trace.fellBack(stepSource, first == 0 && failed.problem().kind() == Problem.Kind.NOT_FOUND
                            ? "empty_chest" : failed.problem().kind().name());
                    if (unreachable().size() == unreachableAtStepStart) {
                        failures.deadEnds.add(stepSource + "（" + failed.problem().message() + (gainedWanted ? ""
                                : CarriedItems.describeOtherGains(carriedByItemAtStepStart, backpack, offhand, request)) + "）");
                    }
                    // 收尾时出了岔子，但这一步里东西确实进了背包：途径照记，不说成"身上已有的"。
                    if (onDelivered != null && gainedWanted) {
                        onDelivered.accept(stepSourceVia);
                    }
                    stage = Stage.CONSULT;
                    yield ActionStatus.progressed();
                }
            };
        }

        private ActionStatus startStep(long gameTick) {
            // 能不能装炉就走看最外层那一场：obtain 打开的，备料的每一层都跟着。
            Run outermost = advancing.peekLast();
            boolean leaves = (outermost == null ? scope : outermost.scope).leavesLongCooking();
            QuoteRound.Chosen planned = plan.getFirst();
            trace.chosen(planned.source().describe(), planned.source().via().name(), planned.offer());
            // 只在最外层（主需求自己）启动一步采掘时顺路：缺口清单加上预留还差的几样并带上预算账；
            // 备料的里层与开箱顺路取货不掺进来，一次绕行也不生成第二次。
            List<ItemRequest> gaps = alsoWanted.remaining();
            boolean miningStep = planned.source().via() == AcquireVia.MINE && outermost == this;
            SourceContext context = new SourceContext(position.currentPosition(), permissions, scope.radiusBlocks(),
                    scope.maxDistanceBlocks(), ExceptOutermostGain.booked(records,
                        outermost == null ? null : outermost.request.wanted(), tags, outermost != null),
                    gaps, digTool, unreachable(), leaves);
            if (miningStep) {
                context = context.withAlongTheWay(outermost.alongTheWayBudget.get(),
                        alongTheWay.gapsForMining(request, gaps));
            }
            int stillNeeded = CarriedItems.missing(target, CarriedItems.matching(backpack, offhand, request, tags));
            Optional<Action> begun = planned.source()
                    .begin(request.just(Math.max(1, stillNeeded)), planned.offer(), context);
            if (begun.isEmpty()) {
                // 来源接不下这次执行（报价时选的做法动手时已经不在、设施没了）：划掉换下一个，下一轮重新问价。
                // 也记一笔经过，不然全部来源都这样走完时，失败说明里一条原因都没有（实机做床失败只剩一句"问过各来源都拿不到"）。
                // 只划掉这一份接不下的报价：同一来源下另有别的候选时还能接着试。
                failures.excluded.add(QuoteRound.offerKey(planned.offer()));
                if (trace.active()) trace.fellBack(planned.offer().source(), "stale_offer");
                failures.deadEnds.add(planned.offer().source() + "（接不下这次执行，动手时现场对不上了）");
                stage = Stage.CONSULT;
                // 这个来源接不下、换下一个也是换了想法再试，不算真实进展，不让停滞守卫的计时清零。
                return ActionStatus.running();
            }
            attempt = new AcquisitionAttempt(planned.source(), request, context, planned.offer());
            List<Run> stack = advancing.innerFirstView();
            observation.begin(planned.source(), request, context, planned.offer(), gameTick,
                    stack.size() > 1 ? stack.get(1).observation : null);
            step = begun.get();
            stepSource = planned.offer().source();
            stepSourceVia = planned.source().via().name();
            carriedAtStepStart = CarriedItems.matching(backpack, offhand, request, tags);
            carriedByItemAtStepStart = CarriedItems.byItem(backpack, offhand);
            unreachableAtStepStart = unreachable().size();
            leftAtStepStart = cookingLeft.timesLeft();
            // 每次换来源动作换一份转发（动作自己的没能确认交互从头计数），收尾再问也不重复。
            unconfirmed = new UnconfirmedForward();
            stage = Stage.RUN;
            // 起了一步还没有世界效果；走没走动、拿没拿到由这一步自己的推进状态如实报告。
            return ActionStatus.running();
        }

        @Override public void pause() {
            if (step != null) step.pause();
            if (room != null) room.pause();
        }

        // 此刻能不能被生存需求打断，照手上正在做的那一件说，按同一套打断规则交给外面的任务：
        // 在用来源就转交来源动作自己报的（站在终端前等成品、关着界面等熔炉、在取货口等包裹是空当，
        // 点到一半、光标上拿着东西停不得）；在腾地方就转交腾地方的动作；在问价、换下一个来源时手上没有
        // 进行中的动作，是两件事之间的空当，饿了吃一口这类不急的事可以插进来。
        @Override public Interruptibility interruptibility() {
            if (stage == Stage.RUN && step != null) return step.interruptibility();
            if (room != null) return room.interruptibility();
            return Interruptibility.BETWEEN_ACTIONS;
        }

        @Override public void close() {
            if (step != null) {
                step.close();
                // 收尾时才记下的没能确认交互（界面刚被关那一类）也交回去，不悄悄丢掉。
                unconfirmed.forwardFrom(step, records);
                step = null;
            }
            // 腾地方可能还在半路上：收掉它，开着的界面请游戏关上，没等到确认的交互照实记进结果。
            if (room != null) {
                room.close();
                room = null;
            }
            observation.cancelled(CarriedItems.matching(backpack, offhand, request, tags), target);
            trace.abandon();
        }

        @Override public String describe() {
            return switch (stage) {
                case CONSULT -> "在问各来源哪里能拿到" + request.wanted().describe()
                        + "（" + request.purpose() + "）";
                case SPACE -> "在为装下" + request.wanted().describe() + "腾背包"
                        + (room == null ? "" : "：" + room.describe());
                case RUN -> "正在用" + stepSource + "拿" + request.wanted().describe()
                        + "：" + step.describe();
            };
        }

        // 这一次拿东西里走不到跟前的地方：最外层那一场的那一份，备料的每一层共用。
        private UnreachablePlaces unreachable() {
            Run outermost = advancing.peekLast();
            return outermost == null ? unreachable : outermost.unreachable;
        }

    }
}
