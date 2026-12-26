// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation.engine;

import java.util.List;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;

import org.maiwithu.maicraft.behavior.navigation.spi.NavSqueezableObstacles;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.player.PlayerInput;

/**
 * 可挤过障碍的通行等待协调件：下一个路点格被静止的被动动物占住时先原地停步等它走开
 * （动物常自己溜达开），等满上限仍占着就放行，靠原版碰撞用身体把动物顶开继续走；
 * 顶不开时由停滞检测照常接管，如实收场。等满过的那格不再重复等待，避免"等完又等"原地打转。
 * 会走动的动物不等待（马上就走开了）；角色自己拴绳牵着的随行动物不在此列，
 * 停步与倒退的配速归拴绳牵行控速，等待判断与占格计数共用可挤过障碍分类那一份。
 */
final class NavSqueezableObstacleWait {

    /** 原地等动物自己走开的上限时长（刻，约两秒）：多数动物几步就溜达开了，再久就该用身体顶开。 */
    static final int MAX_WAIT_TICKS = 40;

    private long waitingSince = -1L;
    private boolean waiting;
    /** 等满上限放行的那格：这趟里对它不再重复等待，改用身体顶开。 */
    private BlockPos gaveUpCell;

    /**
     * 实时入口：角色站在地面上时，读下一路点格上有没有静止占格的被动动物，有则下发停步并等待。
     */
    boolean holdsRoute(PlayerContext context, BlockPos nextCell) {
        if (context == null || nextCell == null) return false;
        Player player = context.player();
        Level level = context.gameLevel();
        if (player == null || level == null || !player.onGround()) return false;
        List<Entity> animals = level.getEntities(player, NavSqueezableObstacles.cellProbe(nextCell),
                candidate -> NavSqueezableObstacles.waitsOnCell(candidate, player, nextCell));
        if (!holds(context.gameTick(), nextCell, animals)) return false;
        // 等待期间原地刹车：动物常自己溜达开，先把身体停稳。
        if (context.input() != null) {
            context.input().applyNavigationMovement(PlayerInput.Movement.STOPPED, context.gameTick());
        }
        return true;
    }

    /**
     * 纯函数节律判断：这一刻该不该为动物占格原地停步。
     *
     * @param tick    当前游戏刻号
     * @param nextCell 下一个路点格
     * @param animals 正静止占着这格的被动动物（实时读出的清单，空即放行）
     */
    boolean holds(long tick, BlockPos nextCell, List<Entity> animals) {
        if (animals == null || animals.isEmpty()) {
            waiting = false;
            waitingSince = -1L;
            return false;
        }
        // 等满上限放行的那格不再等：接下来靠原版碰撞顶开，顶不开走停滞检测如实收场。
        if (nextCell != null && nextCell.equals(gaveUpCell)) return false;
        if (!waiting) {
            waiting = true;
            waitingSince = tick;
        }
        if (tick - waitingSince >= MAX_WAIT_TICKS) {
            gaveUpCell = nextCell;
            waiting = false;
            waitingSince = -1L;
            return false;
        }
        return true;
    }

    /** 当前是否正处于等动物让路的状态。 */
    boolean waiting() {
        return waiting;
    }

    /** 重置等待状态：重算路线、停走或切换世界时调用，等满放行的记忆一并清掉。 */
    void reset() {
        waiting = false;
        waitingSince = -1L;
        gaveUpCell = null;
    }
}
