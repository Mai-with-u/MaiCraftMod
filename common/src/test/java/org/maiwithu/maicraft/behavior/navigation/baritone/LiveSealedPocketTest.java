// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation.baritone;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Set;

import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;

/**
 * 封死的坑按现场答：墙上留着的门洞走得出，把还没砌的那格当障碍叠上去（extra）就判被困——
 * 施工砌墙留出口时拿它挑出口格，靠的就是这个差别。
 */
class LiveSealedPocketTest {

    /** 平地：63 层及以下是实心。 */
    private static final class Ground implements TrapCheck.Cells {
        final Set<BlockPos> solid = new HashSet<>();

        boolean solidAt(int x, int y, int z) {
            return solid.contains(new BlockPos(x, y, z)) || y <= 63;
        }

        @Override public boolean open(int x, int y, int z) { return !solidAt(x, y, z); }

        @Override public boolean floor(int x, int y, int z) { return solidAt(x, y, z); }

        @Override public boolean water(int x, int y, int z) { return false; }

        @Override public boolean sky(int x, int y, int z) { return y > 63; }

        @Override public boolean loaded(int x, int z) { return true; }
    }

    /** 五乘五的三格高墙，北面正中留一格没砌（门洞）：人在屋里能从门洞走出去。 */
    private static Ground houseWithDoorHole() {
        Ground ground = new Ground();
        for (int y = 64; y <= 66; y++) {
            for (int i = -2; i <= 2; i++) {
                ground.solid.add(new BlockPos(i, y, -2));
                ground.solid.add(new BlockPos(i, y, 2));
                ground.solid.add(new BlockPos(-2, y, i));
                ground.solid.add(new BlockPos(2, y, i));
            }
        }
        // 门洞整列三层都空着，人才钻得出去。
        for (int y = 64; y <= 66; y++) ground.solid.remove(new BlockPos(0, y, -2));
        return ground;
    }

    private static final BlockPos DOOR_HOLE = new BlockPos(0, 64, -2);
    private static final BlockPos INSIDE = new BlockPos(0, 64, 0);

    @Test
    void 门洞走得出_把没砌的那格当障碍就困死了() {
        TrapCheck.Cells cells = houseWithDoorHole();
        assertFalse(LiveSealedPocket.sealed(cells, INSIDE, Set.of(), 3), "门洞空着，人从门洞走出去");
        // 施工传的 extra 是还没砌的蓝图格：门洞那格马上要砌上，当障碍一叠，屋里就是封死的。
        assertTrue(LiveSealedPocket.sealed(cells, INSIDE, Set.of(DOOR_HOLE), 3), "门洞被还没砌的那格堵上，屋里困死");
    }

    @Test
    void 人不知道站在哪时答出得去() {
        assertFalse(LiveSealedPocket.sealed(houseWithDoorHole(), null, Set.of(), 3), "不猜，不为说不清的情况拦砌筑");
    }
}
