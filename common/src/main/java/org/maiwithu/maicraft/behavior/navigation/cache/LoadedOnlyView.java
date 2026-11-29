// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation.cache;

import java.util.Objects;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;

/**
 * 只读当前已加载区块的视图，不为查询强行加载或生成远处区块（双端通用，客户端与服务端均只走 {@code getChunkNow}）。
 * 未加载处返回空气、空流体或没有方块实体，因此需要位置真实存在的调用者还要单独核对加载状态。
 */
public final class LoadedOnlyView implements BlockGetter {

    private static final BlockState AIR = Blocks.AIR.defaultBlockState();

    private final Level level;

    private LoadedOnlyView(Level level) {
        this.level = level;
    }

    /**
     * 包一层只读已加载区块的钳制视图，避免感知与俯视网格查询走到会同步加载区块的 {@code Level#getBlockState}。
     */
    public static BlockGetter of(Level level) {
        Objects.requireNonNull(level, "level");
        return new LoadedOnlyView(level);
    }

    /** (方块坐标)所在 chunk 此刻是否已加载在内存中。 */
    public boolean isLoaded(int x, int z) {
        return chunkAt(x, z) != null;
    }

    private LevelChunk chunkAt(int blockX, int blockZ) {
        return level.getChunkSource().getChunkNow(blockX >> 4, blockZ >> 4);
    }

    @Override
    public BlockState getBlockState(BlockPos pos) {
        if (level.isOutsideBuildHeight(pos)) {
            return AIR;
        }
        LevelChunk chunk = chunkAt(pos.getX(), pos.getZ());
        return chunk == null ? AIR : chunk.getBlockState(pos);
    }

    @Override
    public FluidState getFluidState(BlockPos pos) {
        if (level.isOutsideBuildHeight(pos)) {
            return Fluids.EMPTY.defaultFluidState();
        }
        LevelChunk chunk = chunkAt(pos.getX(), pos.getZ());
        return chunk == null ? Fluids.EMPTY.defaultFluidState() : chunk.getFluidState(pos);
    }

    @Override
    public BlockEntity getBlockEntity(BlockPos pos) {
        LevelChunk chunk = chunkAt(pos.getX(), pos.getZ());
        return chunk == null ? null : chunk.getBlockEntity(pos);
    }

    @Override
    public int getHeight() {
        return level.getHeight();
    }

    @Override
    public int getMinBuildHeight() {
        return level.getMinBuildHeight();
    }
}
