// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.approach;

import net.minecraft.core.BlockPos;

/** 靠近动作测试（ApproachTest）多测共用的距离规则与目标方块常量。 */
final class ApproachTestDoubles {

    static final ReachRules REACH = new ReachRules(4.5, 3.0, 3, 1.62);
    static final BlockPos 目标 = new BlockPos(3, 64, 0);
}
