// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.construction;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * 有没有能贴的面的判断：六邻有一个实心方块就有面；没面时下方三层、水平一格内有蓝图格的要等下面的砌好；
 * 下方更远或更偏的蓝图格不算等下面的支撑，开工就记够不着。
 */
class HasPlaceableFaceTest {

    private static BlockState STONE;

    @BeforeAll
    static void bootMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        STONE = Blocks.STONE.defaultBlockState();
    }

    /** 世界替身：一张方块表，没写的格都是空气，可以单格标成没加载。 */
    private static final class WorldStub implements ReadsBlocks {
        final Map<BlockPos, BlockState> cells = new HashMap<>();
        final Set<BlockPos> unloaded = new HashSet<>();

        @Override public boolean loaded(BlockPos pos) { return !unloaded.contains(pos); }

        @Override public BlockState state(BlockPos pos) { return cells.getOrDefault(pos, Blocks.AIR.defaultBlockState()); }
    }

    @Test
    void 下方有实心方块就有面() {
        WorldStub world = new WorldStub();
        world.cells.put(new BlockPos(0, 63, 0), STONE);
        assertTrue(HasPlaceableFace.anyFace(world, new BlockPos(0, 64, 0)), "贴着地面放得下");
    }

    @Test
    void 侧面有实心方块也有面() {
        WorldStub world = new WorldStub();
        world.cells.put(new BlockPos(1, 64, 0), STONE);
        assertTrue(HasPlaceableFace.anyFace(world, new BlockPos(0, 64, 0)), "悬空柱子接在墙侧上，贴着墙放得下");
    }

    @Test
    void 六邻全是空气就没有面() {
        assertFalse(HasPlaceableFace.anyFace(new WorldStub(), new BlockPos(0, 66, 0)), "悬空的二层柱子六面都是空气");
    }

    @Test
    void 没加载的邻格不算面() {
        WorldStub world = new WorldStub();
        world.cells.put(new BlockPos(0, 63, 0), STONE);
        world.unloaded.add(new BlockPos(0, 63, 0));
        assertFalse(HasPlaceableFace.anyFace(world, new BlockPos(0, 64, 0)), "看不到现场不猜");
    }

    @Test
    void 正下方有蓝图的格要等下面的砌好() {
        Set<BlockPos> declared = Set.of(new BlockPos(0, 64, 0), new BlockPos(0, 66, 0));
        assertTrue(HasPlaceableFace.supportBelow(declared, new BlockPos(0, 66, 0)), "先砌一层的顶，柱子就有面了");
    }

    @Test
    void 上方的蓝图格不算等下面的支撑() {
        Set<BlockPos> declared = Set.of(new BlockPos(0, 65, 0), new BlockPos(0, 66, 0));
        assertFalse(HasPlaceableFace.supportBelow(declared, new BlockPos(0, 65, 0)), "等上头的格救不了下面这格");
    }

    @Test
    void 下方三层以外或水平一格以外的蓝图格不算支撑() {
        Set<BlockPos> declared = Set.of(new BlockPos(0, 61, 0), new BlockPos(3, 64, 0), new BlockPos(0, 64, -2));
        assertFalse(HasPlaceableFace.supportBelow(declared, new BlockPos(0, 66, 0)),
                "这些格砌好了也不挨着这一格，等不出面来");
    }
}
