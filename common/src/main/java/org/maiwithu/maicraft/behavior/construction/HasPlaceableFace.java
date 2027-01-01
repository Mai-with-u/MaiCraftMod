// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.construction;

import java.util.Set;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;

/**
 * 一格有没有能贴的面（纯函数）：六个相邻格里有一个实心方块，这一格就贴着它放得下。
 * 开工时问一遍，把六面都是空气的悬空格摘出来——那种格每一面都去找站位、都走不通，试完才放弃，白耗。
 * 有面的格不在这里核实站位能不能站人，放的时候站位搜索会找；这里只把连放的机会都没有的格挑出来。
 */
final class HasPlaceableFace {

    /** 下方看几层：隔一层楼的顶也算（先砌一层的顶，柱子就有面了）。 */
    private static final int BELOW_LAYERS = 3;
    /** 下方看多宽：砌好之后能成为这一格六邻的范围（更远的格给的是站位，不在这里等）。 */
    private static final int HORIZONTAL_REACH = 1;

    private HasPlaceableFace() {}

    /** 这一格现在有没有能贴的面：六个相邻格里有一个实心方块（没加载的格不算，不猜）。 */
    static boolean anyFace(ReadsBlocks world, BlockPos pos) {
        for (Direction side : Direction.values()) {
            BlockPos neighbor = pos.relative(side);
            if (world.loaded(neighbor) && TemporaryBlocks.solid(world, neighbor)) return true;
        }
        return false;
    }

    /**
     * 这一格的下方一到三层、水平一格内有没有蓝图的格：有就要等下面的砌好（先砌一层的顶），
     * 下面砌好这些格就是它的六邻，面就有了；按蓝图算，不看现在砌没砌。
     */
    static boolean supportBelow(Set<BlockPos> declared, BlockPos pos) {
        for (BlockPos other : declared) {
            int dy = pos.getY() - other.getY();
            if (dy < 1 || dy > BELOW_LAYERS) continue;
            if (Math.abs(other.getX() - pos.getX()) > HORIZONTAL_REACH) continue;
            if (Math.abs(other.getZ() - pos.getZ()) > HORIZONTAL_REACH) continue;
            return true;
        }
        return false;
    }
}
