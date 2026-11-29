// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.player;

import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.player.Player;

/**
 * 角色挨打的事实出口：伤害来源说清了是谁、什么伤（摔落、溺水、仙人掌、哪只怪），
 * 由游戏接口层在游戏主线程喂进来。听的一方据此记仇、给提醒，不用再猜"血掉了是谁打的"。
 */
public interface DamageObserver {

    /**
     * 角色受到一次伤害。
     *
     * @param source   原版的伤害来源：类型（msgId）与造成伤害的实体（可能为空）
     * @param gameTick 这一刻的游戏刻
     */
    void hurt(Player player, DamageSource source, long gameTick);
}
