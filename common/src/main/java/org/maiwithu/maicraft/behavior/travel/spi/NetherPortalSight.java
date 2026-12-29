// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.travel.spi;

import java.util.List;
import java.util.Set;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.player.Player;

/** 读已加载的下界门实体和正在生成的门面。占位方块本身不说明门通往哪里。 */
@FunctionalInterface
public interface NetherPortalSight {
    List<Opening> look(Player player, BlockPos center, int radius);

    /** 门面所占的格子和垂直于门面的轴。生成提示还没有目的维度，不能拿来走。 */
    record Opening(Set<BlockPos> cells, Direction.Axis normal, String destination) {
        public Opening {
            cells = Set.copyOf(cells);
        }

        public boolean generating() {
            return destination == null;
        }
    }
}
