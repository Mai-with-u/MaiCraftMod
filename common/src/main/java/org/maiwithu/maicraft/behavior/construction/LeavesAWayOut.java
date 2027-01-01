// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.construction;

import java.util.HashSet;
import java.util.Set;

import net.minecraft.core.BlockPos;
import org.maiwithu.maicraft.behavior.navigation.SealedPocket;

/**
 * 出口格判断（纯函数）：这一块放完以后，人站的这一格还能不能走到工地外面的空地。
 * 问的是出行层"封死的坑"判断（SealedPocket），施工多传一件事——还没砌的蓝图格也算障碍：
 * 它们按砌筑顺序马上也会砌上，人不能指望从还没砌的空档里一直走出去。人站的格会被围死的那一块是出口格，
 * 砌筑先不砌它，排到这一层其他格都砌完之后，人走到工地外面从外面砌。
 *
 * <p>人站得比蓝图最低层高时不问：盖塔、盖柱子时人站在半截结构顶上，或者踩着施工、走路垫的台阶，
 * 往下跳三格够不到地面，按走路的规矩确实"出不去"，但他本来就在往上盖、盖完顺着下去——那不是被困，
 * 是施工的正常位置。只看高度不看脚下踩的是什么：脚下那块可能是施工垫的，也可能是带人上高处站位时
 * 走路自己垫的，施工这边认不全。只有人和蓝图最低层站在同一高度时才有被自己砌的墙封死这回事。
 */
final class LeavesAWayOut {

    /** 问出不出得去时往下只认几格以内的跳法：三格以内跳下去不摔伤，与走路脱困判断认"跳得下去"的标准一致。 */
    static final int MAX_DROP = 3;

    private LeavesAWayOut() {}

    /**
     * 这一格放完是不是会把人围死：把这一块连同还没砌的蓝图格一起当障碍，问人脚下这一格是不是被封死。
     * 人不知道站在哪时答不会（不猜，不为说不清的情况拦砌筑）；人站得比蓝图最低层高时不问——人在往上盖，不是被困；
     * 脚下那格就是要放的格时它放不下来（被身体占着），不算障碍。
     *
     * @param lowestDeclaredY 蓝图最低那层的 y
     */
    static boolean sealedAfterPlacing(SealedPocket pockets, BlockPos toPlace, Set<BlockPos> pendingCells, int lowestDeclaredY,
                                      BlockPos feet, int maxDrop) {
        if (feet == null || feet.getY() > lowestDeclaredY) return false;
        Set<BlockPos> walls = new HashSet<>(pendingCells);
        walls.add(toPlace.immutable());
        walls.remove(feet);
        return pockets.sealed(feet, walls, maxDrop);
    }
}
