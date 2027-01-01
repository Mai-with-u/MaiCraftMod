// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.engine;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import org.maiwithu.maicraft.behavior.acquire.ReadsCharacterPosition;
import org.maiwithu.maicraft.behavior.acquire.ReadsItemTags;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemSource;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceContext;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceQuote;
import org.maiwithu.maicraft.behavior.acquire.spi.ToolWear;
import org.maiwithu.maicraft.behavior.acquire.spi.WantedItem;
import org.maiwithu.maicraft.behavior.acquire.mining.ToolMaking;
import org.maiwithu.maicraft.kernel.ability.EstimateProjection;
import org.maiwithu.maicraft.kernel.ability.EstimationState;
import org.maiwithu.maicraft.kernel.ability.GoalEstimate;
import org.maiwithu.maicraft.kernel.ability.GoalEstimate.Effort;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 拿东西的估算：只问价不拿，按引擎此刻会走的那条路往下估原料，给 LLM 一份"要花多大功夫"，好自己排先后。
 *
 * <p>挑路和动手时是同一套：问遍来源、按总代价挑、凑够件数；挑中的走不通，就像引擎做砸了一样划掉换下一条。
 * 挑中的是现做时，问来源这次还缺哪几样原料，逐样再估一遍：整件取最重的档位、秒数相加、最远取最大。
 * 原料照引擎备料的规矩问——途径、距离、半径只管最外层那一样，原料问遍所有来源、不出门找。
 *
 * <p>不动手、不记事实、不动世界记忆；附近还没扫完不等，如实说还没看完，要不要等由调用方定。
 * 弄不到的原因按"同一样东西只讲一次"摊平在最外层讲：一层套一层地抄原因，几层下来同一句话会重复很多遍。
 *
 * <p>估算在主线程上做，估的时候游戏停着：同一次估算里同一样东西估过就记下结果，原料链别处再缺它直接用；
 * 同一来源对同一请求只问一次价；问价有上限，问满了余下的原料如实说没估完，不让一次估算卡住游戏好几秒。
 */
final class AcquisitionEstimates {

    private static final Logger LOG = LoggerFactory.getLogger(AcquisitionEstimates.class);
    /**
     * 一次估算最多问几次价：向一个来源问一次算一次，做法排先后时为一样原料问遍各来源一遍也算一次。
     * 食物、燃料这类原料链分叉多、配方互相绕回来（小麦与干草块、锭与块），不设上限时一次估算要问上千次价、
     * 主线程卡好几秒，角色原地不动；问满了余下的说没估完，由外面按估得出的排。
     * 装了几个大模组的客户端里实测，热起来后每次 0.1 到 0.5 毫秒，问满 100 次约 50 毫秒以内：
     * 面包、熟牛肉、铁镐都估得完，金胡萝卜这类原料链长的估到一半说没估完。
     */
    static final int MAX_QUOTES = 100;
    /**
     * 扑空恢复最多讲几层：首选扑空后的下一条路本身就可能又是没把握的来源，一层层讲下去说明越叠越长、
     * 两只箱子还能互相当下一条路。只讲第一层（恢复轮里的没把握处到现场打开后再说），再深的不往下算。
     * 类别：玩家常识（说明给人看，一层怎么补已经够排先后），不是游戏事实。
     */
    static final int MAX_RECOVERY_ROUNDS = 1;
    /** 单次估算的墙钟耗时上限（纳秒，1.5 秒）：即使还没问满 100 次，大标签或慢来源超时也及时止损，避免长帧掉帧。 */
    static final long MAX_ESTIMATE_NANOS = 1_500_000_000L;
    /** 估算花的时间超过这么多毫秒就写一行日志：实机卡顿时看得出是哪样东西估得慢、问了多少次价。 */
    private static final long SLOW_ESTIMATE_MILLIS = 50;
    /** 问满了价还没估完的那样原料怎么说。 */
    static final String OUT_OF_QUOTES = "原料链太长，没估完";

    private final List<ItemSource> sources;
    private final ReadsCharacterPosition position;
    private final ReadsItemTags tags;
    private final int maxDepth;
    /** 做法排先后时问原料价走的那一份：估算期间由它记住问过的原料价，问一遍从这次估算的额度里扣一次。 */
    private final PriceAsks priceAsks;

    /** 做法不拿来当原料的那段外层此刻要的东西：估过的、问过的价按它分开记，和动手问价同一个口径。 */
    private final Supplier<List<WantedItem>> outerWanted;

    AcquisitionEstimates(List<ItemSource> sources, ReadsCharacterPosition position, ReadsItemTags tags, int maxDepth,
            PriceAsks priceAsks, Supplier<List<WantedItem>> outerWanted) {
        this.sources = List.copyOf(sources);
        this.position = position;
        this.tags = tags;
        this.maxDepth = maxDepth;
        this.priceAsks = priceAsks;
        this.outerWanted = outerWanted;
    }

    /** 估一样东西：限定照最外层的写法，原料不带。 */
    GoalEstimate estimate(ItemRequest request, Permissions permissions, ItemAcquisition.Scope scope) {
        return estimate(request, permissions, scope, EstimationState.empty());
    }

    /** 估一张要货单：单子里的几样会按顺序一样样拿，后一样从前一样估完的终点和时刻起算。 */
    GoalEstimate estimate(List<ItemRequest> requests, Permissions permissions, ItemAcquisition.Scope scope,
            EstimationState before) {
        List<GoalEstimate> parts = new ArrayList<>();
        EstimationState projected = before;
        for (ItemRequest request : requests) {
            GoalEstimate part = estimate(request, permissions, scope, projected);
            parts.add(part);
            projected = projected.applyChanges(part, tags::sameKind).advance(part.ending());
        }
        return GoalEstimate.several(describeAll(requests), parts);
    }

    /** 一张要货单的写法：minecraft:oak_log ×8、minecraft:white_wool ×3。 */
    static String describeAll(List<ItemRequest> requests) {
        return String.join("、", requests.stream().map(AcquisitionEstimates::describe).toList());
    }

    /** 估一样东西，并从前面步骤推演到的位置和停留范围起算，不把角色当成回到出发点。 */
    GoalEstimate estimate(ItemRequest request, Permissions permissions, ItemAcquisition.Scope scope,
            EstimationState before) {
        long started = System.nanoTime();
        QuoteBudget budget = new QuoteBudget(MAX_QUOTES, System::nanoTime, MAX_ESTIMATE_NANOS);
        Session session = new Session(permissions, budget, before, scope.leavesLongCooking());
        // 估的时候游戏停着：排做法时问过的原料价记下来，同一样原料别的做法、别的层再问直接用；
        // 排做法时问原料价也从这次估算的额度里扣，一次报价里问上几十遍也收得住。
        Part part = priceAsks.during(budget, () -> session.estimate(request, scope));
        long millis = (System.nanoTime() - started) / 1_000_000;
        // 估得慢时记一行：哪样东西、多少毫秒、问了几次价、有没有问满，实机卡顿时拿它查是哪样东西拖慢了。
        if (millis > SLOW_ESTIMATE_MILLIS) {
            LOG.info("[估算] {} 用了 {} 毫秒，问价 {} 次（其中排做法时问原料价 {} 遍）{}；最费时的来源：{}",
                    describe(request), millis, budget.used(), budget.ingredientAsks(),
                    budget.refused() > 0 ? "，问满了没估完" : "", session.slowestSources());
        }
        return part.toEstimate(session.blockedWhy);
    }

    /** 物品与件数的写法：minecraft:wooden_sword ×1。 */
    static String describe(ItemRequest request) {
        return request.wanted().specifier() + " ×" + request.count();
    }

    /**
     * 一层的估算结果，最外层再换成对外的估算。
     * 只活在估算内部的推演账（物品净变化、设施、耐久、终点、预测区间、还没看完与数量没把握）
     * 收在 {@link EstimateProjection} 一份载体里，这里不散装持有；几段并成一份走 {@link EstimateProjection#merged}。
     *
     * @param line 这一层走哪条路的一句（"自己做（附近没有工作台…）"）；弄不到时是"弄不到"
     * @param how  这一层的全部说法：路、缺的原料、定了档位的那样原料怎么来；弄不到时是这一层问过的各来源的原因
     */
    private record Part(Effort effort, String what, String line, String how, double seconds, double farthest,
            EstimateProjection projection) {

        static Part blocked(String what, String why) {
            return new Part(Effort.BLOCKED, what, "弄不到", why, 0, 0, EstimateProjection.NONE);
        }

        static Part unknown(String what, String why, boolean stillLooking) {
            return new Part(Effort.UNKNOWN, what, why, why, 0, 0,
                    EstimateProjection.NONE.withStillLooking(stillLooking));
        }

        boolean stillLooking() {
            return projection.stillLooking();
        }

        boolean uncertainQuantity() {
            return projection.uncertainQuantity();
        }

        GoalEstimate.Ending ending() {
            return projection.ending();
        }

        Map<String, Long> stockChanges() {
            return projection.stockChanges();
        }

        List<EstimationState.Station> stations() {
            return projection.stations();
        }

        GoalEstimate.Forecast forecast() {
            return projection.forecast();
        }

        GoalEstimate toEstimate(Map<String, String> blockedWhy) {
            String said = how;
            if (effort == Effort.BLOCKED) {
                // 弄不到：这一层的原因之后，把里层弄不到的那几样各讲一次（自己这样已经讲过，不重复）。
                StringBuilder all = new StringBuilder(how);
                blockedWhy.forEach((item, why) -> {
                    if (!item.equals(what)) all.append("；").append(item).append(" 弄不到：").append(why);
                });
                said = all.toString();
            }
            Integer rounded = effort.timed() ? GoalEstimate.roughSeconds(seconds) : null;
            return new GoalEstimate(effort, what, said, farthest > 0 ? farthest : null, rounded, List.of(),
                    projection);
        }
    }

    /**
     * 一次估算：许可、正在估的那一串（防转圈、限深）、里层弄不到的原因（摊平讲一次）、
     * 估过的东西与问过的价（同一次里不重估、不重问）、问了几次价。
     */
    private final class Session {
        private final Permissions permissions;
        /** 这次估算的出发点：前面步骤推演到的位置中心；还没推演过时用真实现场。 */
        private final WorldPosition origin;
        /** 实际出发点可能偏离中心的最大格数，用来保留位置范围而不是冒充确切位置。 */
        private final double originSpread;
        /** 前面步骤推演下来的物品账：判断这一步实际还缺什么、做完又留下什么。 */
        private final EstimationState before;
        /** 这一场拿东西能不能装好炉先走（外层 obtain 的写法）：备料的每一层都跟着。 */
        private final boolean leavesLongCooking;
        private final Deque<String> chain = new ArrayDeque<>();
        private final Map<String, String> blockedWhy = new LinkedHashMap<>();
        /** 估过的记在这里（问价本身的记忆在 PriceAsks 一份）：问价的键不带来源，一样东西一种问法一条。 */
        private final Map<QuoteQuestion, Recalled> recalled = new HashMap<>();
        /** 正在估的每一样往下问到了哪些东西、最深几层：估完并进上一样，决定记下的结果别处能不能直接用。 */
        private final Deque<Trace> traces = new ArrayDeque<>();
        /** 这次估算的问价额度：问来源、排做法时问原料价都从这里扣。 */
        private final QuoteBudget budget;
        /** 各来源问价一共花了多少纳秒：估得慢时日志里说是哪几个来源拖的。 */
        private final Map<String, Long> nanosBySource = new HashMap<>();
        private final Map<String, Integer> quotesBySource = new HashMap<>();
        private final Map<String, Long> slowestQuoteBySource = new HashMap<>();
        /** 挑路时要整条跳过的报价（线索键）：扑空恢复的那一轮不再考虑已经当作首选的没把握来源。 */
        private final Set<String> excludedOffers;
        /** 本场是第几层扑空恢复：最外层为 0，恢复的恢复加一层。 */
        private final int recoveryDepth;

        Session(Permissions permissions, QuoteBudget budget, EstimationState before, boolean leavesLongCooking) {
            this(permissions, budget, before, leavesLongCooking, Set.of(), 0);
        }

        Session(Permissions permissions, QuoteBudget budget, EstimationState before, boolean leavesLongCooking,
                Set<String> excludedOffers, int recoveryDepth) {
            this.permissions = permissions;
            this.budget = budget;
            this.before = before;
            this.leavesLongCooking = leavesLongCooking;
            this.excludedOffers = Set.copyOf(excludedOffers);
            this.recoveryDepth = recoveryDepth;
            this.origin = before.position().orElseGet(position::currentPosition);
            this.originSpread = before.position().isEmpty() ? 0 : before.positionSpreadBlocks();
        }

        Part estimate(ItemRequest request, ItemAcquisition.Scope scope) {
            String what = describe(request);
            String key = request.wanted().specifier();
            Trace caller = traces.peek();
            if (caller != null) caller.reach(key);
            // 防转圈与限深和引擎一样：同一样东西在一条原料链上出现两次、或层数太深，这一样说估不了，不卡住。
            if (chain.contains(key)) return Part.unknown(what, "原料链转回了它自己", false);
            if (chain.size() >= maxDepth) {
                if (caller != null) caller.depthCut = true;
                return Part.unknown(what, "原料链超过 " + maxDepth + " 层", false);
            }
            // 原料链别处估过同样的东西：只要这回往下走不会碰到不同的转圈与限深，结果和重估一遍一样，直接用。
            QuoteQuestion asked = QuoteQuestion.ofSource(null, request, permissions, false, scope, outerWanted.get(),
                    before);
            Recalled earlier = recalled.get(asked);
            if (earlier != null && earlier.fits(chain, maxDepth)) {
                if (caller != null) caller.absorb(earlier.reaches(), earlier.height(), earlier.depthCut(), false);
                return earlier.part();
            }
            Trace trace = new Trace();
            traces.push(trace);
            chain.push(key);
            Part part;
            try {
                part = consult(request, scope, what);
            } finally {
                chain.pop();
                traces.pop();
            }
            // 问满了价的结果是半截的，不记；其余记下这回往下问到了哪些、链上已有的哪几样被问到、最深几层。
            if (!trace.budgetCut) {
                Set<String> outerSeen = trace.reaches.stream().filter(chain::contains).collect(Collectors.toSet());
                recalled.put(asked, new Recalled(part, Set.copyOf(trace.reaches), outerSeen, chain.size(),
                        trace.height, trace.depthCut));
            }
            if (caller != null) caller.absorb(trace.reaches, trace.height, trace.depthCut, trace.budgetCut);
            return part;
        }

        // 最费时的三个来源：名字、问了几次、一共几毫秒、最慢的一次几毫秒，按花的时间从多到少。
        String slowestSources() {
            return String.join("；", nanosBySource.entrySet().stream()
                    .sorted(Map.Entry.<String, Long>comparingByValue().reversed())
                    .limit(3)
                    .map(entry -> entry.getKey() + " " + quotesBySource.get(entry.getKey()) + " 次共 "
                            + entry.getValue() / 1_000_000 + " 毫秒（最慢一次 "
                            + slowestQuoteBySource.get(entry.getKey()) / 1_000_000 + " 毫秒）")
                    .toList());
        }

        // 同一来源对同一请求只问一次价（记在 PriceAsks 的一份记忆里）；没问过的要新问时先看还剩几次，问满了返回空。
        private SourceQuote quote(ItemSource source, ItemRequest request, ItemAcquisition.Scope scope,
                SourceContext context) {
            QuoteQuestion question = priceAsks.questionOf(source, request, context.permissions(), false, scope,
                    before);
            SourceQuote known = priceAsks.cached(question);
            if (known != null) return known;
            if (!budget.takeQuote()) return null;
            int refusedBefore = budget.refused();
            long started = System.nanoTime();
            // 统一走带 AskFrame 追踪的记忆化入口：估算路径同样识别外层依赖、环依赖、预算截断与重入降级，绝不污染无环缓存。
            SourceQuote fresh = priceAsks.quoteRemembered(source, question, request, context);
            long spent = System.nanoTime() - started;
            nanosBySource.merge(source.describe(), spent, Long::sum);
            slowestQuoteBySource.merge(source.describe(), spent, Math::max);
            quotesBySource.merge(source.describe(), 1, Integer::sum);
            // 做法类来源报价时给每条候选做法问原料价，中途把额度问光了：这次报价是拿不全的原料价排的，
            // 不作数也不记下，跟问满了一样说没估完。
            if (budget.refused() != refusedBefore) return null;
            return fresh;
        }

        // 问满了价：这一样不再往下估，如实说没估完；它和它上面几层都是半截的，不记下来给别处用。
        private Part outOfQuotes(String what) {
            traces.element().budgetCut = true;
            return Part.unknown(what, OUT_OF_QUOTES, false);
        }

        // 问遍来源 → 按总代价挑出要走的那几处 → 每处往下估原料；挑中的走不通就划掉它再挑，都走不通才说弄不到。
        private Part consult(ItemRequest request, ItemAcquisition.Scope scope, String what) {
            SourceContext context = SourceContext.scoped(origin, permissions,
                    scope.radiusBlocks(), scope.maxDistanceBlocks())
                    .withLeavesLongCooking(leavesLongCooking).withProjection(before);
            List<QuoteRound.Answered> answers = new ArrayList<>();
            for (ItemSource source : sources) {
                if (!scope.allows(source.via().name())) continue;
                SourceQuote quote = quote(source, request, scope, context);
                // 问满了价：这一样不再往下估，如实说没估完；它和它上面几层都是半截的，不记下来给别处用。
                if (quote == null) return outOfQuotes(what);
                if (quote instanceof SourceQuote.Offers many) {
                    for (SourceQuote.Offer offer : many.offers()) {
                        answers.add(new QuoteRound.Answered(source, offer));
                    }
                } else {
                    answers.add(new QuoteRound.Answered(source, quote));
                }
            }
            QuoteRound.Sorted sorted = QuoteRound.sort(answers, request.count(), scope.maxDistanceBlocks(),
                    excludedOffers, ignored -> recoveryDepth);
            List<String> approvals = new ArrayList<>();
            List<String> refusals = new ArrayList<>();
            List<String> looking = new ArrayList<>();
            for (SourceQuote refusal : sorted.refusals()) {
                switch (refusal) {
                    case SourceQuote.Unavailable unavailable -> refusals.add(unavailable.source() + "：" + unavailable.reason());
                    case SourceQuote.NeedsApproval approval -> approvals.add(approval.source() + "：要放开许可（"
                            + approval.problem().message() + "）");
                    // 模组没装、还没实现的来源不算问过，说出来只是噪音。
                    case SourceQuote.Unsupported unsupported -> { }
                    case SourceQuote.NotYet notYet -> looking.add(notYet.source() + "：" + notYet.reason());
                    case SourceQuote.Offer offer -> { }
                    case SourceQuote.Offers offers -> { }
                }
            }
            // 有来源还没看清现场：动手时引擎拿着别的报价也先等它看完再挑路，这时挑出来的未必是动手时走的那条，
            // 估算照实说还在看，由外面等一会儿再估。
            if (!looking.isEmpty()) return Part.unknown(what, "附近还没看完：" + String.join("；", looking), true);
            List<String> deadEnds = new ArrayList<>();
            List<QuoteRound.Answered> remaining = new ArrayList<>(answers);
            while (true) {
                if (sorted.candidates().isEmpty()) {
                    List<String> reasons = new ArrayList<>(approvals);
                    reasons.addAll(refusals);
                    reasons.addAll(deadEnds);
                    String why = reasons.isEmpty() ? "没有一个来源能给" : String.join("；", reasons);
                    blockedWhy.putIfAbsent(what, why);
                    return Part.blocked(what, why);
                }
                List<Part> segments = segments(sorted.candidates(), request, context, what);
                Coverage coverage = coverage(sorted.candidates());
                Part combined = combine(what, segments, coverage, request.count());
                if (combined.effort() != Effort.BLOCKED) {
                    // 首选里数量没把握的来源（没开过的箱子这类）：接着算扑空后的下一条路，写进说法并带上预测区间。
                    return withRecovery(combined, request, scope, sorted.candidates(), sorted.considered(), segments);
                }
                // 挑中的有一处走不通：像引擎做砸了一样划掉它，经过记下，再挑下一条。
                for (int i = 0; i < sorted.candidates().size(); i++) {
                    if (segments.get(i).effort() != Effort.BLOCKED) continue;
                    QuoteRound.Chosen failed = sorted.candidates().get(i);
                    remaining.removeIf(answered -> answered.source() == failed.source()
                            && answered.quote() == failed.offer());
                    deadEnds.add(segments.get(i).how());
                }
                sorted = QuoteRound.sort(remaining, request.count(), scope.maxDistanceBlocks(), excludedOffers, ignored -> recoveryDepth);
            }
        }

        /**
         * 扑空恢复：首选里数量没把握（没开过的箱子、只记得大概有的箱子）时，按"扑空"接着往下算——
         * 人真正会站在那只来源的位置上（报价报得出位置就用它），为它分到的缺口把其余来源再问一轮价。
         * 下一条也走不通就再换一条（走不通的划掉重挑），都走不通写"扑空后没有别的路"；恢复要出门找时上界留空。
         * 恢复的问价计入同一次估算的额度，问满了整件如实说没估完；恢复的层数有上限，祖先里划掉的来源不再回来。
         */
        private Part withRecovery(Part combined, ItemRequest request, ItemAcquisition.Scope scope,
                List<QuoteRound.Chosen> chosen, List<QuoteRound.Chosen> considered, List<Part> segments) {
            // 没把握的那处在首选里分到几件（与 segments 的分法一致）：它可能是先挑的那处，把件数全压在它身上，
            // 后面有把握的反而一件没分到——扑空的缺口按分到的算，不按有把握候选的余量算；
            // 分到 0 件的没把握来源只是备而不用的后备，不算扑空、不点名也不从恢复轮排除。
            int shortfall = 0;
            long hitTicks = 0;
            int remaining = request.count();
            Set<String> skipUncertain = new HashSet<>();
            List<String> uncertainNotes = new ArrayList<>();
            for (int i = 0; i < chosen.size(); i++) {
                QuoteRound.Chosen picked = chosen.get(i);
                int portion = picked.offer().countUnknown() ? remaining
                        : Math.min(remaining, picked.offer().obtainableCount());
                remaining = Math.max(0, remaining - portion);
                if (portion <= 0) continue;
                // 先试命中时仍然要走的各段加起来才是"命中要几刻"：扑空后才用得上的后备不算进命中那条路。
                hitTicks += segments.get(i).ending().ticks();
                if (!picked.offer().countUnknown()) continue;
                shortfall += portion;
                skipUncertain.add(QuoteRound.offerKey(picked.offer()));
                // 最关键的未知：首选里没把握的那处有多远、打开才知道能不能补上。
                double distance = picked.offer().cost().distanceBlocks();
                uncertainNotes.add(picked.offer().source()
                        + (distance > 0 ? "（" + Math.round(distance) + " 格外）" : ""));
            }
            // 只在首选里真有数量没把握的来源时才算扑空：只是件数差一点（都数得清）不算扑空，照原样说还差几件。
            if (shortfall <= 0) return combined;
            // 说明只讲一层扑空恢复：再往里的没把握处到现场打开后再说，不把说明越叠越长。
            if (recoveryDepth >= MAX_RECOVERY_ROUNDS) return combined;
            // 扑空的人站在哪儿：首选里报得出位置的那处（没开过的箱子）；报不出就只有推演到的范围中心可站。
            EstimationState atFailure = before.advance(combined.ending());
            // 祖先里已经当作首选的没把握来源在恢复轮里同样不算数：两只箱子不能来回互相当下一条路。
            Set<String> skip = new HashSet<>(excludedOffers);
            skip.addAll(skipUncertain);
            int refusedBefore = budget.refused();
            Session recovery = new Session(permissions, budget, atFailure, leavesLongCooking, skip, recoveryDepth + 1);
            Part fallback = recovery.estimate(request.just(shortfall), scope);
            // 恢复把问价额度问光了：整件是半截的，如实说没估完，不把半截结果当数。
            if (budget.refused() != refusedBefore) return outOfQuotes(combined.what());
            return afterRecovery(combined, fallback, uncertainNotes, considered, shortfall, hitTicks);
        }

        // 每一处拿多少：数量明确的拿它报的那么多，最后一处（或数量说不准的）拿剩下的。
        private List<Part> segments(List<QuoteRound.Chosen> plan, ItemRequest request, SourceContext context, String what) {
            List<Part> segments = new ArrayList<>();
            int remaining = request.count();
            for (QuoteRound.Chosen planned : plan) {
                int portion = planned.offer().countUnknown() ? remaining
                        : Math.min(remaining, planned.offer().obtainableCount());
                // 同一轮的报价都从起点量起。两处位置明确时，第二段要从上一处取货的位置走过去。
                SourceQuote.Offer offer = planned.offer();
                double walk = offer.cost().distanceBlocks() + originSpread;
                if (!segments.isEmpty() && offer.at() != null) {
                    GoalEstimate.Ending from = segments.getLast().ending();
                    if (from.at() != null) walk = from.distanceTo(offer.at());
                }
                segments.add(segment(planned, request.just(Math.max(1, portion)), context, what, walk));
                remaining = Math.max(0, remaining - portion);
            }
            return segments;
        }

        // 一处来源这一段：要不要出门、走多远、几秒；现做的再往下估缺的原料，整段取最重的档位。
        private Part segment(QuoteRound.Chosen planned, ItemRequest portion, SourceContext context, String what,
                double walk) {
            SourceQuote.Offer offer = planned.offer();
            // 出发点本身有范围时，按中心报价再加一份可能多走的路，不能把不确定位置当成原点。
            double distance = offer.cost().distanceBlocks() + originSpread;
            // 最远地点仍相对最初出发点报告，不能把两箱之间的距离当成最远范围。
            Effort own = offer.searching() ? Effort.SEARCH : GoalEstimate.byDistance(distance);
            // 风险只影响去哪一处。预计时间按走路、动作和等待算，缺料另算下面的备料时间。
            double seconds = (offer.cost().workBlocks() - offer.cost().distanceBlocks() + walk)
                    / GoalEstimate.BLOCKS_PER_SECOND;
            double farthest = distance;
            boolean stillLooking = false;
            Effort effort = own;
            int refusedBefore = budget.refused();
            List<ItemRequest> missing = planned.source().missingIngredients(portion, offer, context, before);
            // 列缺料时又排了一遍做法、中途把额度问光了：缺料清单是拿不全的原料价排出来的，不作数，说没估完。
            if (budget.refused() != refusedBefore) return outOfQuotes(what);
            List<Part> parts = new ArrayList<>();
            for (ItemRequest ingredient : missing) {
                Part part = estimate(ingredient, ItemAcquisition.Scope.ALL);
                parts.add(part);
                effort = effort.heavier(part.effort());
                seconds += part.seconds();
                farthest = Math.max(farthest, part.farthest());
                stillLooking |= part.stillLooking();
            }
            String line = line(offer);
            StringBuilder how = new StringBuilder(line);
            if (Math.abs(offer.cost().adjustmentTicks()) >= 10 || offer.cost().fallbackTicks() >= 10) {
                how.append("；参考同类实绩");
                if (offer.cost().fallbackTicks() >= 10) {
                    how.append("，选路另计白跑约 ").append(Math.round(offer.cost().fallbackTicks() / 20)).append(" 秒");
                }
            }
            // 挖方块的这一段先算工具耐久：身上的这件（按推演账里磨损换算的剩余算）撑不住这一趟就再加现做一把的时间，
            // 磨掉的耐久与现做把数记进推演账，后面的步骤按累计磨损换算剩余。
            DiggingCost digging = diggingCost(planned.source(), portion, offer, context);
            seconds += digging.seconds();
            if (digging.howNote() != null) how.append(digging.howNote());
            if (!missing.isEmpty()) {
                how.append("；缺 ").append(String.join("、", missing.stream().map(AcquisitionEstimates::describe).toList()));
            }
            // 只把定了档位的那一样原料怎么来接着讲：缺木板、木棍都从同一片树来，讲一样就够看出为什么要走过去。
            for (Part part : parts) {
                if (part.effort() == effort && effort.compareTo(own) > 0) {
                    how.append("；").append(part.what()).append("：")
                            .append(part.effort() == Effort.BLOCKED ? "弄不到" : part.how());
                    break;
                }
            }
            // 配方能做不代表原料一定能拿够，逐层保留原料里的缺口。
            Map<String, Long> changes = new LinkedHashMap<>();
            Optional<Map<String, Long>> ownChanges = planned.source().estimatedStockChanges(portion, offer, context);
            if (ownChanges.isPresent()) {
                ownChanges.get().forEach((specifier, delta) -> changes.merge(specifier, delta, Long::sum));
            } else {
                changes.merge(portion.wanted().specifier(), (long) portion.count(), Long::sum);
            }
            for (Part part : parts) {
                part.stockChanges().forEach((specifier, delta) -> changes.merge(specifier, delta, Long::sum));
            }
            List<EstimationState.Station> stations = new ArrayList<>(planned.source().estimatedStations(
                    portion, offer, context));
            for (Part part : parts) stations.addAll(part.stations());
            EstimateProjection projection = new EstimateProjection(stillLooking,
                    parts.stream().anyMatch(Part::uncertainQuantity), ending(offer, effort, seconds), changes,
                    stations, digging.toolWear(), digging.toolsMade(), null);
            return new Part(effort, what, line, how.toString(), seconds, farthest, projection);
        }

        /**
         * 这一段挖掘的工具耐久账：身上的这件（按推演账里磨损换算的剩余算）撑不住这一趟时，
         * 现做几把的耗时折成秒、说法里写明会再做几把；磨掉的耐久与现做把数留给推演账。
         * 不挖方块的报价账目为空、耗时为零。
         */
        private record DiggingCost(double seconds, String howNote, Map<String, Integer> toolWear,
                Map<String, Integer> toolsMade) {

            static final DiggingCost NONE = new DiggingCost(0, null, Map.of(), Map.of());
        }

        private DiggingCost diggingCost(ItemSource source, ItemRequest portion, SourceQuote.Offer offer,
                SourceContext context) {
            if (offer.digging() == null) return DiggingCost.NONE;
            Optional<ToolWear> wear = source.estimatedDigging(portion, offer, context);
            if (wear.isEmpty()) return DiggingCost.NONE;
            ToolWear tool = wear.get();
            double seconds = 0;
            String note = null;
            Map<String, Integer> toolsMade = Map.of();
            if (tool.toMake() > 0) {
                // 补做一把只加成功所需的时间，比较徒手和做工具时才另计失败损失。
                var making = ToolMaking.forecast(priceAsks.costs, context.characterAt().dimension(), tool.toolSpecifier());
                seconds = tool.toMake() * making.work() / 20;
                note = "；" + tool.toolSpecifier() + " 的耐久不够挖这一趟，会再做 " + tool.toMake() + " 把";
                toolsMade = Map.of(tool.toolSpecifier(), tool.toMake());
            }
            // 原版挖一格磨一格：这一段磨掉的耐久就是报价里要挖的格数。
            Map<String, Integer> toolWear = Map.of(tool.toolSpecifier(), tool.blocks());
            return new DiggingCost(seconds, note, toolWear, toolsMade);
        }

        // 几处凑够件数：取最重的档位、秒数相加、最远取最大；明确能拿到的件数不够时如实说还差几件，
        // 没开过、数量说不准的箱子单独说明打开才知道，不把它当成已经凑够。
        private Part combine(String what, List<Part> segments, Coverage coverage, int wanted) {
            if (segments.size() == 1 && coverage.unknown() == 0 && coverage.known() >= wanted) return segments.getFirst();
            Effort effort = Effort.READY;
            double seconds = 0;
            double farthest = 0;
            List<String> hows = new ArrayList<>();
            for (Part segment : segments) {
                effort = effort.heavier(segment.effort());
                seconds += segment.seconds();
                farthest = Math.max(farthest, segment.farthest());
                hows.add(segment.how());
            }
            String how = String.join("；另外 ", hows);
            if (coverage.unknown() > 0) {
                how += "；其中 " + coverage.unknown() + " 处没开过、数量说不准，打开才知道能补几件，不够还得再找";
            }
            if (coverage.known() < wanted) {
                how += "；明确能拿到的只够 " + coverage.known() + " 件，还差 " + (wanted - coverage.known()) + " 件";
            }
            // 几段的内部账并法全仓只此一份（EstimateProjection.merged）：磨损与现做把数相加，
            // 几处各自从当前现实估的磨损不会漏掉前几段。
            EstimateProjection projection = EstimateProjection.merged(
                    segments.stream().map(Part::projection).toList());
            // 几处里有一处估不了或都弄不到时，终点不能当作已经发生，只按各段自己有没有推演出终点说。
            if (effort == Effort.BLOCKED || effort == Effort.UNKNOWN) projection = projection.withoutEnding();
            // 几处加起来明确不够数时，数量没把握不能只靠各段自报，就地翻开标记。
            if (coverage.known() < wanted) projection = projection.withUncertainQuantity(true);
            return new Part(effort, what, segments.getFirst().line(), how, seconds, farthest, projection);
        }

        // 这一步估完会停在哪：来源报得出确切位置就落在那里；没报时保留从出发点到目标的最远范围，
        // 出发点本来就有范围时把范围一起带上，不把角色传送回原点。弄不到、没估完的没有终点。
        private GoalEstimate.Ending ending(SourceQuote.Offer offer, Effort effort, double seconds) {
            if (effort == Effort.BLOCKED || effort == Effort.UNKNOWN) return GoalEstimate.Ending.NONE;
            long ticks = Math.max(0, Math.round(seconds * 20));
            if (offer.at() != null) return GoalEstimate.Ending.at(offer.at(), ticks);
            return GoalEstimate.Ending.within(origin, originSpread + offer.cost().distanceBlocks(), ticks);
        }

        // 挑中的几处里：数量明确的一共能给几件、另有多少处数量说不准（开了才知道）。
        private Coverage coverage(List<QuoteRound.Chosen> plan) {
            long known = 0;
            int unknown = 0;
            for (QuoteRound.Chosen planned : plan) {
                if (planned.offer().countUnknown()) unknown++;
                else known += planned.offer().obtainableCount();
            }
            return new Coverage(known, unknown);
        }
    }

    /**
     * 首选照旧，把扑空恢复接在说法后面：首选、主要代价已经在原来的说法里，
     * 这里补上扑空后怎么办、最关键的未知，并算出预测区间（下界是先试命中那条路的花费，
     * 上界是加上最坏的已知恢复花费；恢复要出门找时上界留空）与先试划算的临界条件。
     *
     * @param hitTicks 先试且命中时要走的各段加起来的刻数：扑空后才用得上的后备不算进去
     */
    private static Part afterRecovery(Part combined, Part fallback, List<String> uncertainNotes,
            List<QuoteRound.Chosen> considered, int shortfall, long hitTicks) {
        StringBuilder how = new StringBuilder(combined.how());
        if (!uncertainNotes.isEmpty()) {
            how.append("；最要紧的是").append(String.join("、", uncertainNotes))
                    .append("，够不够要打开才知道");
        }
        Long upperTicks = null;
        switch (fallback.effort()) {
            case BLOCKED -> how.append("；扑空后没有别的路");
            case UNKNOWN -> how.append("；扑空后怎么办还没估出来");
            case SEARCH -> how.append("；扑空后要出门找：").append(fallback.line());
            case READY, NEARBY -> {
                long recoveryTicks = Math.max(0, Math.round(fallback.seconds() * 20));
                // 下一站也没把握，只能报再试一次要多久，不能把它当成一定能拿够的上界。
                if (!fallback.uncertainQuantity()) upperTicks = hitTicks + recoveryTicks;
                how.append("；扑空后接着走下一条：").append(fallback.line()).append("，约 ")
                        .append(GoalEstimate.roughSeconds(fallback.seconds())).append(" 秒");
                Integer directTicks = directTicks(considered, shortfall);
                // 没有一条确定能拿够的替代路（不打开它就得凑好几处）时，"直取"这条路不存在，说不了先试划不划算。
                if (upperTicks == null) {
                    how.append("，这里也要打开才知道，补齐要多久还说不准");
                } else if (directTicks == null) {
                    how.append("；没有不打开它也能一次拿够的确定路线，说不了先试划不划算");
                } else {
                    how.append("；").append(breakEvenNote(directTicks, Math.toIntExact(hitTicks),
                            Math.toIntExact(upperTicks)));
                }
            }
            default -> { }
        }
        return new Part(combined.effort(), combined.what(), combined.line(), how.toString(), combined.seconds(),
                combined.farthest(), combined.projection()
                        .withForecast(new GoalEstimate.Forecast(hitTicks, upperTicks)));
    }

    /** "直接做"的一条：不赌没把握的那处、自己一次就能拿够扑空的缺口的确定候选里最省的要几刻；没有为 null。 */
    private static Integer directTicks(List<QuoteRound.Chosen> considered, int shortfall) {
        Integer directTicks = null;
        for (QuoteRound.Chosen other : considered) {
            if (other.offer().countUnknown() || other.offer().obtainableCount() < shortfall) continue;
            int ticks = (int) Math.max(0, Math.round(other.offer().cost().workBlocks()
                    / GoalEstimate.BLOCKS_PER_SECOND * 20));
            if (directTicks == null || ticks < directTicks) directTicks = ticks;
        }
        return directTicks;
    }

    /**
     * 先试划算的临界条件（纯判断）：直取要 D 刻、先试命中要 H 刻、落空再恢复总共 F 刻时，
     * 命中率 p 高于 (F − D) / (F − H) 先试才划算。分母为零（恢复不花时间）或条件落在 0 到 1 之外时，
     * 直接说哪条更划算，不编命中率。
     */
    static String breakEvenNote(int directTicks, int hitTicks, int failureTicks) {
        if (failureTicks == hitTicks) {
            return hitTicks <= directTicks ? "无论命中率多少都先试更划算（直取要 " + directTicks + " 刻）"
                    : "无论命中率多少都是直取更划算（直取要 " + directTicks + " 刻）";
        }
        double threshold = (double) (failureTicks - directTicks) / (failureTicks - hitTicks);
        if (threshold <= 0) return "无论命中率多少都先试更划算（直取要 " + directTicks + " 刻）";
        if (threshold >= 1) return "无论命中率多少都是直取更划算（直取要 " + directTicks + " 刻）";
        double percent = Math.round(threshold * 1000) / 10.0;
        return "命中率高于 " + percent + "% 才值得先试（直取要 " + directTicks + " 刻，先试命中要 " + hitTicks
                + " 刻，落空再恢复要 " + failureTicks + " 刻）";
    }

    /** 挑中的几处合起来：明确能拿到的件数与数量说不准的处数。 */
    private record Coverage(long known, int unknown) {}

    // 这一处怎么拿的一句：来源名，远的带上几格外，再接上来源自己的风险说明（要出去找的说明里已写着最远找多远）。
    private static String line(SourceQuote.Offer offer) {
        StringBuilder line = new StringBuilder(offer.source());
        double distance = offer.cost().distanceBlocks();
        if (!offer.searching() && distance > GoalEstimate.READY_WITHIN_BLOCKS) {
            line.append("（").append(Math.round(distance)).append(" 格外）");
        }
        if (offer.risk() != null && !offer.risk().isBlank()) line.append("：").append(offer.risk());
        return line.toString();
    }

    /**
     * 估过一样东西记下的：结果，往下问到过的东西，当时链上已有的几样里被问到的，当时链有多长，往下最深几层，
     * 有没有碰到限深。
     */
    private record Recalled(Part part, Set<String> reaches, Set<String> outerSeen, int depth, int height,
            boolean depthCut) {

        // 这回链上的东西和当时一样地挡住或不挡住往下问到的每一样（转圈判断一样），层数也一样够或不够，
        // 重估一遍得到的就是同一个结果。碰到过限深的只在同样深的地方用。
        boolean fits(Deque<String> chain, int maxDepth) {
            for (String reached : reaches) {
                if (chain.contains(reached) != outerSeen.contains(reached)) return false;
            }
            return depthCut ? chain.size() == depth : chain.size() + height < maxDepth;
        }
    }

    /** 正在估的一样往下的足迹：问到了哪些东西、最深几层、碰没碰到限深、问没问满价。 */
    private static final class Trace {
        private final Set<String> reaches = new HashSet<>();
        private int height;
        private boolean depthCut;
        private boolean budgetCut;

        // 往下问了一样东西（转圈、限深挡回去的也算问到）：至少深一层。
        void reach(String key) {
            reaches.add(key);
            height = Math.max(height, 1);
        }

        // 往下那一样估完了：把它的足迹并进来，深度在它的基础上加一层。
        void absorb(Set<String> childReaches, int childHeight, boolean childDepthCut, boolean childBudgetCut) {
            reaches.addAll(childReaches);
            height = Math.max(height, childHeight + 1);
            depthCut |= childDepthCut;
            budgetCut |= childBudgetCut;
        }
    }
}
