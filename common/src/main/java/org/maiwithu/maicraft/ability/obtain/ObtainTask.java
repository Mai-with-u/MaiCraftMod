// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.obtain;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.maiwithu.maicraft.behavior.acquire.cook.FurnacesLeftCooking;
import org.maiwithu.maicraft.behavior.acquire.cook.LeftCooking;
import org.maiwithu.maicraft.behavior.acquire.cook.LeftStationBatch;
import org.maiwithu.maicraft.behavior.acquire.cook.StationsLeftCooking;
import org.maiwithu.maicraft.behavior.acquire.mining.ChainMiningLedger;
import org.maiwithu.maicraft.behavior.acquire.mining.DugPits;
import org.maiwithu.maicraft.behavior.acquire.engine.CarriedItems;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.OffhandContents;
import org.maiwithu.maicraft.behavior.acquire.ReadsItemTags;
import org.maiwithu.maicraft.behavior.acquire.engine.StartsAcquisition;
import org.maiwithu.maicraft.game.player.BackpackView;
import org.maiwithu.maicraft.game.world.ItemNameGlossary;
import org.maiwithu.maicraft.game.world.ReadsLocalizedNames;
import org.maiwithu.maicraft.kernel.progress.ProgressTracker;
import org.maiwithu.maicraft.kernel.result.Change;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.ResultDetails;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.Next;
import org.maiwithu.maicraft.kernel.task.PhasedTask;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 拿东西的任务：每样的 count 是"这次再多拿几件"，身上原有的不算——先逐样记下身上原有几件，
 * 再把整张单子交给拿到物品的引擎：问遍来源、按代价挑路、逐样重新清点，每样都多出自己要的件数才算拿够。
 * 一次要几样时引擎逐样推进；哪一样走在路上被开箱顺手拿到了，就不再为它单独去弄。
 * 引擎做完算拿到；引擎认输时，这次已经拿到几件照实结算——
 * 部分拿到是 partial 加还差几件，一件没拿到才是失败，两条路不混淆。
 * 一炉要烧很久、装好炉先走了的，东西在炉子里烧着：一件都还没进包也是 partial，结果里逐台写留着烧的那一炉。
 */
final class ObtainTask extends PhasedTask<ObtainTask.Phase> {

    /** 任务的阶段：先清点，再交给引擎。 */
    enum Phase { COUNT, ACQUIRE }

    /** 连续一分钟没有真实进展算卡住；整件事最多做半小时（引擎内部的耐心另算）。 */
    private static final long STUCK_AFTER_TICKS = 20L * 60;
    private static final long MAX_TICKS = 20L * 60 * 30;

    private final StartsAcquisition acquisition;
    private final BackpackView backpack;
    private final OffhandContents offhand;
    private final ReadsItemTags tags;
    private final ObtainItems input;
    /** 当前游戏语言的名称读取接口：结果摘要末尾的物品名对照行按它解析，查不到名字的不追加。 */
    private final ReadsLocalizedNames names;
    /** 任务开始时每样身上有几件；结算"这次拿到几件"的基准。 */
    private final Map<String, Integer> carriedAtStart = new LinkedHashMap<>();
    /** 开工时每样按物品分开的件数：要一类时算拿到的是哪几样。 */
    private final Map<String, Map<String, Integer>> byItemAtStart = new LinkedHashMap<>();
    /** 实际拿到东西的途径，按拿到先后排，一条不重复。 */
    private final Set<String> obtainedVia = new LinkedHashSet<>();
    /** 装炉就走留下的那几台：开场记下回数，收场时挑出这一场留下的。 */
    private final FurnacesLeftCooking leftCooking;
    private int leftMark;
    /** 箱式加工站投料离开留下的那几批：开场记下回数，收场时按 PARTIAL 干净交代。 */
    private final StationsLeftCooking leftStations;
    private int leftStationsMark;
    /** 采掘在地面挖出的坑位账本：开场记下游标，收场时挑出这一场留下的坑。 */
    private final DugPits dugPits;
    private int pitsMark;
    /** 挖掘方块的连锁统计账本：开场记下游标，收场时汇总本次任务期间的挖掘批数与单挖原因。 */
    private final ChainMiningLedger chainLedger;
    private int chainMark;
    private boolean chainSettled;
    private ChainMiningLedger.Summary settledChainMining;

    /** 只收一份构造：开场记账的四张账本一起经 ObtainLedgers 传入，调用方不再挑哪几张可以不传。 */
    ObtainTask(ObtainItems input, StartsAcquisition acquisition, BackpackView backpack,
            OffhandContents offhand, ReadsItemTags tags, ObtainLedgers ledgers) {
        this(input, acquisition, backpack, offhand, tags, ledgers, ReadsLocalizedNames.NONE);
    }

    /** @param names 当前游戏语言的名称读取接口；结果摘要末尾按它追加物品名对照行，离线测试传 {@link ReadsLocalizedNames#NONE}。 */
    ObtainTask(ObtainItems input, StartsAcquisition acquisition, BackpackView backpack,
            OffhandContents offhand, ReadsItemTags tags, ObtainLedgers ledgers, ReadsLocalizedNames names) {
        super("拿东西", Phase.COUNT, new ProgressTracker(STUCK_AFTER_TICKS, MAX_TICKS));
        this.leftCooking = ledgers.leftCooking();
        this.leftStations = ledgers.leftStations();
        this.dugPits = ledgers.dugPits();
        this.chainLedger = ledgers.chainLedger();
        this.input = input;
        this.acquisition = acquisition;
        this.backpack = backpack;
        this.offhand = offhand;
        this.tags = tags;
        this.names = names == null ? ReadsLocalizedNames.NONE : names;
    }

    @Override protected Action enter(Phase phase) {
        // 清点是只读判断，不需要动作；引擎的动作在进入 ACQUIRE 时才发起，许可与 LLM 给的掉落线索随输入一起带过来。
        // 来源动作里点了但没能确认结果的交互、途中腾地方存了丢了什么，引擎直接记进本任务的结果。
        return phase == Phase.ACQUIRE
                ? acquisition.needSeveral(input.requests(), input.permissions(), input.scope(),
                        obtainedVia::add, records(), input.digTool())
                : null;
    }

    @Override protected Next<Phase> tick(Phase phase, TickContext context) {
        return switch (phase) {
            case COUNT -> countPhase();
            case ACQUIRE -> acquirePhase(context);
        };
    }

    // 先逐样记下身上原有几件：这次拿到几件按它算，原有的不算这次拿到的。
    private Next<Phase> countPhase() {
        leftMark = leftCooking.timesLeft();
        leftStationsMark = leftStations.timesLeft();
        pitsMark = dugPits.mark();
        chainMark = chainLedger.mark();
        int total = 0;
        int wanted = 0;
        for (ItemRequest request : input.requests()) {
            String key = request.wanted().specifier();
            carriedAtStart.put(key, CarriedItems.matching(backpack, offhand, request, tags));
            byItemAtStart.put(key, CarriedItems.matchingByItem(backpack, offhand, request.wanted(), tags));
            total += carriedAtStart.get(key);
            wanted += request.count();
        }
        return Next.go(Phase.ACQUIRE, "身上原有 " + total + " 个，再去各来源弄 " + wanted + " 个");
    }

    // 引擎逐刻推进：做完重新清点结算；认输时按这次拿到几件分别落到 partial 或失败。
    private Next<Phase> acquirePhase(TickContext context) {
        return switch (runAction(context)) {
            case ActionStatus.Running running -> Next.stay();
            case ActionStatus.Done done -> settle(null);
            case ActionStatus.Failed failed -> settle(failed.problem());
        };
    }

    private Next<Phase> settle(Problem failure) {
        List<String> parts = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        int gainedInAll = 0;
        int carriedInAll = 0;
        for (ItemRequest request : input.requests()) {
            int carried = CarriedItems.matching(backpack, offhand, request, tags);
            int gained = carried - carriedAtStart.getOrDefault(request.wanted().specifier(), 0);
            gainedInAll += Math.max(0, gained);
            carriedInAll += carried;
            if (gained > 0) {
                // 已确认的入包不因结果不合预期就记成"不知道"：这次拿到几件如实记进 changes。
                recordChange(Change.of(Change.Kind.ITEM_GAINED, request.wanted().specifier(), gained));
                parts.add(gainedText(request, gained));
            }
            if (gained < request.count()) {
                missing.add("还差 " + (request.count() - Math.max(0, gained)) + " 个" + request.wanted().describe());
            }
        }
        List<LeftCooking> left = failure == null ? List.of() : leftCooking.since(leftMark);
        List<LeftStationBatch> stationBatches = failure == null ? List.of() : leftStations.since(leftStationsMark);
        if (!left.isEmpty() && !stationBatches.isEmpty()) {
            return settleLeftBoth(left, stationBatches, parts, missing, failure);
        }
        if (!left.isEmpty()) {
            return settleLeftCooking(left, parts, missing, failure);
        }
        if (!stationBatches.isEmpty()) {
            return settleLeftStations(stationBatches, parts, missing, failure);
        }
        if (failure == null) {
            String got = parts.isEmpty()
                    ? "拿到了：这次经 " + viaText()
                    : "拿到了：这次经 " + viaText() + " 拿到 " + (input.requests().size() == 1
                            ? parts.getFirst() + "，身上现在有 " + carriedInAll + " 个"
                            : String.join("、", parts));
            return Next.done(TaskResult.builder(TaskResult.Status.DONE, withNameGlossary(got))
                    .details(details()).build());
        }
        // 单物品同时报本次净新增与当前持有。已有存货不抵消这次要求再拿的数量。
        String stock = input.requests().size() == 1 ? "，身上现在有 " + carriedInAll + " 个" : "";
        if (gainedInAll > 0) {
            String got = input.requests().size() == 1
                    ? "部分拿到：经 " + viaText() + " 拿到 " + parts.getFirst()
                    : "部分拿到：这次经 " + viaText() + " 拿到 " + String.join("、", parts);
            return Next.done(TaskResult.builder(TaskResult.Status.PARTIAL,
                    withNameGlossary(got + stock + (input.requests().size() == 1 ? "，" : "；") + String.join("、", missing)))
                    .problem(failure)
                    .remaining(List.copyOf(missing))
                    .details(details()).build());
        }
        String shortage = String.join("、", missing);
        String reason = failure.headline();
        return Next.done(TaskResult.builder(TaskResult.Status.FAILED, withNameGlossary("拿东西没有完成：这次未新增" + stock
                        + "；" + (reason.contains(shortage) ? reason : shortage + "；" + reason)))
                .remaining(List.copyOf(missing)).problem(failure).build());
    }

    // 装好炉先走了：东西在炉子里烧着，一件都还没进包也是 partial，不算失败。结论句说拿到了什么、几炉留着烧、
    // 约几分钟后回来取；问题按"还没到取的时候"讲清每一炉和到点怎么做（一次要几样、别的那样另有原因时照原样交，
    // 里面已经写着这一炉）；details.left_cooking 逐台给数。
    private Next<Phase> settleLeftCooking(List<LeftCooking> left, List<String> parts, List<String> missing,
            Problem failure) {
        long minutes = left.stream().mapToLong(LeftCooking::readyInMinutes).min().orElse(1);
        String got = parts.isEmpty() ? "还没拿到" : "部分拿到：经 " + viaText() + " 拿到 " + String.join("、", parts);
        String where = left.size() == 1 ? "一炉留在" + left.getFirst().kind().displayName() + "里烧"
                : left.size() + " 炉留在炉子里烧";
        Problem problem = failure.kind() != Problem.Kind.WRONG_TIME ? failure
                : Problem.of(Problem.Kind.WRONG_TIME,
                        "装好炉先走了：" + left.stream().map(LeftCooking::sentence).collect(Collectors.joining("；")),
                        left.stream().map(LeftCooking::suggestion).collect(Collectors.joining("；")));
        return Next.done(TaskResult.builder(TaskResult.Status.PARTIAL,
                        withNameGlossary(got + "；" + where + "，约 " + minutes + " 分钟后回来取"))
                .problem(problem)
                .remaining(List.copyOf(missing))
                .details(buildDetails(left, null))
                .build());
    }

    // 箱式加工站投料离开：原料已在加工站里运转，即使尚未出货也按 PARTIAL 收场并给出计时编号与取货提示。
    private Next<Phase> settleLeftStations(List<LeftStationBatch> batches, List<String> parts, List<String> missing,
            Problem failure) {
        long seconds = batches.stream().mapToLong(LeftStationBatch::readyInSeconds).min().orElse(20L);
        String got = parts.isEmpty() ? "还没拿到" : "部分拿到：经 " + viaText() + " 拿到 " + String.join("、", parts);
        String where = batches.size() == 1
                ? "已投进加工站「" + batches.getFirst().stationName() + "」烧炼"
                : batches.size() + " 批留在箱式加工站里烧炼";
        Problem problem = failure.kind() != Problem.Kind.WRONG_TIME ? failure
                : Problem.of(Problem.Kind.WRONG_TIME,
                        "已投料进加工站先去干别的：" + batches.stream().map(LeftStationBatch::sentence)
                                .collect(Collectors.joining("；")),
                        batches.stream().map(LeftStationBatch::suggestion).collect(Collectors.joining("；")));
        return Next.done(TaskResult.builder(TaskResult.Status.PARTIAL,
                        withNameGlossary(got + "；" + where + "，约 " + seconds + " 秒后回来取"))
                .problem(problem)
                .remaining(List.copyOf(missing))
                .details(buildDetails(null, batches))
                .build());
    }

    // 多物品同时留有原版熔炉与箱式加工站批次时，合并结算并完整保留 left_cooking 与 left_stations 及其计时编号。
    private Next<Phase> settleLeftBoth(List<LeftCooking> left, List<LeftStationBatch> batches,
            List<String> parts, List<String> missing, Problem failure) {
        String got = parts.isEmpty() ? "还没拿到" : "部分拿到：经 " + viaText() + " 拿到 " + String.join("、", parts);
        String furnaceWhere = left.size() == 1 ? "一炉留在" + left.getFirst().kind().displayName() + "里烧"
                : left.size() + " 炉留在炉子里烧";
        String stationWhere = batches.size() == 1
                ? "一批留在加工站「" + batches.getFirst().stationName() + "」烧炼"
                : batches.size() + " 批留在箱式加工站里烧炼";
        List<String> sentences = new ArrayList<>();
        left.forEach(item -> sentences.add(item.sentence()));
        batches.forEach(item -> sentences.add(item.sentence()));
        List<String> suggestions = new ArrayList<>();
        left.forEach(item -> suggestions.add(item.suggestion()));
        batches.forEach(item -> suggestions.add(item.suggestion()));
        Problem problem = failure.kind() != Problem.Kind.WRONG_TIME ? failure
                : Problem.of(Problem.Kind.WRONG_TIME,
                        "留着烧炼先去干别的：" + String.join("；", sentences),
                        String.join("；", suggestions));
        return Next.done(TaskResult.builder(TaskResult.Status.PARTIAL,
                        withNameGlossary(got + "；" + furnaceWhere + "，另有" + stationWhere))
                .problem(problem)
                .remaining(List.copyOf(missing))
                .details(buildDetails(left, batches))
                .build());
    }

    // 这一样拿到几件的写法：要的是一类（标签）时括号里说清拿到的是哪几样。
    private String gainedText(ItemRequest request, int gained) {
        return gained + " 个" + request.wanted().describe() + whichOnes(request);
    }

    // 结果摘要末尾的物品名对照行：正文不动，只对摘要里实际出现的注册 ID 追加，查不到当前语言名字的不追加。
    private String withNameGlossary(String summary) {
        return ItemNameGlossary.append(summary, glossaryIds(), names);
    }

    // 这次要的每样的具体注册 ID：点名的物品给它的 ID，标签要法落到开场清点见过的那几样；正文里没出现的由对照行机制过滤掉。
    private Set<String> glossaryIds() {
        Set<String> ids = new LinkedHashSet<>();
        for (ItemRequest request : input.requests()) {
            String itemId = request.wanted().itemId();
            if (itemId != null) ids.add(itemId);
            ids.addAll(byItemAtStart.getOrDefault(request.wanted().specifier(), Map.of()).keySet());
        }
        return ids;
    }

    /**
     * 卡住的收尾说明不带逐层嵌套的进行经过：进行中那句一层套一层（第几步、第几种做法），
     * 倒给 LLM 只会把真正的问题埋进括号堆里（实机里嵌了十一层）。结论一句；
     * 这一场试过哪些做法、各为什么不成，由拿东西的引擎摊平讲一次。
     */
    @Override protected Problem noProgressProblem(ProgressTracker.Status status) {
        if (!(status instanceof ProgressTracker.Status.Stuck stuck)) {
            return super.noProgressProblem(status);
        }
        StringBuilder message = new StringBuilder("推进了 ").append(stuck.idleTicks())
                .append(" 刻都没有新进展，做不下去了");
        String tried = acquisition.triedSoFar();
        if (!tried.isEmpty()) message.append("；这一场试过的：").append(tried);
        return Problem.of(Problem.Kind.STUCK, message.toString());
    }

    @Override protected ResultDetails details() {
        return buildDetails(null, null);
    }

    private ObtainedVia buildDetails(List<LeftCooking> left, List<LeftStationBatch> stationBatches) {
        List<ObtainedVia.LeftFurnace> furnaces = left == null ? null
                : left.stream().map(ObtainedVia.LeftFurnace::of).toList();
        List<ObtainedVia.LeftStation> stations = stationBatches == null ? null
                : stationBatches.stream().map(ObtainedVia.LeftStation::of).toList();
        List<ObtainedVia.Pit> pits = dugPits.since(pitsMark).stream().map(ObtainedVia.Pit::of).toList();
        if (!chainSettled) {
            chainSettled = true;
            settledChainMining = chainLedger.completeSince(chainMark).orElse(null);
        }
        return new ObtainedVia(List.copyOf(obtainedVia), furnaces, stations, pits, settledChainMining);
    }

    // 要的是一类（标签）时说清拿到的是哪几样：要"能吃的"拿回来面包还是生牛肉，下一步怎么吃、要不要烤不一样。
    private String whichOnes(ItemRequest request) {
        if (!request.wanted().isTag()) return "";
        List<String> parts = new ArrayList<>();
        Map<String, Integer> before = byItemAtStart.getOrDefault(request.wanted().specifier(), Map.of());
        CarriedItems.matchingByItem(backpack, offhand, request.wanted(), tags).forEach((itemId, count) -> {
            int gained = count - before.getOrDefault(itemId, 0);
            if (gained > 0) parts.add(itemId + " " + gained + " 个");
        });
        return parts.isEmpty() ? "" : "（" + String.join("、", parts) + "）";
    }

    // 一条都没拿到时结果里不编途径：summary 说清是失败，细节给空列表。
    private String viaText() {
        return obtainedVia.isEmpty() ? "身上已有的" : String.join("、", obtainedVia);
    }
}
