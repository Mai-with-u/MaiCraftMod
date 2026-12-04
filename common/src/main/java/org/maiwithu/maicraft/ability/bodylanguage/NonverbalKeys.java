// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.bodylanguage;

import org.maiwithu.maicraft.game.player.PlayerContext;

/**
 * 肢体动作（挥手、拍一下）按攻击键与准星核对的双端接口：
 * 客户端实现委托给 {@code AttackKeyPress}，纯服务端实现基于 {@code FirstPersonScene}
 * 与 {@code ServerPlayer} 原生挥手/攻击执行，零客户端依赖。
 */
public interface NonverbalKeys {

    /** 准星此刻是否什么都没指着（空处挥手前提）。 */
    boolean aimsAtNothing();

    /** 准星此刻指着的实体编号；未命中实体时返回 -1。 */
    int aimedEntity();

    /** 眼前是否处于可出手的世界状态（未打开遮挡界面）。 */
    boolean worldInFront();

    /** 占用本刻交互机会并执行一次挥手或轻拍出手。 */
    boolean press(PlayerContext player);
}
