// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation.engine;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 校验格子位域编解码、门姿态规则与离线区块快照读写边界。 */
class NavWorldSnapshotTest {

    @Test
    void 位域编码与解包完整保留类别顶高标志与挖掘档位() {
        int flags = NavCell.FLAG_CAN_WALK_ON
                | NavCell.FLAG_BREAKABLE
                | NavCell.FLAG_NATURAL_BREAK
                | NavCell.FLAG_CAN_HARVEST
                | NavCell.FLAG_PROTECTED;
        int cell = NavCell.pack(NavCell.LOW_STEP, 8, flags, 5);

        assertEquals(NavCell.LOW_STEP, NavCell.kind(cell));
        assertEquals(8, NavCell.topSixteenths(cell));
        assertEquals(0.5, NavCell.topHeight(cell), 1.0e-6);
        assertEquals(5, NavCell.breakTier(cell));
        assertTrue(NavCell.canWalkOn(cell));
        assertTrue(NavCell.hasFlag(cell, NavCell.FLAG_PROTECTED));
        assertFalse(NavCell.hasFlag(cell, NavCell.FLAG_SACRED));

        int updated = NavCell.withFlags(cell, NavCell.FLAG_SACRED);
        assertTrue(NavCell.hasFlag(updated, NavCell.FLAG_SACRED));
        assertEquals(5, NavCell.breakTier(updated));

        int cleared = NavCell.withoutFlags(updated, NavCell.FLAG_CAN_HARVEST);
        assertFalse(NavCell.hasFlag(cleared, NavCell.FLAG_CAN_HARVEST));
        assertEquals(NavCell.LOW_STEP, NavCell.kind(cleared));
    }

    @Test
    void 门与栅栏门按朝向轴与开闭状态准确判定通行() {
        NavWorldSnapshot snapshot = NavWorldSnapshot.builder(0, 0, 0, 6, 4, 6)
                .fillAir()
                .setDoor(2, 1, 2, true, false)
                .setDoor(4, 1, 2, true, true)
                .setFenceGate(3, 1, 4, false)
                .setFenceGate(4, 1, 4, true)
                .build();

        // 朝向 X 轴的关闭木门：从西侧接近被挡住，从北侧贴门框平行方向可直接通过。
        assertFalse(snapshot.isDoorPassableAsIs(2, 1, 2, 1, 2));
        assertTrue(snapshot.isDoorPassableAsIs(2, 1, 2, 2, 1));
        // 朝向 X 轴的打开木门：从西侧畅通，从北侧反而被打开的门板横挡。
        assertTrue(snapshot.isDoorPassableAsIs(4, 1, 2, 3, 2));
        assertFalse(snapshot.isDoorPassableAsIs(4, 1, 2, 4, 1));
        // 栅栏门只看开关状态。
        assertFalse(snapshot.isDoorPassableAsIs(3, 1, 4, 2, 4));
        assertTrue(snapshot.isDoorPassableAsIs(4, 1, 4, 3, 4));
    }

    @Test
    void 越界查询统一返回未加载且矮平顶站立高度精确换算() {
        NavWorldSnapshot snapshot = NavWorldSnapshot.builder(0, 0, 0, 4, 4, 4)
                .fillAir()
                .fillFloor(0)
                .setLowStep(1, 1, 1, 8)
                .setLowStep(2, 1, 1, 9)
                .build();

        assertEquals(NavCell.UNLOADED, snapshot.cell(-1, 1, 1));
        assertEquals(NavCell.UNLOADED, snapshot.cell(5, 1, 1));
        assertFalse(snapshot.isLoaded(0, 5, 0));
        assertTrue(snapshot.isLoaded(0, 1, 0));

        // 整格地面脚位 y=1 的站立高度为 1.0；下半砖 (top=8/16) 上脚位 y=2 的站立高度为 1.5；床 (9/16) 为 1.5625。
        assertEquals(1.0, snapshot.standingSurfaceY(0, 1, 0), 1.0e-6);
        assertEquals(1.5, snapshot.standingSurfaceY(1, 2, 1), 1.0e-6);
        assertEquals(1.5625, snapshot.standingSurfaceY(2, 2, 1), 1.0e-6);
    }

    @Test
    void 树叶与耕地格编码保留独立类别顶高与站立挖掘标志() {
        NavWorldSnapshot snapshot = NavWorldSnapshot.builder(0, 0, 0, 4, 4, 4)
                .fillAir()
                .setLeaves(1, 1, 1)
                .setFarmland(2, 1, 1)
                .build();

        int leaves = snapshot.cell(1, 1, 1);
        assertEquals(NavCell.LEAVES, NavCell.kind(leaves));
        assertTrue(NavCell.isLeaves(leaves));
        assertFalse(NavCell.isFarmland(leaves));
        assertTrue(NavCell.canWalkOn(leaves));
        assertTrue(NavCell.hasFlag(leaves, NavCell.FLAG_BREAKABLE));
        assertTrue(NavCell.hasFlag(leaves, NavCell.FLAG_NATURAL_BREAK));
        assertEquals(NavCell.FULL_TOP_SIXTEENTHS, NavCell.topSixteenths(leaves));

        int farmland = snapshot.cell(2, 1, 1);
        assertEquals(NavCell.FARMLAND, NavCell.kind(farmland));
        assertTrue(NavCell.isFarmland(farmland));
        assertFalse(NavCell.isLeaves(farmland));
        assertTrue(NavCell.canWalkOn(farmland));
        assertEquals(15, NavCell.topSixteenths(farmland));
        assertEquals(1.9375, snapshot.standingSurfaceY(2, 2, 1), 1.0e-6);
    }
}
