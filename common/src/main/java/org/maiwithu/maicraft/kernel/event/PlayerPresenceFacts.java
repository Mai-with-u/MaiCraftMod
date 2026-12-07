// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.kernel.event;

import java.util.Objects;

/**
 * 玩家上线/下线事件说的那位玩家：随 {@link TaskEvent.Kind#PLAYER_JOINED} 或
 * {@link TaskEvent.Kind#PLAYER_LEFT} 发出，挂在事件的 player 字段上
 * （与 {@code player_body_language}、{@code follow_status} 的 player 同一个写法），
 * 宿主按 uuid 认人，不以易变的游戏名作唯一键。
 *
 * @param name 玩家名
 * @param uuid 玩家的真实 UUID
 */
public record PlayerPresenceFacts(String name, String uuid) implements EventFacts {

    public PlayerPresenceFacts {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(uuid, "uuid");
    }

    @Override public String field() {
        return "player";
    }
}
