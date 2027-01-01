// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.construction;

import java.util.HashSet;
import java.util.Set;

import net.minecraft.core.BlockPos;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 出口格：放完会把人围死在工地里的那几格。砌筑先不砌它们，排到这一层其他格都砌完之后，人走到工地外面从外面砌；
 * 从外面够不着要贴的那一面就记下等下次从里面垫高再砌。判过的格登记在这里，挑格时跳过、放弃时照出口格交代。
 */
final class WayOutCells {

    private static final Logger LOG = LoggerFactory.getLogger(WayOutCells.class);

    private final ConstructionServices services;
    private final ConstructionSite site;
    /** 判过是出口格（放完会把人围死）的格：先不砌，排到这一层最后，从外面砌。 */
    private final Set<BlockPos> cells = new HashSet<>();

    WayOutCells(ConstructionServices services, ConstructionSite site) {
        this.services = services;
        this.site = site;
    }

    /** 判过是出口格的格：挑格时跳过，等依赖时不算它，放弃时照「从外面够不着」交代。 */
    boolean contains(BlockPos pos) {
        return cells.contains(pos);
    }

    // 这一格放完会不会把人围死（要放的格与还没砌的蓝图格一起当障碍，问出行层封死的坑）；人站得比蓝图最低层高时不问。
    boolean marks(PlannedCell cell, BlockPos feet) {
        Set<BlockPos> pending = new HashSet<>();
        for (BlockPos pos : site.declared()) if (site.needsWork(pos)) pending.add(pos);
        if (!LeavesAWayOut.sealedAfterPlacing(services.sealedPocket(), cell.pos(), pending, site.lowestDeclaredY(), feet,
                LeavesAWayOut.MAX_DROP)) {
            return false;
        }
        LOG.info("[施工] 放 {}：放完会把人围在工地里，先砌别的格，最后从外面砌这一格", cell.pos().toShortString());
        return true;
    }

    /** 判成出口格登记下来：这一层先砌别的格，它留到最后从外面砌。 */
    void mark(BlockPos pos) {
        cells.add(pos.immutable());
    }

    // 站在现在的位置点完这一面，人就会被关进封死的那一片：出口格的这一面不点，换下一面，最后从外面砌。
    boolean sealedIfPlacedFromHere(PlannedCell cell, BlockPos feet) {
        return cells.contains(cell.pos())
                && LeavesAWayOut.sealedAfterPlacing(services.sealedPocket(), cell.pos(), Set.of(),
                        site.lowestDeclaredY(), feet, LeavesAWayOut.MAX_DROP);
    }

    /** 出口格从外面砌不到（要贴的那一面朝里）：不硬砌也不为它垫，记下等下次从里面垫高再砌。 */
    void giveUp(BlockPos pos) {
        site.giveUp(pos, Problem.Kind.UNREACHABLE, "从外面够不着要贴的那一面");
    }
}
