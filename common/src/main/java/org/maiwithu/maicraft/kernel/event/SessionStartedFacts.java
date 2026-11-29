// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.kernel.event;

import java.util.Objects;

/**
 * 会话上线事件附带的归档锚点与事实：随 {@link TaskEvent.Kind#SESSION_STARTED} 发出，
 * 带上世界编号、维度、运行模式、角色真实 UUID、上线原因与摘要，供外部长期记忆系统建立归档锚点。
 *
 * @param worldId     存档或服务器的世界编号
 * @param dimension   上线时所在维度标识
 * @param runtimeMode 当前运行模式（{@code client} 或 {@code server_bot}）
 * @param playerUuid  角色玩家的真实 UUID
 * @param reason      本次上线原因（例如定时唤醒、服主手动唤醒、客户端登录）
 * @param summary     本次上线的一句话摘要
 */
public record SessionStartedFacts(
        String worldId,
        String dimension,
        RuntimeMode runtimeMode,
        String playerUuid,
        String reason,
        String summary
) implements EventFacts {

    public SessionStartedFacts {
        Objects.requireNonNull(worldId, "worldId");
        Objects.requireNonNull(dimension, "dimension");
        Objects.requireNonNull(runtimeMode, "runtimeMode");
        Objects.requireNonNull(playerUuid, "playerUuid");
        reason = reason == null ? "" : reason;
        summary = summary == null ? "" : summary;
    }

    @Override
    public String field() {
        return "session_started";
    }
}
