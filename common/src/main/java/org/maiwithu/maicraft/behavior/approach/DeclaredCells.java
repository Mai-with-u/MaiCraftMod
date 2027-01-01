// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.approach;

import net.minecraft.core.BlockPos;

/**
 * 蓝图声明格：只读接口，问"这一格在不在这次任务声明要动的范围里"。
 * 靠近动作用它回答"高处站位的脚下是不是自己这次要砌的东西"：在，比人高出一跳以上的站位
 * 走不通一个就不整批砍，挨个试到候选用尽再进补救。施工接蓝图声明范围；
 * 出行、采集这类没有声明范围的调用方不传，按空集算，一切照旧。
 */
public interface DeclaredCells {

    /** 这一格是否在这次任务声明要动的范围里。 */
    boolean contains(BlockPos at);
}
