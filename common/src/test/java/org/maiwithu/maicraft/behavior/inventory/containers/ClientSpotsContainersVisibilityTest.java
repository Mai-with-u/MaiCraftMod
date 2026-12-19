// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.inventory.containers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;

/**
 * 扫描命中不是亲眼看见：墙后、地下的箱子命中要过视线闸才进候选；
 * 看不见的命中不得占掉同一格的世界记忆，也不能拿墙后的方块核对或删掉记忆。
 */
class ClientSpotsContainersVisibilityTest {

    private static final BlockPos HERE = new BlockPos(0, 64, 0);

    @Test
    void 扫描命中里只留下半径内且看得见的那几格() {
        BlockPos visibleChest = new BlockPos(4, 64, 0);
        BlockPos hiddenChest = new BlockPos(5, 64, 0);
        BlockPos farChest = new BlockPos(80, 64, 0);
        List<BlockPos> hits = List.of(visibleChest, hiddenChest, farChest);

        List<BlockPos> kept = ClientSpotsContainers.visibleHits(hits, HERE, 48,
                hit -> !hit.equals(hiddenChest));

        assertEquals(List.of(visibleChest), kept, "隔墙的命中不算看见，半径外的命中不算候选");
    }

    @Test
    void 所有命中都看不见时不给候选() {
        List<BlockPos> hits = List.of(new BlockPos(1, 63, 0), new BlockPos(2, 63, 0));

        assertTrue(ClientSpotsContainers.visibleHits(hits, HERE, 48, hit -> false).isEmpty());
    }

    @Test
    void 可见性判断只对半径内的命中求值() {
        Set<BlockPos> checked = new HashSet<>();
        BlockPos near = new BlockPos(3, 64, 0);
        BlockPos far = new BlockPos(60, 64, 0);

        ClientSpotsContainers.visibleHits(List.of(near, far), HERE, 48, hit -> {
            checked.add(hit);
            return true;
        });

        assertEquals(Set.of(near), checked, "半径外不浪费视线计算");
    }
}
