// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.perception;

import java.util.Objects;

import org.maiwithu.maicraft.kernel.event.EventFacts;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;

/**
 * 别的玩家用了一下机器与机关的结构化事实：挂在 {@code player_block_use} 事件的
 * {@code player_block_use} 字段上，宿主按 uuid 认人、按 block 与 at 认是哪台机器，不解析句子。
 * 按人与方块合并的一条说的是同一格的连着几下；一分钟里刷屏溢出的合并条只有次数，
 * block、at、held 为 null（混着好几格，说不得哪台）。
 *
 * @param name  玩家名
 * @param uuid  玩家的真实 UUID
 * @param id    玩家此刻的观察编号；看不见他时为 null
 * @param block 用的是哪个方块（注册 ID）；溢出合并条为 null
 * @param at    那格方块的坐标与维度；溢出合并条为 null
 * @param count 合并的次数，从 1 起
 * @param held  他当时手里拿着的东西名，空手为空串；溢出合并条为 null
 */
public record PlayerBlockUse(String name, String uuid, String id, String block, WorldPosition at,
                             int count, String held) implements EventFacts {

    public PlayerBlockUse {
        Objects.requireNonNull(name, "name");
        if (name.isBlank()) throw new IllegalArgumentException("玩家名不能为空");
        Objects.requireNonNull(uuid, "uuid");
        if (uuid.isBlank()) throw new IllegalArgumentException("玩家 UUID 不能为空");
        if (count < 1) throw new IllegalArgumentException("操作次数至少为 1：" + count);
    }

    @Override public String field() {
        return "player_block_use";
    }
}
