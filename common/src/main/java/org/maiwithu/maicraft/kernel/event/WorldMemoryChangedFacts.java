// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.kernel.event;

import java.util.Objects;

/**
 * 世界记忆里程碑变化附带的归档锚点与摘要：随 {@link TaskEvent.Kind#WORLD_MEMORY_CHANGED} 发出，
 * 记录新增或修改地标、建筑完工、新建机器档案等高层语义事实，便于外部长期记忆系统同步语义摘要。
 *
 * @param worldId     存档或服务器的世界编号
 * @param dimension   变更所在维度标识
 * @param runtimeMode 触发变更时的运行模式（{@code client} 或 {@code server_bot}）
 * @param playerUuid  角色玩家的真实 UUID
 * @param changeKind  记忆变化分类（例如 landmark、building、machine）
 * @param targetName  变更的地标、建筑或机器名称
 * @param summary     本次世界记忆变化的一句话摘要
 */
public record WorldMemoryChangedFacts(
        String worldId,
        String dimension,
        RuntimeMode runtimeMode,
        String playerUuid,
        String changeKind,
        String targetName,
        String summary
) implements EventFacts {

    public WorldMemoryChangedFacts {
        Objects.requireNonNull(worldId, "worldId");
        Objects.requireNonNull(dimension, "dimension");
        Objects.requireNonNull(runtimeMode, "runtimeMode");
        Objects.requireNonNull(playerUuid, "playerUuid");
        changeKind = changeKind == null ? "" : changeKind;
        targetName = targetName == null ? "" : targetName;
        summary = summary == null ? "" : summary;
    }

    @Override
    public String field() {
        return "world_memory_changed";
    }
}
