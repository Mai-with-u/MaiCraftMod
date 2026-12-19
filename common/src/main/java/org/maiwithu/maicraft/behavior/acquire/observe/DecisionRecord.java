// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.observe;

import java.util.List;

/**
 * 一条拿东西决策的旁路记录：只记这次真实选中的路线与现场报出的候选、起止刻和实际进包结果，
 * 不记没选的路线实测、聊天、凭证或整份背包。时间以游戏刻记，开始与结束不齐全时按未结算的未知算。
 *
 * @param id              这次决策的编号（同一角色日志内递增）
 * @param startedTick     第一次推进的游戏刻；未知为 -1
 * @param endedTick       收场时的游戏刻；没结算为 -1
 * @param request         要的东西写法，例如 minecraft:oak_log
 * @param requested       这次要多拿几件
 * @param candidates      问价时候选来源的说明（来源、件数、总代价）
 * @param source          最终选中的来源说明；没选出来为空串
 * @param via             选中的途径名；没选出来为空串
 * @param estimatedTicks  选中报价按走路速度折出的预计游戏刻；没选出来为 0
 * @param gained          这次实际进包几件（已确认的净新增）
 * @param outcome         done、partial、failed 或 unknown（没结算完）
 * @param failureType     失败问题的种类；没有失败为空串
 * @param fallbacks       这次划掉或走空过的来源说明
 */
public record DecisionRecord(String id, long startedTick, long endedTick, String request, int requested,
        List<String> candidates, String source, String via, double estimatedTicks, int gained,
        String outcome, String failureType, List<String> fallbacks) {

    public DecisionRecord {
        id = id == null ? "" : id;
        request = request == null ? "" : request;
        candidates = candidates == null ? List.of() : List.copyOf(candidates);
        source = source == null ? "" : source;
        via = via == null ? "" : via;
        outcome = outcome == null ? "unknown" : outcome;
        failureType = failureType == null ? "" : failureType;
        fallbacks = fallbacks == null ? List.of() : List.copyOf(fallbacks);
    }

    /** 这条决策有没有可以算耗时的起止刻。 */
    public boolean hasDuration() {
        return startedTick >= 0 && endedTick >= startedTick;
    }

    /** 实际花了多少刻；没有完整起止时返回 -1。 */
    public long durationTicks() {
        return hasDuration() ? endedTick - startedTick : -1;
    }
}
