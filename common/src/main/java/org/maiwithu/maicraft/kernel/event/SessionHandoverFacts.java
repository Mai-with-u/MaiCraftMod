// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.kernel.event;

import java.util.List;
import java.util.Objects;

/**
 * 会话交接与休眠收尾事件附带的归档锚点与本趟摘要：随 {@link TaskEvent.Kind#SESSION_HANDOVER} 发出，
 * 在真人客户端接管、到达运行上限或主动休眠时交给外部 Agent 完成长期经历归档。
 *
 * @param worldId          存档或服务器的世界编号
 * @param dimension        收尾时所在维度标识
 * @param runtimeMode      交接前的运行模式（{@code client} 或 {@code server_bot}）
 * @param playerUuid       角色玩家的真实 UUID
 * @param handoverReason   交接或休眠原因（例如真人客户端登录接管、空闲超时、主动休眠）
 * @param summary          本趟会话的一句话总结
 * @param completedGoals   本趟完成的目标概要列表
 * @param changedLandmarks 本趟新增或更新的地标名列表
 * @param changedBuildings 本趟新增或更新的建筑名列表
 * @param recentChatCount  本趟收到的聊天消息条数
 */
public record SessionHandoverFacts(
        String worldId,
        String dimension,
        RuntimeMode runtimeMode,
        String playerUuid,
        String handoverReason,
        String summary,
        List<String> completedGoals,
        List<String> changedLandmarks,
        List<String> changedBuildings,
        int recentChatCount
) implements EventFacts {

    public SessionHandoverFacts {
        Objects.requireNonNull(worldId, "worldId");
        Objects.requireNonNull(dimension, "dimension");
        Objects.requireNonNull(runtimeMode, "runtimeMode");
        Objects.requireNonNull(playerUuid, "playerUuid");
        handoverReason = handoverReason == null ? "" : handoverReason;
        summary = summary == null ? "" : summary;
        completedGoals = completedGoals == null ? List.of() : List.copyOf(completedGoals);
        changedLandmarks = changedLandmarks == null ? List.of() : List.copyOf(changedLandmarks);
        changedBuildings = changedBuildings == null ? List.of() : List.copyOf(changedBuildings);
        if (recentChatCount < 0) {
            throw new IllegalArgumentException("recentChatCount 不能为负数：" + recentChatCount);
        }
    }

    @Override
    public String field() {
        return "session_handover";
    }
}
