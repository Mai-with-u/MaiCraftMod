// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.observe;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;

import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceQuote;
import org.maiwithu.maicraft.kernel.ability.GoalEstimate;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.task.ActionStatus;

/**
 * 一条真实拿东西决策的观测轨迹：记候选、选中报价、起止刻和实际进包结果，收场或中断时只写一条记录。
 * 另记划掉或走空的来源（连位置与种类）、途中用掉与丢掉的东西、被临时任务打断的段、问价的墙钟开销。
 * 关闭时用 {@link #NONE}，所有方法都是空操作；观测失败不得影响拿东西本身。
 */
public final class DecisionTrace {

    /** 关闭观测时的空轨迹。 */
    public static final DecisionTrace NONE = new DecisionTrace(null, "", null, 0);

    /** 上界为什么现在还空着：扑空后恢复花费的估法在估算里已有，执行时这条记录还没接上那份估法。 */
    private static final String UPPER_NOTE = "上界留空：扑空后恢复花费的估法在估算里已有，这条执行记录还没接上";

    private final JsonlDecisionLog log;
    private final String id;
    private final ItemRequest request;
    private final int carriedAtStart;
    private long startedTick = -1;
    private String startedAt = "";
    /** 上一回推进到哪一刻：隔了几刻才再推进，中间就是一段被打断的空当。 */
    private long lastObservedTick = -1;
    private final List<EvidenceEntry> evidence = new ArrayList<>();
    private int roundStart;
    private List<String> candidates = List.of();
    private String source = "";
    private String via = "";
    private String selectionReason = "";
    private final List<String> attempts = new ArrayList<>();
    private final List<Fallback> fallbacks = new ArrayList<>();
    private final List<Consumption> consumed = new ArrayList<>();
    private final List<Interruption> interruptions = new ArrayList<>();
    private double estimatedTicks;
    private double estimateLowerTicks = -1;
    /** 正在动手的这一处报价的位置：划掉或走空时连位置一起记；来源没报位置就空着。 */
    private String stepAt = "";
    private long quoteNanos;
    private boolean emitted;

    DecisionTrace(JsonlDecisionLog log, String id, ItemRequest request, int carriedAtStart) {
        this.log = log;
        this.id = id;
        this.request = request;
        this.carriedAtStart = carriedAtStart;
    }

    /** 这条轨迹有没有接上记录出口：关着时调用方可以跳过整个观测。 */
    public boolean active() {
        return log != null;
    }

    /** 挑路排出的候选说明，与问价时所有能看见的报价（说明、件数、位置）。 */
    public void plan(List<String> candidates, List<EvidenceEntry> evidence) {
        if (!active()) return;
        this.candidates = List.copyOf(candidates);
        // 后一站问价不能盖掉上一站实际见过的库存。
        roundStart = this.evidence.size();
        this.evidence.addAll(evidence);
    }

    /** 选中的来源、途径与报价；预计耗时按报价里的走路与等待时间折成游戏刻，落下界的点估计。 */
    public void chosen(String source, String via, SourceQuote.Offer offer) {
        if (!active()) return;
        this.source = source;
        this.via = via;
        this.selectionReason = "按总代价选中：" + source + "（" + Math.round(offer.cost().total()) + "）";
        this.stepAt = where(offer.at());
        // 走空后再换路，实际时长从第一次出发算，预估也累计所有尝试。记录交出时由记录本身复制清单。
        estimateLowerTicks = Math.max(0, estimateLowerTicks) + Math.round(offer.cost().workBlocks()
                / GoalEstimate.BLOCKS_PER_SECOND * 20);
        estimatedTicks = estimateLowerTicks;
        attempts.add(source + "｜" + (offer.hint() == null ? "" : offer.hint()));
    }

    /** 只给本轮动手的那一处补读数。同一格有多种报价分不清时不借给任何一份。 */
    public void opened(int count, int missing) {
        if (!active() || stepAt.isEmpty() || missing <= 0) return;
        int match = -1;
        for (int i = roundStart; i < evidence.size(); i++) {
            if (!evidence.get(i).at().equals(stepAt)) continue;
            if (match >= 0) return;
            match = i;
        }
        if (match >= 0) evidence.set(match, evidence.get(match).opened(count, missing));
    }

    /** 这一处的来源走空或被划掉了：连失败发生在哪一格与失败种类一起记，种类统一成小写。 */
    public void fellBack(String source, String kind) {
        if (!active()) return;
        fallbacks.add(new Fallback(source, stepAt, kind.toLowerCase(Locale.ROOT)));
    }

    /** 问价是游戏线程上的活：这一段花的墙钟纳秒累进这场决策的问价开销。掐的是整段问价段（含缺口重算与挑路分类），替调用方掐表。 */
    public ActionStatus timeQuote(Supplier<ActionStatus> quote) {
        if (!active()) return quote.get();
        long start = System.nanoTime();
        ActionStatus status = quote.get();
        quotedFor(System.nanoTime() - start);
        return status;
    }

    /** 记账口抄来的途中消耗：备料用掉的材料、用坏的工具、腾背包丢掉的。 */
    public void consumed(Consumption consumption) {
        if (!active()) return;
        consumed.add(consumption);
    }

    /** 这一刻问价在游戏线程上又花了这么多纳秒：各次问价累加成这一场的问价开销。 */
    public void quotedFor(long nanos) {
        if (!active() || nanos <= 0) return;
        quoteNanos += nanos;
    }

    /** 每刻推进后看一眼：记开始刻与中断段；收场时写出实际净新增与结果。 */
    public void observe(long tick, ActionStatus status, int carriedNow, WorldPosition at) {
        if (!active() || emitted) return;
        if (startedTick < 0) {
            startedTick = tick;
            startedAt = where(at);
        } else if (tick > lastObservedTick + 1) {
            // 中间隔了几刻没推进：临时任务插进去了，从没推进的第一刻起到回到这次拿东西的这一刻记一段。
            interruptions.add(new Interruption(lastObservedTick + 1, tick));
        }
        lastObservedTick = tick;
        if (!(status instanceof ActionStatus.Done) && !(status instanceof ActionStatus.Failed)) return;
        int gained = Math.max(0, carriedNow - carriedAtStart);
        String outcome;
        String failure = "";
        if (status instanceof ActionStatus.Failed failed) {
            outcome = gained > 0 ? "partial" : "failed";
            failure = failed.problem().kind().name().toLowerCase(Locale.ROOT);
        } else {
            outcome = "done";
        }
        emitted = true;
        log.record(newRecord(tick, where(at), gained, outcome, failure));
    }

    /** 没走到收场就被关掉（打断、离场或断线）：按未结算的未知写一条，不冒充空手而回。 */
    public void abandon() {
        if (!active() || emitted) return;
        emitted = true;
        log.record(newRecord(-1, "", 0, "unknown", ""));
    }

    // 收场写出一条：区间现在只有下界（点估计），上界缺的原因照实写进记录。
    // 划掉与走空的来源在各自现场经 fellBack 记过，这里不再抄一遍给说明用的经过句。
    private DecisionRecord newRecord(long endedTick, String endedAt, int gained, String outcome, String failureType) {
        String lowerNote = estimateLowerTicks < 0 ? "没选出路线，没有下界" : "";
        String note = (lowerNote.isEmpty() ? "" : lowerNote + "；") + UPPER_NOTE;
        return new DecisionRecord(id, startedTick, endedTick, request.wanted().specifier(), request.count(),
                startedAt, endedAt, evidence, candidates, source, via, selectionReason, estimatedTicks, attempts,
                gained, outcome, failureType, List.copyOf(fallbacks), List.copyOf(consumed),
                List.copyOf(interruptions), estimateLowerTicks, -1, note, quoteNanos);
    }

    // 位置的写法全仓一处：x,y,z，维度与角色当时所在的不同时才带 @维度。
    private static String where(WorldPosition at) {
        return EvidenceEntry.positionText(at);
    }
}
