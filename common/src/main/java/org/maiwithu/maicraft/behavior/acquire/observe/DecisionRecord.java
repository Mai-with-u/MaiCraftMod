// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.observe;

import java.util.List;

/**
 * 一条拿东西决策的旁路记录：只记这次真实选中的路线与现场报出的候选、起止刻和实际进包结果，
 * 不记没选的路线实测、聊天、凭证或整份背包。时间以游戏刻记，开始与结束不齐全时按未结算的未知算。
 *
 * @param id                 这次决策的唯一编号
 * @param startedTick        第一次推进的游戏刻；未知为 -1
 * @param endedTick          收场时的游戏刻；没结算为 -1
 * @param startedAt          第一次推进时角色所在位置（x,y,z@维度）；未知为空串
 * @param endedAt            收场时角色所在位置；未知为空串
 * @param request            要的东西写法，例如 minecraft:oak_log
 * @param requested          这次要多拿几件
 * @param evidence           问价时所有给得出价的来源与报价（说明、件数、位置、记忆年龄）
 * @param candidates         挑路后选中的候选说明（来源、件数、总代价）
 * @param source             最终选中的来源说明；没选出来为空串
 * @param via                选中的途径名；没选出来为空串
 * @param selectionReason    为什么选这份报价
 * @param estimatedTicks     各次尝试的报价按走路速度折出的累计预计游戏刻（点估计）；没选出来为 0
 * @param attempts           实际动手尝试过的来源线索，按先后
 * @param gained             这次实际进包几件（已确认的净新增）
 * @param outcome            done、partial、failed 或 unknown（没结算完）
 * @param failureType        失败问题的种类；没有失败为空串
 * @param fallbacks          划掉或走空过的来源，连失败位置与种类
 * @param consumed           这次途中已经用掉的东西（备料用掉的材料、用坏的工具、腾背包丢掉的）；没有为空
 * @param interruptions      被临时任务打断的每一段（开始刻、回到这次拿东西的刻）；没被打断为空
 * @param estimateLowerTicks 预测区间下界（刻），现在落点估计；没估出来为 -1
 * @param estimateUpperTicks 预测区间上界（刻）；扑空后恢复花费的估法在估算里已有，这条执行记录还没接上，现在总是 -1
 * @param estimateNote       区间缺哪一头、为什么缺；两头都齐了为空串
 * @param quoteNanos         这场决策里问价在游戏线程上花的墙钟纳秒
 */
public record DecisionRecord(String id, long startedTick, long endedTick, String request, int requested,
        String startedAt, String endedAt, List<EvidenceEntry> evidence, List<String> candidates, String source,
        String via, String selectionReason, double estimatedTicks, List<String> attempts, int gained,
        String outcome, String failureType, List<Fallback> fallbacks, List<Consumption> consumed,
        List<Interruption> interruptions, double estimateLowerTicks, double estimateUpperTicks,
        String estimateNote, long quoteNanos) {

    public DecisionRecord {
        id = id == null ? "" : id;
        request = request == null ? "" : request;
        startedAt = startedAt == null ? "" : startedAt;
        endedAt = endedAt == null ? "" : endedAt;
        evidence = evidence == null ? List.of() : List.copyOf(evidence);
        candidates = candidates == null ? List.of() : List.copyOf(candidates);
        source = source == null ? "" : source;
        via = via == null ? "" : via;
        selectionReason = selectionReason == null ? "" : selectionReason;
        attempts = attempts == null ? List.of() : List.copyOf(attempts);
        outcome = outcome == null ? "unknown" : outcome;
        failureType = failureType == null ? "" : failureType;
        fallbacks = fallbacks == null ? List.of() : List.copyOf(fallbacks);
        consumed = consumed == null ? List.of() : List.copyOf(consumed);
        interruptions = interruptions == null ? List.of() : List.copyOf(interruptions);
        estimateNote = estimateNote == null ? "" : estimateNote;
    }

    /** 这条决策有没有可以算耗时的起止刻。 */
    public boolean hasDuration() {
        return startedTick >= 0 && endedTick >= startedTick;
    }

    /** 实际花了多少刻；没有完整起止时返回 -1。 */
    public long durationTicks() {
        return hasDuration() ? endedTick - startedTick : -1;
    }

    /** 旧字段组合：没有可见证据、位置、逐次尝试与新字段时按空收场。 */
    public DecisionRecord(String id, long startedTick, long endedTick, String request, int requested,
            List<String> candidates, String source, String via, double estimatedTicks, int gained,
            String outcome, String failureType, List<String> fallbackNames) {
        this(id, startedTick, endedTick, request, requested, "", "", List.of(), candidates, source, via, "",
                estimatedTicks, List.of(), gained, outcome, failureType,
                fallbackNames == null ? List.of() : fallbackNames.stream().map(name -> new Fallback(name, "", ""))
                        .toList(),
                List.of(), List.of(), -1, -1, "", 0);
    }
}
