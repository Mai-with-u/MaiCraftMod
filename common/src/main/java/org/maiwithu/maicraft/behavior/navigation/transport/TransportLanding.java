// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation.transport;

import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ScaffoldingBlock;
import net.minecraft.world.level.block.ShulkerBoxBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.piston.MovingPistonBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import org.maiwithu.maicraft.behavior.navigation.util.BlockPassability;

/** 检查一个落点：脚下是否有实际支撑、身体会不会撞到方块、是否踩入液体或危险区域。 */
public final class TransportLanding {

    /** 一处可站的落点：脚所在的格与身体应移到的精确点。 */
    public record LandingDestination(BlockPos feet, Vec3 landingPoint) {}
    private static final double EPS = 1.0E-5;
    private TransportLanding() {}
    public record Probe(LandingDestination destination, boolean unloaded, boolean unknown) {}
    private record Cell(BlockPos pos, BlockState state, List<AABB> boxes) {}

    public static Probe inspect(BlockGetter view, Predicate<BlockPos> loaded, BlockPos feet,
                                 double width, double height, LongSet forbidden) {
        // 不合法的身体尺寸或无法读取的碰撞形状都算未知；未加载与确定不可落脚分开报告。
        if (!Double.isFinite(width) || !Double.isFinite(height) || width <= 0 || width > 2 || height <= 0 || height > 4) {
            return new Probe(null, false, true);
        }
        var guarded = new LoadedView(view, loaded);
        try {
            return new Probe(find(guarded, feet, width, height, forbidden), false, false);
        } catch (Unloaded ignored) {
            return new Probe(null, true, false);
        } catch (RuntimeException unknownShape) {
            return new Probe(null, false, true);
        }
    }

    private static LandingDestination find(BlockGetter view, BlockPos feet,
                                                       double width, double height, LongSet forbidden) {
        // 连身体外一格的方块也检查，因为栏杆等碰撞形状可能伸入身体所在的空间。
        double x = feet.getX() + 0.5, z = feet.getZ() + 0.5, half = width / 2;
        List<Cell> cells = new ArrayList<>();
        List<Double> tops = new ArrayList<>();
        for (int bx = (int) Math.floor(x - half) - 1; bx <= Math.floor(x + half) + 1; bx++) {
            for (int bz = (int) Math.floor(z - half) - 1; bz <= Math.floor(z + half) + 1; bz++) {
                for (int by = feet.getY() - 2; by <= feet.getY() + Math.ceil(height) + 1; by++) {
                    BlockPos pos = new BlockPos(bx, by, bz);
                    BlockState state = view.getBlockState(pos);
                    List<AABB> boxes = state.getCollisionShape(view, pos, CollisionContext.empty()).toAabbs()
                            .stream().map(box -> box.move(pos)).toList();
                    cells.add(new Cell(pos, state, boxes));
                    // 节点脚位表示支撑方块上方的格子；目标自身的部分机器形状不能被静默改判为另一处着陆面。
                    if (by >= feet.getY() || unsafe(view, pos, state)) continue;
                    for (AABB box : boxes) {
                        if (box.maxX > x - half + EPS && box.minX < x + half - EPS
                                && box.maxZ > z - half + EPS && box.minZ < z + half - EPS
                                && box.maxY >= feet.getY() - 1 + EPS && box.maxY < feet.getY() + 1) tops.add(box.maxY);
                    }
                }
            }
        }
        tops.sort(Comparator.reverseOrder());
        // 先尝试较高的支撑面，再把真实宽高的身体盒放上去；支撑、头部空间和保护区都通过才返回落点。
        for (double top : tops.stream().distinct().toList()) {
            if (top < view.getMinBuildHeight() || top + height > view.getMaxBuildHeight()
                    || !BlockPassability.playerFeet(view, x, top, z).equals(feet)) continue;
            AABB body = new AABB(x - half + EPS, top + EPS, z - half + EPS,
                    x + half - EPS, top + height - EPS, z + half - EPS);
            AABB contact = new AABB(body.minX, top - EPS, body.minZ, body.maxX, body.maxY, body.maxZ);
            boolean blocked = false;
            for (Cell cell : cells) {
                AABB owner = new AABB(cell.pos());
                if ((body.intersects(owner) && forbidden.contains(cell.pos().asLong()))
                        || (contact.intersects(owner) && unsafe(view, cell.pos(), cell.state()))
                        || cell.boxes().stream().anyMatch(body::intersects)) { blocked = true; break; }
            }
            if (!blocked) return new LandingDestination(feet, new Vec3(x, top, z));
        }
        return null;
    }

    public static boolean unsafe(BlockGetter view, BlockPos pos, BlockState state) {
        // 液体、传送门、尖石、会动或可能变形的支撑等不作为普通干燥静态落点。
        return !state.getFluidState().isEmpty() || BlockPassability.isHazard(view, pos)
                || state.is(Blocks.POWDER_SNOW) || BlockPassability.portalSurface(state) || state.is(Blocks.END_GATEWAY)
                || state.is(Blocks.POINTED_DRIPSTONE) || state.is(Blocks.BIG_DRIPLEAF)
                || (state.is(Blocks.CAMPFIRE) || state.is(Blocks.SOUL_CAMPFIRE)) && state.getValue(BlockStateProperties.LIT)
                || state.getBlock() instanceof MovingPistonBlock || state.getBlock() instanceof ScaffoldingBlock
                || state.getBlock() instanceof ShulkerBoxBlock;
    }

    /** 模组碰撞形状内部也可能读邻居，全部通过此视图，防止它偷偷把未加载位置当已知。 */
    private record LoadedView(BlockGetter delegate, Predicate<BlockPos> loaded) implements BlockGetter {
        private void check(BlockPos pos) {
            if (!loaded.test(pos)) throw new Unloaded();
        }
        public BlockState getBlockState(BlockPos pos) { check(pos); return delegate.getBlockState(pos); }
        public FluidState getFluidState(BlockPos pos) { check(pos); return delegate.getFluidState(pos); }
        public BlockEntity getBlockEntity(BlockPos pos) { check(pos); return delegate.getBlockEntity(pos); }
        public int getHeight() { return delegate.getHeight(); }
        public int getMinBuildHeight() { return delegate.getMinBuildHeight(); }
    }
    private static final class Unloaded extends RuntimeException {
        private Unloaded() { super(null, null, false, false); }
    }
}
