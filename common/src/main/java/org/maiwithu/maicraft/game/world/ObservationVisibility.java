// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.world;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.world.entity.player.Player;
import net.minecraft.client.renderer.ItemBlockRenderTypes;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.HalfTransparentBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/** 探索只接受从角色眼睛能直接看见的现场目标；墙、关门和未加载地形都不能被当作透明。 */
public final class ObservationVisibility {
    private ObservationVisibility() {}

    public static boolean block(Player player, BlockPos at) {
        return player != null && blockFrom(player, player.getEyePosition(), at);
    }

    /**
     * 从世界里另一点（第三人称时的镜头）看这一格看不看得见：和从眼睛看同一份视线判断，只把起点换掉。
     * 拍画面时按镜头标编号用；第一人称时镜头就是眼睛，结果和 {@link #block} 一样。
     */
    public static boolean blockFrom(Player player, Vec3 origin, BlockPos at) {
        if (player == null || origin == null || at == null || !player.level().isLoaded(at)) return false;
        // 小箱子、台阶和栅栏按各段实际外形取观察点，不能把组合外形中间的空气当成目标表面。
        var shape = player.level().getBlockState(at).getShape(player.level(), at);
        if (shape.isEmpty()) return box(player, origin, new AABB(at), at);
        for (AABB part : shape.toAabbs()) if (box(player, origin, part.move(at), at)) return true;
        return false;
    }

    private static boolean box(Player player, Vec3 origin, AABB box, BlockPos targetBlock) {
        Vec3 center = box.getCenter();
        if (ray(player, origin, center, targetBlock)) return true;
        for (Direction face : Direction.values()) {
            Vec3 point = center.add(face.getStepX() * Math.max(0, box.getXsize() / 2 - .001),
                    face.getStepY() * Math.max(0, box.getYsize() / 2 - .001),
                    face.getStepZ() * Math.max(0, box.getZsize() / 2 - .001));
            if (ray(player, origin, point, targetBlock)) return true;
        }
        // 中心线被柱子或台阶挡住时继续检查内缩边角，让从空隙露出的方块与实体仍能被发现。
        AABB inset = box.deflate(Math.min(.001, box.getXsize() / 4),
                Math.min(.001, box.getYsize() / 4), Math.min(.001, box.getZsize() / 4));
        for (double x : new double[]{inset.minX, inset.maxX})
            for (double y : new double[]{inset.minY, inset.maxY})
                for (double z : new double[]{inset.minZ, inset.maxZ})
                    if (ray(player, origin, new Vec3(x, y, z), targetBlock)) return true;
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
        if (pointFrom(player, origin, target.getEyePosition())
                || box(player, origin, target.getBoundingBox(), null)) {
            return true;
        }
        if (target instanceof ItemEntity) {
            double ceilingY = unoccludedHoverCeiling(player, target.getBoundingBox());
            for (Vec3 sample : lowItemHoverSamples(target.getBoundingBox(), ceilingY)) {
                if (ray(player, origin, sample, null)) return true;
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
    private static double unoccludedHoverCeiling(Player player, AABB box) {
        double maxSampleY = box.minY + ITEM_HOVER_SAMPLE_HEIGHT;
        if (maxSampleY <= box.maxY) return box.maxY;
        Vec3 center = box.getCenter();
        Vec3 from = new Vec3(center.x, box.maxY + 0.001, center.z);
        Vec3 to = new Vec3(center.x, maxSampleY, center.z);
        var upHit = clipVisual(player, from, to);
        if (upHit.getType() == HitResult.Type.MISS) return maxSampleY;
        return Math.max(box.maxY, upHit.getLocation().y - 0.02);
    }

    public static boolean point(Player player, Vec3 point) {
        return player != null && pointFrom(player, player.getEyePosition(), point);
    }

    /** 从世界里另一点（第三人称时的镜头）看这一点有没有被挡住：同一份视线判断，只把起点换掉。 */
    public static boolean pointFrom(Player player, Vec3 origin, Vec3 point) {
        return player != null && origin != null && point != null && ray(player, origin, point, null);
    }

    private static boolean ray(Player player, Vec3 eye, Vec3 end, BlockPos targetBlock) {
        // 原生射线穿过的每一格都须已加载；不能越过未知区块看到另一侧目标。
        boolean loaded = BlockGetter.traverseBlocks(eye, end, player.level(),
                (level, cell) -> level.isLoaded(cell) ? null : Boolean.FALSE, level -> Boolean.TRUE);
        if (!loaded) return false;
        // 看见目标与准星点中目标是两件事：观察使用原生视觉外形，挖掘/交互仍由各自的原生命中射线裁决。
        var hit = clipVisual(player, eye, end);
        return hit.getType() == HitResult.Type.MISS
                || targetBlock != null && targetBlock.equals(hit.getBlockPos());
    }

    private static BlockHitResult clipVisual(Player player, Vec3 start, Vec3 end) {
        return player.level().clip(new ClipContext(start, end,
                ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, player) {
            @Override public VoxelShape getBlockShape(BlockState state, BlockGetter level, BlockPos pos) {
                VoxelShape visual = super.getBlockShape(state, level, pos);
                if (visual.isEmpty()) return visual;
                // 玻璃、冰、黏液与树叶的碰撞体会挡住身体，但透光材质不应挡住观察；客户端侧经惰性内部类识别模组半透明渲染层。
                if (state.getBlock() instanceof HalfTransparentBlock || state.getBlock() instanceof LeavesBlock
                        || state.is(BlockTags.LEAVES)
                        || (player.level().isClientSide() && ClientOnly.isTranslucent(state))) {
                    return Shapes.empty();
                }
                // 栅栏横杆的视觉轮廓仍可能包住下方空隙；再与原生渲染遮挡外形相交，排除为碰撞/选取扩大的体积。
                VoxelShape occlusion = state.getOcclusionShape(level, pos);
                return visual == occlusion ? visual : Shapes.join(visual, occlusion, BooleanOp.AND);
            }
        });
    }

    /** 仅客户端侧的渲染层判定隔离类：专用服务端不会加载本类，避免 NoClassDefFoundError。 */
    private static final class ClientOnly {
        private ClientOnly() {}

        private static boolean isTranslucent(BlockState state) {
            return ItemBlockRenderTypes.getChunkRenderType(state) == RenderType.translucent();
        }
    }
}
