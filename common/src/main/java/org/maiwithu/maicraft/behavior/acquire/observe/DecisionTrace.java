// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.observe;

import java.util.List;
import java.util.Locale;

import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceQuote;
import org.maiwithu.maicraft.kernel.ability.GoalEstimate;
import org.maiwithu.maicraft.kernel.task.ActionStatus;

/**
 * 一条真实拿东西决策的观测轨迹：记候选、选中报价、起止刻和实际进包结果，收场或中断时只写一条记录。
 * 关闭时用 {@link #NONE}，所有方法都是空操作；观测失败不得影响拿东西本身。
 */
public final class DecisionTrace {

    /** 关闭观测时的空轨迹。 */
    public static final DecisionTrace NONE = new DecisionTrace(null, "", null, 0);

    private final JsonlDecisionLog log;
    private final String id;
    private final ItemRequest request;
    private final int carriedAtStart;
    private long startedTick = -1;
    private List<String> candidates = List.of();
    private String source = "";
    private String via = "";
    private double estimatedTicks;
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

    /** 问价排出的候选说明（来源、件数、总代价）。 */
    public void plan(List<String> candidates) {
        if (!active()) return;
        this.candidates = List.copyOf(candidates);
    }

    /** 选中的来源、途径与报价；预计耗时按报价里的走路与等待时间折成游戏刻。 */
    public void chosen(String source, String via, SourceQuote.Offer offer) {
        if (!active()) return;
        this.source = source;
        this.via = via;
        this.estimatedTicks = Math.round(offer.cost().workBlocks() / GoalEstimate.BLOCKS_PER_SECOND * 20);
    }

    /** 每刻推进后看一眼：记下开始刻；收场时写出实际净新增、结果与划掉过的来源。 */
    public void observe(long tick, ActionStatus status, int carriedNow, List<String> fallbacks) {
        if (!active() || emitted) return;
        if (startedTick < 0) startedTick = tick;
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
        log.record(new DecisionRecord(id, startedTick, tick, request.wanted().specifier(), request.count(),
                candidates, source, via, estimatedTicks, gained, outcome, failure, fallbacks));
    }

    /** 没走到收场就被关掉（打断、离场或断线）：按未结算的未知写一条，不冒充空手而回。 */
    public void abandon() {
        if (!active() || emitted) return;
        emitted = true;
        log.record(new DecisionRecord(id, startedTick, -1, request.wanted().specifier(), request.count(),
                candidates, source, via, estimatedTicks, 0, "unknown", "", List.of()));
    }
}
