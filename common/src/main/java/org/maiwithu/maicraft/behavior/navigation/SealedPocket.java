// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation;

import java.util.Set;

import net.minecraft.core.BlockPos;

/**
 * 封死的坑：从脚下这一格能站人的格子铺开（只走、不挖不垫），看铺到的是不是一小片出不去的格子。
 * 出行层用它认自己被困住了；施工砌墙留出口也问它——这一块放完人还出不去，就先不砌，排到最后从外面砌。
 * 现场读数在实现一侧：客户端按真实现场答；没有现场可看的地方（纯服务端模式）用 {@link #NONE}，总是答出得去。
 */
public interface SealedPocket {

    /**
     * 脚下这一格是不是被封死了。
     *
     * @param feet    人脚下的格
     * @param extra   额外当障碍的格：本来能走、马上也会挡路的格（施工把还没砌的蓝图格传进来）
     * @param maxDrop 往下只认多高的跳法
     * @return 被封死返回 true；没有现场可看、或人不在世界里时返回 false（不猜，不为说不清的情况拦砌筑）
     */
    boolean sealed(BlockPos feet, Set<BlockPos> extra, int maxDrop);

    /** 没有现场可看（纯服务端模式）：脚下这一格总是走得出去。 */
    SealedPocket NONE = (feet, extra, maxDrop) -> false;
}
