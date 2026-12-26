// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.engine;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;

import org.maiwithu.maicraft.behavior.acquire.OffhandContents;
import org.maiwithu.maicraft.behavior.acquire.ReadsCharacterPosition;
import org.maiwithu.maicraft.behavior.acquire.ReadsItemTags;
import org.maiwithu.maicraft.behavior.acquire.mining.ToolMaking;
import org.maiwithu.maicraft.behavior.acquire.spi.AcquireVia;
import org.maiwithu.maicraft.behavior.acquire.spi.FailedOnlyAtSpots;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemSource;
import org.maiwithu.maicraft.behavior.acquire.spi.ReportsOpening;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceContext;
import org.maiwithu.maicraft.behavior.acquire.spi.UnreachablePlaces;
import org.maiwithu.maicraft.behavior.acquire.observe.DecisionTrace;
import org.maiwithu.maicraft.behavior.acquire.observe.RecordingRecords;
import org.maiwithu.maicraft.behavior.inventory.InventorySpace;
import org.maiwithu.maicraft.game.interaction.DigTool;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.Interruptibility;
import org.maiwithu.maicraft.kernel.task.TaskRecords;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.behavior.acquire.engine.ItemAcquisition.Scope;

/** 一场获取的执行：清点 → 问价挑路 → 腾格子 → 用一个来源 → 再清点，直到够数或路都走完。 */
final class AcquisitionRun implements Action {

    /** 连续多刻仍在等待视野扫描时每隔这么多刻才重新全源问价一次，避免每 50ms 原样重算。 */
    static final int CONSULT_RECHECK_INTERVAL_TICKS = 5;

    /** 这场运行所属的引擎：问价、推进链、实测代价与各来源都从它来。 */
    private final ItemAcquisition engine;

    private enum Stage { CONSULT, SPACE, RUN }

    final ItemRequest request;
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
    final AcquisitionFailures failures = new AcquisitionFailures();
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
    final AlsoWantedTargets alsoWanted;
    /** 目标里点名的挖方块工具：途中要挖方块时只用那一件；null 按每格代价自动挑。 */
    private final DigTool digTool;
    /** 这一层是为了干活备一把工具：做法不拿来当原料的那段外层看到这一层为止。 */
    private int toolTicks;
    private String toolDimension;
    boolean forTool;
    /** 最外层这一场拿东西的旁路记录轨迹；备料的里层不重复记。 */
    private final DecisionTrace trace;
    /** 当前来源动作的扩展尝试观测：真实推进才计时，换路后另开一笔。 */
    private final AcquisitionObservation observation;
    // 顺路采集的预算账：第一次启动一步采掘时按自己的估算定下，此后整场一本账，不重新领。
    AlongTheWay.Session alongTheWayBudget;

    AcquisitionRun(ItemAcquisition engine, ItemRequest request, Permissions permissions, Scope scope,
            Consumer<String> onDelivered, TaskRecords records, List<ItemRequest> alsoWanted, DigTool digTool) {
        this.engine = engine;
        this.request = request;
        this.observation = new AcquisitionObservation(engine.attempts);
        this.permissions = permissions;
        this.scope = scope;
        this.onDelivered = onDelivered;
        this.alsoWanted = new AlsoWantedTargets(request, alsoWanted, engine.backpack, engine.offhand, engine.tags);
        this.alongTheWayBudget = new AlongTheWay.Session(
                () -> engine.estimates.estimate(request, permissions, scope));
        this.digTool = digTool;
        this.trace = engine.advancing.isEmpty() ? engine.decisions.begin(request, CarriedItems.matching(engine.backpack, engine.offhand, request, engine.tags)) : DecisionTrace.NONE;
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
            var site = engine.position.currentPosition();
            toolDimension = site == null ? null : site.dimension();
        }
        alsoWanted.start();
        ActionStatus status;
        // 原料在内层独立报价，外层成功不能把同一段时间算第二次。
        if (engine.advancing.peek() != null) engine.advancing.peek().childActive = true;
        engine.advancing.push(this);
        try {
            status = advance(tick);
        } finally {
            engine.advancing.pop();
        }
        // 备工具的整趟账用于判断值不值得做。单个来源只记自身动作，两种估算不能叠加。
        if (forTool && attempt != null && !(status instanceof ActionStatus.Running)) {
            engine.priceAsks.costs.record(ToolMaking.preparation(toolDimension, request.wanted().specifier()),
                    ToolMaking.MAKE_TICKS, toolTicks, status instanceof ActionStatus.Failed);
        }
        if (trace.active()) trace.observe(tick.gameTick(), status, CarriedItems.matching(engine.backpack, engine.offhand, request, engine.tags), engine.position.currentPosition());
        return status instanceof ActionStatus.Failed failed ? settle(failed.problem()) : status;
    }

    // 没拿到：在别人的备料里时，经过交给外层那一场收着，这一场只交一句结论，外层转述时不再整段套进去；
    // 自己就是最外层时交完整的说明，各层没拿到的东西已经摊平写在里面。
    private ActionStatus settle(Problem problem) {
        AcquisitionRun outer = engine.advancing.peek();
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
        AcquisitionRun outermost = engine.advancing.peekLast();
        Shortage known = outermost == null ? null
                : outermost.failures.unobtainable.get(request.wanted().specifier());
        List<String> active = engine.advancing.innerFirstView().stream()
                .map(run -> run.request.wanted().specifier()).toList();
        Problem refusal = failures.chainRefusal(request, active, known, engine.advancing.depth(), engine.maxDepth);
        if (refusal == null && records == null && !engine.advancing.isEmpty()) records = engine.advancing.peek().records;
        return refusal;
    }

    private ActionStatus advance(TickContext tick) {
        int carried = CarriedItems.matching(engine.backpack, engine.offhand, request, engine.tags);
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
        if (consultWaits >= 1 && consultWaits < ItemAcquisition.MAX_CONSULT_WAIT_TICKS) {
            if (!fingerprint.equals(waitingFingerprint)) {
                pendingScanProbes = List.of();
            } else if (pendingScanProbes.isEmpty()
                    && consultWaits >= 2 && (consultWaits - 1) % CONSULT_RECHECK_INTERVAL_TICKS != 0) {
                consultWaits++;
                return ActionStatus.progressed();
            }
        }
        return trace.timeQuote(() -> engine.priceAsks.duringConsult(request.just(CarriedItems.missing(target, carried)), gameTick, fingerprint, () -> {
            if (consultWaits >= 1 && consultWaits < ItemAcquisition.MAX_CONSULT_WAIT_TICKS && !pendingScanProbes.isEmpty()) {
                pendingScanProbes = engine.priceAsks.probePendingScans(pendingScanProbes, digTool, unreachable());
                if (!pendingScanProbes.isEmpty()) {
                    consultWaits++;
                    return ActionStatus.progressed();
                }
            }
            return quoteAndChoose(carried, fingerprint, gameTick);
        }));
    }

    private String consultFingerprint(int carried) {
        AcquisitionRun outermost = engine.advancing.peekLast();
        Set<String> knownNo = outermost == null ? Set.of() : outermost.failures.unobtainable.keySet();
        List<String> outerPrefer = new ArrayList<>();
        for (AcquisitionRun run : engine.advancing.innerFirstView()) outerPrefer.addAll(run.request.prefer());
        return PriceAsks.stateFingerprint(engine.position.currentPosition(), engine.backpack, engine.offhand, carried,
                knownNo, outerPrefer, failures.excluded.size(), unreachable().size(), digTool);
    }

    // 问遍所有来源：给得了的按代价排队，给不了的记下原因，超出许可的原样带问题。
    private ActionStatus quoteAndChoose(int carried, String fingerprint, long gameTick) {
        int stillNeeded = CarriedItems.missing(target, carried);
        ItemRequest askReq = request.just(stillNeeded);
        SourceContext context = SourceContext.scoped(engine.position.currentPosition(), permissions,
                scope.radiusBlocks(), scope.maxDistanceBlocks()).withDigTool(digTool).withUnreachable(unreachable());
        List<QuoteRound.Answered> answers = new ArrayList<>();
        for (ItemSource source : engine.sources) {
            if (failures.excluded.contains(source.describe())) continue;
            if (!scope.allows(source.via().name())) {
                // via 指定了别条路：这条不参与，也不算"问过没货"，不必写进结果。
                continue;
            }
            // 统一经带 AskFrame 追踪的记忆化入口问价：同步收集未扫完的扫描探针并防范降级/预算截断污染缓存。
            QuoteQuestion question = engine.priceAsks.questionOf(source, askReq, permissions, false, scope);
            answers.add(new QuoteRound.Answered(source,
                    engine.priceAsks.quoteRemembered(source, question, askReq, context)));
        }
        // 经验已经由问价入口写进每份报价的可比总价；这里始终按完整方案挑组合与连走顺序。
        QuoteRound.Sorted sorted = QuoteRound.sort(answers, stillNeeded, scope.maxDistanceBlocks(),
                failures.excluded, name -> failures.spotFailures.getOrDefault(name, 0));
        // 有来源还没看清现场（视野扫描还在补新方块）：先等它看完再排做法。冷索引时看得见的来源
        // 要几秒才报得出价，拿着只有记忆来源的报价先定路，会为眼前的树绕去远处的深箱。
        // 等着看清现场算真实进展（和找东西等视野看稳一样）：这一段有上限，不记的话停滞闸短的任务
        // （用东西缺一件去拿，十秒没进展就判卡住）会在看清之前先把整件事掐掉。
        if (sorted.stillLooking() && ++consultWaits <= ItemAcquisition.MAX_CONSULT_WAIT_TICKS) {
            pendingScanProbes = engine.priceAsks.scanProbes();
            waitingFingerprint = fingerprint;
            return ActionStatus.progressed();
        }
        pendingScanProbes = List.of();
        waitingFingerprint = null;
        // 只剩一件时可在同批合法候选里按失败后的完整恢复路径重排第一来源；证据不足或预算耗尽保留原方案。
        plan = SourceRecovery.refine(engine.attempts, request, context, sorted, stillNeeded);
        if (trace.active()) trace.plan(QuoteRound.describe(plan), QuoteRound.evidenceOf(sorted.considered()));
        if (plan.isEmpty()) {
            // 等满了还在看现场、或所有来源都给不了：按各自的理由如实收场。
            return ActionStatus.failed(failures.noWayProblem(sorted.refusals(), request, scope,
                    CarriedItems.missing(target, carried), engine.advancing.last().failures, unreachable));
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
        if (engine.space.isEmpty()) {
            return startStep(tick.gameTick());
        }
        // 要拿的东西能全并进身上已有的半堆（挖圆石时身上已有 30 块）：不用空格，直接去拿，
        // 不为它先存箱子或丢东西。只认确切物品；按标签要的不知道会拿到哪种，照旧先腾一格。
        if (room == null && CarriedItems.fitsIntoPartialStacks(engine.backpack, request,
                CarriedItems.missing(target, CarriedItems.matching(engine.backpack, engine.offhand, request, engine.tags)))) {
            return startStep(tick.gameTick());
        }
        if (room == null) {
            Set<String> keep = request.wanted().isTag() ? Set.of() : Set.of(request.wanted().itemId());
            room = engine.space.get().makeRoom(1, request.purpose(), keep, permissions,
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
        if (engine.cookingLeft.timesLeft() > leftAtStepStart) {
            step.close();
            unconfirmed.forwardFrom(step, records);
            if (onDelivered != null && CarriedItems.matching(engine.backpack, engine.offhand, request, engine.tags) > carriedAtStepStart) {
                onDelivered.accept(stepSourceVia);
            }
            observation.leftCooking(CarriedItems.matching(engine.backpack, engine.offhand, request, engine.tags), target);
            step = null;
            stage = Stage.CONSULT;
            return ActionStatus.failed(engine.cookingLeft.lastLeft());
        }
        return switch (status) {
            case ActionStatus.Running running -> running;
            case ActionStatus.Done done -> {
                // 来源动作里点了但没能确认结果的交互先交回，白跑与失败的归并都不吞掉它。
                unconfirmed.forwardFrom(step, records);
                // 白跑一趟（来源说能拿、实际一件没进背包）也划掉并记下一笔，不然会围着空箱子转圈。
                int carried = CarriedItems.matching(engine.backpack, engine.offhand, request, engine.tags);
                attempt.finish(engine.priceAsks.costs, false, carried > carriedAtStepStart,
                        first == 0 && plan.getFirst().offer().countUnknown());
                observation.done(tick.gameTick(), carried, carriedAtStepStart, target,
                        first == 0 && plan.getFirst().offer().countUnknown());
                if (carried <= carriedAtStepStart) {
                    failures.excluded.add(stepSource);
                    // 可能背包装不下，也可能是别的来源没有产出，没进货本身不能证明空箱。
                    if (trace.active()) trace.fellBack(stepSource, "no_gain");
                    failures.deadEnds.add(stepSource + "（做完了，但一件都没拿到" + CarriedItems.describeOtherGains(carriedByItemAtStepStart, engine.backpack, engine.offhand, request) + "）");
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
                boolean gainedWanted = CarriedItems.matching(engine.backpack, engine.offhand, request, engine.tags) > carriedAtStepStart;
                attempt.finish(engine.priceAsks.costs, true, gainedWanted,
                        first == 0 && plan.getFirst().offer().countUnknown());
                observation.failed(tick.gameTick(), CarriedItems.matching(engine.backpack, engine.offhand, request, engine.tags),
                        carriedAtStepStart, target, first == 0 && plan.getFirst().offer().countUnknown(),
                        failed.problem().kind());
                // 败在走不到跟前：那一处连同经过已经记下，失败时在最外层合成一句说，这里不每样原料各抄一遍。
                if (trace.active()) trace.fellBack(stepSource, first == 0 && failed.problem().kind() == Problem.Kind.NOT_FOUND
                        ? "empty_chest" : failed.problem().kind().name());
                if (unreachable().size() == unreachableAtStepStart) {
                    failures.deadEnds.add(stepSource + "（" + failed.problem().message() + (gainedWanted ? ""
                            : CarriedItems.describeOtherGains(carriedByItemAtStepStart, engine.backpack, engine.offhand, request)) + "）");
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
        AcquisitionRun outermost = engine.advancing.peekLast();
        boolean leaves = (outermost == null ? scope : outermost.scope).leavesLongCooking();
        QuoteRound.Chosen planned = plan.getFirst();
        trace.chosen(planned.source().describe(), planned.source().via().name(), planned.offer());
        // 只在最外层（主需求自己）启动一步采掘时顺路：缺口清单加上预留还差的几样并带上预算账；
        // 备料的里层与开箱顺路取货不掺进来，一次绕行也不生成第二次。
        List<ItemRequest> gaps = alsoWanted.remaining();
        boolean miningStep = planned.source().via() == AcquireVia.MINE && outermost == this;
        SourceContext context = new SourceContext(engine.position.currentPosition(), permissions, scope.radiusBlocks(),
                scope.maxDistanceBlocks(), ExceptOutermostGain.booked(records,
                    outermost == null ? null : outermost.request.wanted(), engine.tags, outermost != null),
                gaps, digTool, unreachable(), leaves);
        if (miningStep) {
            context = context.withAlongTheWay(outermost.alongTheWayBudget.get(),
                    engine.alongTheWay.gapsForMining(request, gaps));
        }
        int stillNeeded = CarriedItems.missing(target, CarriedItems.matching(engine.backpack, engine.offhand, request, engine.tags));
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
        List<AcquisitionRun> stack = engine.advancing.innerFirstView();
        observation.begin(planned.source(), request, context, planned.offer(), gameTick,
                stack.size() > 1 ? stack.get(1).observation : null);
        step = begun.get();
        stepSource = planned.offer().source();
        stepSourceVia = planned.source().via().name();
        carriedAtStepStart = CarriedItems.matching(engine.backpack, engine.offhand, request, engine.tags);
        carriedByItemAtStepStart = CarriedItems.byItem(engine.backpack, engine.offhand);
        unreachableAtStepStart = unreachable().size();
        leftAtStepStart = engine.cookingLeft.timesLeft();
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
        observation.cancelled(CarriedItems.matching(engine.backpack, engine.offhand, request, engine.tags), target);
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
    UnreachablePlaces unreachable() {
        AcquisitionRun outermost = engine.advancing.peekLast();
        return outermost == null ? unreachable : outermost.unreachable;
    }

}
