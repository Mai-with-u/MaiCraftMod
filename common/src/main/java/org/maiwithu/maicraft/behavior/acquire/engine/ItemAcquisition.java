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
    /**
     * 一个来源连着几次只坏在现场几处（这棵树够不着、那块矿挖不下来）、一件没拿到，就当它这次走不通。
     * 玩家常识：连换三处都够不着，这一带先不在这条路上耗了。
     */
    static final int MAX_SPOT_FAILURES = 3;

    final List<ItemSource> sources;
    final BackpackView backpack;
    final OffhandContents offhand;
    final ReadsItemTags tags;
    final ReadsCharacterPosition position;
    final Optional<InventorySpace> space;
    final int maxDepth;
    /** 决策旁路记录：默认关闭，只有显式开了调试目录的实例才写，不改变拿东西的动作。 */
    final DecisionLog decisions;
    /** 拿东西途中有没有装好一炉就走：每推进一步看一眼，这一步留下了就整场收场。 */
    final CookingLeftBehind cookingLeft;
    /** 估算：只问价不拿，和动手时同一套挑路。 */
    final AcquisitionEstimates estimates;
    /** 问价不拿：来源排做法先后、挑可以互换的原料时用；动手问一轮价时由它记着这一轮问过的原料价、记下问价的账。 */
    final PriceAsks priceAsks;
    /** 顺路采集的引擎侧：缺口清单加预留还差的几样。 */
    final AlongTheWay alongTheWay;
    /** 扩展动作经验的收集入口：为每次真实开始的来源动作记一笔，不改变原有挑路与实测代价。 */
    final AttemptCollector attempts;
    /**
     * 此刻正在推进的请求链，栈顶是最里层：外层的拿东西推进到来源、来源再回引擎要原料时一层层压进来，
     * 这一刻推进完就弹出。防环、限深、接外层记账口都看它。只算正在推进的：建出来还没开始做的备料动作
     * 不在链上，暂停着的另一件事也不在链上，免得它们挡住后来的请求。
     */
    final AdvancingChain<AcquisitionRun> advancing =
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

    /** 同上，再接上预留：为主需求启动一步采掘时预留还差的几样一起算进顺路采集的缺口。
     * 仅供测试：动作经验不带世界时钟（时刻一直是 -1），不接经验学习，问价与估时只按原始估算。 */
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
        AcquisitionRun outermost = advancing.peekLast();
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
            AcquisitionRun run = new AcquisitionRun(this, request, permissions, scope, onDelivered, records, alsoWanted, digTool);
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
        return new AcquisitionRun(this, request, permissions, scope, onDelivered, records, List.of(), null);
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
        return new AcquisitionRun(this, request, permissions, Scope.ALL, null, records, List.of(), null);
    }

    /** 备一把干活用的工具：引擎记下这一层是备工具，更外层正在拿的东西这一层以里的做法可以拿来当原料。 */
    @Override public Action actionForTool(ItemRequest request, Permissions permissions, TaskRecords records) {
        AcquisitionRun run = new AcquisitionRun(this, request, permissions, Scope.ALL, null, records, List.of(), null);
        run.forTool = true;
        return run;
    }

    /**
     * 带"这一趟还要的另外几样"的内部需求：备料时把同一张单子里的其它几样带上，开箱时一起拿。
     * 其余与上面那个一样。
     */
    @Override public Action actionFor(ItemRequest request, Permissions permissions, TaskRecords records,
            List<ItemRequest> alsoWanted) {
        return new AcquisitionRun(this, request, permissions, Scope.ALL, null, records, alsoWanted, null);
    }

    /** 这一次拿东西里已经问遍各来源都没拿到它：看此刻在推进的这一串最外层记下的。 */
    @Override public boolean knownUnobtainable(WantedItem wanted) {
        AcquisitionRun outermost = advancing.peekLast();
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

}
