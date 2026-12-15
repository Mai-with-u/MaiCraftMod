// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.world;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.client.renderer.ItemBlockRenderTypes;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.HalfTransparentBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * 视线遮挡判断的求值器：一条射线（或一组采样射线）当刻现算"看不看得见"，不记结论。
 * 实体与方块两张看得见结论表的求值都走这里，同包内可见——表外的调用方一律走两张表的
 * 立即求值或缓存读入口。
 */
final class ObservationVisibility {
    private ObservationVisibility() {}

    public static boolean block(Player player, BlockPos at) {
        return player != null && blockFrom(player, player.getEyePosition(), at);
    }

    /**
     * 从世界里另一点（第三人称时的镜头）看这一格看不看得见：和从眼睛看同一份视线判断，只把起点换掉。
     * 拍画面时按镜头标编号用；第一人称时镜头就是眼睛，结果和 {@link #block} 一样。
     */
    public static boolean blockFrom(Player player, Vec3 origin, BlockPos at) {
        if (player == null || origin == null || at == null) return false;
        Level level = player.level();
        if (!level.isLoaded(at)) return false;
        CollisionContext collisionContext = CollisionContext.of(player);
        // 小箱子、台阶和栅栏按各段实际外形取观察点，不能把组合外形中间的空气当成目标表面。
        var shape = level.getBlockState(at).getShape(level, at);
        if (shape.isEmpty()) return box(level, collisionContext, origin, new AABB(at), at);
        for (AABB part : shape.toAabbs()) if (box(level, collisionContext, origin, part.move(at), at)) return true;
        return false;
    }

    private static boolean box(Level level, CollisionContext collisionContext, Vec3 origin, AABB box,
            BlockPos targetBlock) {
        Vec3 center = box.getCenter();
        if (ray(level, collisionContext, origin, center, targetBlock)) return true;
        // 先测朝向观察起点的 3 个近面、再测背面 3 个远面：采样点完全不变，但可见目标能在更少射线下提前命中返回。
        double hx = Math.max(0, box.getXsize() / 2 - .001);
        double hy = Math.max(0, box.getYsize() / 2 - .001);
        double hz = Math.max(0, box.getZsize() / 2 - .001);
        double nearDx = origin.x < center.x ? -hx : hx;
        double nearDy = origin.y < center.y ? -hy : hy;
        double nearDz = origin.z < center.z ? -hz : hz;
        if (ray(level, collisionContext, origin, center.add(nearDx, 0, 0), targetBlock)
                || ray(level, collisionContext, origin, center.add(0, nearDy, 0), targetBlock)
                || ray(level, collisionContext, origin, center.add(0, 0, nearDz), targetBlock)
                || ray(level, collisionContext, origin, center.add(-nearDx, 0, 0), targetBlock)
                || ray(level, collisionContext, origin, center.add(0, -nearDy, 0), targetBlock)
                || ray(level, collisionContext, origin, center.add(0, 0, -nearDz), targetBlock)) {
            return true;
        }
        // 中心线被柱子或台阶挡住时继续检查内缩边角，让从空隙露出的方块与实体仍能被发现。
        double ix = Math.min(.001, box.getXsize() / 4);
        double iy = Math.min(.001, box.getYsize() / 4);
        double iz = Math.min(.001, box.getZsize() / 4);
        double minX = box.minX + ix, maxX = box.maxX - ix;
        double minY = box.minY + iy, maxY = box.maxY - iy;
        double minZ = box.minZ + iz, maxZ = box.maxZ - iz;
        for (int xi = 0; xi < 2; xi++) {
            double x = xi == 0 ? minX : maxX;
            for (int yi = 0; yi < 2; yi++) {
                double y = yi == 0 ? minY : maxY;
                for (int zi = 0; zi < 2; zi++) {
                    double z = zi == 0 ? minZ : maxZ;
                    if (ray(level, collisionContext, origin, new Vec3(x, y, z), targetBlock)) return true;
                }
            }
        }
        return false;
    }

    /** 地面掉落物在所在格内悬浮旋转显示的最高采样高度偏移（不出本格 1 格净空，避开低 1 格台阶唇沿遮挡）。 */
    static final double ITEM_HOVER_SAMPLE_HEIGHT = 0.85;

    public static boolean entity(Player player, Entity target) {
        return player != null && entityFrom(player, player.getEyePosition(), target);
    }

    /**
     * 从指定起点（眼睛或第三人称镜头）判断实体是否可见：
     * 生物头部或身体边缘露出即可观察；贴地 {@code 0.25} 高的 {@link ItemEntity} 在游戏里悬浮显示在本格下半至上半空间，
     * 额外对所在格未被顶盖封死的上部悬浮区采样，避免隔 1 格台阶唇沿把脚边掉落物全部误判为遮挡。
     */
    public static boolean entityFrom(Player player, Vec3 origin, Entity target) {
        if (player == null || origin == null || target == null || target.isRemoved()) return false;
        Level level = player.level();
        CollisionContext collisionContext = CollisionContext.of(player);
        AABB box = target.getBoundingBox();
        if (ray(level, collisionContext, origin, target.getEyePosition(), null)
                || box(level, collisionContext, origin, box, null)) {
            return true;
        }
        if (target instanceof ItemEntity) {
            double ceilingY = unoccludedHoverCeiling(level, collisionContext, box);
            for (Vec3 sample : lowItemHoverSamples(box, ceilingY)) {
                if (ray(level, collisionContext, origin, sample, null)) return true;
            }
        }
        return false;
    }

    /**
     * 计算贴地掉落物在所在格净空内的悬浮采样点（纯函数）：
     * 只在盒顶到无遮挡净空顶 {@code clearCeilingY} 之间取中段与上段采样点，头顶被半砖压住时不越过顶盖。
     */
    public static List<Vec3> lowItemHoverSamples(AABB box, double clearCeilingY) {
        if (clearCeilingY <= box.maxY + 0.05) return List.of();
        Vec3 center = box.getCenter();
        double midY = (box.maxY + clearCeilingY) * 0.5;
        double dx = Math.max(0, box.getXsize() * 0.5 - 0.001);
        double dz = Math.max(0, box.getZsize() * 0.5 - 0.001);
        List<Vec3> points = new ArrayList<>(6);
        points.add(new Vec3(center.x, clearCeilingY, center.z));
        points.add(new Vec3(center.x, midY, center.z));
        points.add(new Vec3(center.x - dx, clearCeilingY, center.z));
        points.add(new Vec3(center.x + dx, clearCeilingY, center.z));
        points.add(new Vec3(center.x, clearCeilingY, center.z - dz));
        points.add(new Vec3(center.x, clearCeilingY, center.z + dz));
        return points;
    }

    // 探测掉落物盒顶往本格上部延伸时有没有被上半砖、活板门等遮挡体封盖，截断在封盖底面之下防止穿顶透视。
    private static double unoccludedHoverCeiling(Level level, CollisionContext collisionContext, AABB box) {
        double maxSampleY = box.minY + ITEM_HOVER_SAMPLE_HEIGHT;
        if (maxSampleY <= box.maxY) return box.maxY;
        Vec3 center = box.getCenter();
        Vec3 from = new Vec3(center.x, box.maxY + 0.001, center.z);
        Vec3 to = new Vec3(center.x, maxSampleY, center.z);
        BlockHitResult upHit = clipVisualHit(level, collisionContext, from, to);
        if (upHit.getType() == HitResult.Type.MISS) return maxSampleY;
        return Math.max(box.maxY, upHit.getLocation().y - 0.02);
    }

    public static boolean point(Player player, Vec3 point) {
        return player != null && pointFrom(player, player.getEyePosition(), point);
    }

    /** 从世界里另一点（第三人称时的镜头）看这一点有没有被挡住：同一份视线判断，只把起点换掉。 */
    public static boolean pointFrom(Player player, Vec3 origin, Vec3 point) {
        return player != null && origin != null && point != null
                && ray(player.level(), CollisionContext.of(player), origin, point, null);
    }

    /**
     * 对单格方块的视觉外形与渲染遮挡外形求交并做射线裁决：
     * 空、完全相同、或一方为标准整块立方时直接 O(1) 裁剪，其余情况先分别对两外形做廉价射线早退，
     * 仅在射线确实同时穿过两外形时才做非优化体素交集，避免对沿途所有复合机器块无谓执行三维布尔运算。
     */
    static BlockHitResult clipBlockShapes(VoxelShape visual, VoxelShape occlusion,
            Vec3 start, Vec3 end, BlockPos pos) {
        if (visual.isEmpty() || occlusion.isEmpty()) return null;
        if (visual == occlusion) return visual.clip(start, end, pos);
        if (visual == Shapes.block() && fitsInUnitCube(occlusion)) return occlusion.clip(start, end, pos);
        if (occlusion == Shapes.block() && fitsInUnitCube(visual)) return visual.clip(start, end, pos);
        if (visual.clip(start, end, pos) == null || occlusion.clip(start, end, pos) == null) return null;
        VoxelShape intersected = Shapes.joinUnoptimized(visual, occlusion, BooleanOp.AND);
        return intersected.isEmpty() ? null : intersected.clip(start, end, pos);
    }

    private static boolean fitsInUnitCube(VoxelShape shape) {
        return shape.min(Direction.Axis.X) >= 0.0 && shape.max(Direction.Axis.X) <= 1.0
                && shape.min(Direction.Axis.Y) >= 0.0 && shape.max(Direction.Axis.Y) <= 1.0
                && shape.min(Direction.Axis.Z) >= 0.0 && shape.max(Direction.Axis.Z) <= 1.0;
    }

    private static boolean ray(Level level, CollisionContext collisionContext, Vec3 eye, Vec3 end,
            BlockPos targetBlock) {
        BlockPos endCell = BlockPos.containing(end);
        RayState state = new RayState();
        // 单趟遍历同时核对经过的每一格均已加载与视觉遮挡命中：与旧双趟扫描结果一致，省去重复体素遍历。
        return BlockGetter.traverseBlocks(eye, end, level, (world, pos) -> {
            if (!state.checkLoaded(world, pos)) return Boolean.FALSE;
            if (targetBlock != null && targetBlock.equals(pos)) {
                if (endCell.equals(targetBlock)) return Boolean.TRUE;
                if (!state.hitTarget && clipBlockAt(world, collisionContext, pos, eye, end) != null) {
                    state.hitTarget = true;
                }
                return null;
            }
            if (state.hitTarget) return null;
            return clipBlockAt(world, collisionContext, pos, eye, end) != null ? Boolean.FALSE : null;
        }, world -> Boolean.TRUE);
    }

    private static BlockHitResult clipVisualHit(Level level, CollisionContext collisionContext, Vec3 start, Vec3 end) {
        RayState state = new RayState();
        return BlockGetter.traverseBlocks(start, end, level, (world, pos) -> {
            if (!state.checkLoaded(world, pos)) return null;
            return clipBlockAt(world, collisionContext, pos, start, end);
        }, world -> BlockHitResult.miss(end,
                Direction.getNearest(start.x - end.x, start.y - end.y, start.z - end.z),
                BlockPos.containing(end)));
    }

    private static BlockHitResult clipBlockAt(Level level, CollisionContext collisionContext, BlockPos pos,
            Vec3 start, Vec3 end) {
        BlockState state = level.getBlockState(pos);
        if (state.isAir()) return null;
        VoxelShape visual = state.getVisualShape(level, pos, collisionContext);
        if (visual.isEmpty() || isTransparent(state, level.isClientSide())) return null;
        BlockHitResult hit = clipBlockShapes(visual, state.getOcclusionShape(level, pos), start, end, pos);
        if (hit == null) return null;
        // 与原版 clipWithInteractionOverride 一致：若方块的交互外形命中更近，保留更近的命中位置。
        BlockHitResult interactionHit = state.getInteractionShape(level, pos).clip(start, end, pos);
        if (interactionHit != null
                && interactionHit.getLocation().distanceToSqr(start) < hit.getLocation().distanceToSqr(start)) {
            return interactionHit;
        }
        return hit;
    }

    // 玻璃、冰、黏液与树叶的碰撞体会挡住身体，但透光材质不应挡住观察；客户端侧经惰性内部类识别模组半透明渲染层。
    private static boolean isTransparent(BlockState state, boolean clientSide) {
        return state.getBlock() instanceof HalfTransparentBlock || state.getBlock() instanceof LeavesBlock
                || state.is(BlockTags.LEAVES)
                || (clientSide && ClientOnly.isTranslucent(state));
    }

    /** 单条射线遍历状态：按区块缓存已加载判断，避免同区块内邻格重复查询区块表。 */
    private static final class RayState {
        private boolean chunkChecked;
        private int lastChunkX;
        private int lastChunkZ;
        private boolean hitTarget;

        private boolean checkLoaded(Level level, BlockPos pos) {
            if (level.isOutsideBuildHeight(pos)) return false;
            int chunkX = SectionPos.blockToSectionCoord(pos.getX());
            int chunkZ = SectionPos.blockToSectionCoord(pos.getZ());
            if (!chunkChecked || chunkX != lastChunkX || chunkZ != lastChunkZ) {
                if (!level.isLoaded(pos)) return false;
                lastChunkX = chunkX;
                lastChunkZ = chunkZ;
                chunkChecked = true;
            }
            return true;
        }
    }

    /** 仅客户端侧的渲染层判断隔离类：专用服务端不会加载本类，避免 NoClassDefFoundError。 */
    private static final class ClientOnly {
        private ClientOnly() {}

        private static boolean isTranslucent(BlockState state) {
            return ItemBlockRenderTypes.getChunkRenderType(state) == RenderType.translucent();
        }
    }
}
