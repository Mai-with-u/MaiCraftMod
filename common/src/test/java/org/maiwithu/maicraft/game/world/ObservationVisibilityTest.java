// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.AABB;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * 观察视线裁剪与原版三维布尔求交的等价性与性能校验：覆盖空形、整块立方、局部复合形与超格高形状。
 */
class ObservationVisibilityTest {

    @Test
    void 贴地掉落物悬浮采样在敞开格向上延伸_被半砖压顶时不越过封盖() {
        AABB groundItemBox = new AABB(11.375, 63.0, 10.375, 11.625, 63.25, 10.625);
        // 敞开台阶净空无顶盖时，采样点向上延伸到 63.85，越过 y=64 台阶唇沿可见。
        List<Vec3> openSamples = ObservationVisibility.lowItemHoverSamples(groundItemBox, 63.85);
        assertTrue(!openSamples.isEmpty());
        assertTrue(openSamples.stream().anyMatch(point -> point.y > 63.8 && point.y <= 63.85));

        // 头顶紧贴 63.25 被封盖挡住时，不产生穿出封盖上方的采样点。
        List<Vec3> cappedSamples = ObservationVisibility.lowItemHoverSamples(groundItemBox, 63.26);
        assertTrue(cappedSamples.isEmpty());
    }

    private record ShapePair(String label, VoxelShape visual, VoxelShape occlusion) {}

    @BeforeAll
    static void bootMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static BlockHitResult legacyClip(VoxelShape visual, VoxelShape occlusion,
            Vec3 start, Vec3 end, BlockPos pos) {
        if (visual.isEmpty()) return null;
        VoxelShape joined = visual == occlusion ? visual : Shapes.join(visual, occlusion, BooleanOp.AND);
        return joined.clip(start, end, pos);
    }

    private static VoxelShape machineComposite() {
        VoxelShape base = Shapes.box(0.0, 0.0, 0.0, 1.0, 0.25, 1.0);
        VoxelShape shaft = Shapes.box(0.375, 0.0, 0.375, 0.625, 1.0, 0.625);
        VoxelShape housing = Shapes.box(0.125, 0.375, 0.125, 0.875, 0.875, 0.875);
        VoxelShape nozzle = Shapes.box(0.375, 0.875, 0.0, 0.625, 1.0, 0.5);
        return Shapes.or(base, shaft, housing, nozzle);
    }

    private static VoxelShape machineOcclusion() {
        VoxelShape post = Shapes.box(0.25, 0.0, 0.25, 0.75, 1.0, 0.75);
        VoxelShape band = Shapes.box(0.0, 0.5, 0.25, 1.0, 0.75, 0.75);
        return Shapes.or(post, band);
    }

    @Test
    void 各种组合形状裁剪结果与原版三维布尔求交完全一致() {
        VoxelShape slab = Shapes.box(0.0, 0.0, 0.0, 1.0, 0.5, 1.0);
        VoxelShape post = Shapes.box(0.375, 0.0, 0.375, 0.625, 1.0, 0.625);
        VoxelShape tallFence = Shapes.box(0.375, 0.0, 0.375, 0.625, 1.5, 0.625);
        VoxelShape machineVis = machineComposite();
        VoxelShape machineOcc = machineOcclusion();

        List<ShapePair> pairs = List.of(
                new ShapePair("空视觉", Shapes.empty(), Shapes.block()),
                new ShapePair("空遮挡", Shapes.block(), Shapes.empty()),
                new ShapePair("整块与整块", Shapes.block(), Shapes.block()),
                new ShapePair("整块与复合", Shapes.block(), machineOcc),
                new ShapePair("复合与整块", machineVis, Shapes.block()),
                new ShapePair("相同半砖", slab, slab),
                new ShapePair("柱与半砖局部相交", post, slab),
                new ShapePair("复合机器双非整块", machineVis, machineOcc),
                new ShapePair("超格高栅栏与整块", tallFence, Shapes.block()),
                new ShapePair("超格高栅栏与复合", tallFence, machineOcc));

        BlockPos pos = new BlockPos(10, 64, -5);
        List<Vec3[]> rays = List.of(
                new Vec3[]{new Vec3(7.5, 64.5, -4.5), new Vec3(13.5, 64.5, -4.5)},
                new Vec3[]{new Vec3(8.0, 64.2, -3.0), new Vec3(12.5, 64.2, -6.5)},
                new Vec3[]{new Vec3(9.0, 64.85, -4.5), new Vec3(12.0, 64.85, -4.5)},
                new Vec3[]{new Vec3(10.5, 66.2, -4.5), new Vec3(10.5, 63.0, -4.5)},
                new Vec3[]{new Vec3(9.5, 65.25, -4.5), new Vec3(11.5, 65.25, -4.5)},
                new Vec3[]{new Vec3(9.1, 64.1, -4.1), new Vec3(11.1, 64.9, -4.1)});

        for (ShapePair pair : pairs) {
            for (Vec3[] ray : rays) {
                BlockHitResult expected = legacyClip(pair.visual(), pair.occlusion(), ray[0], ray[1], pos);
                BlockHitResult actual = ObservationVisibility.clipBlockShapes(
                        pair.visual(), pair.occlusion(), ray[0], ray[1], pos);
                String ctx = pair.label() + " start=" + ray[0] + " end=" + ray[1];
                if (expected == null) {
                    assertNull(actual, ctx + " 期望未命中");
                } else {
                    assertNotNull(actual, ctx + " 期望命中");
                    assertEquals(expected.getBlockPos(), actual.getBlockPos(), ctx);
                    assertEquals(expected.getDirection(), actual.getDirection(), ctx);
                    assertEquals(0.0, expected.getLocation().distanceTo(actual.getLocation()), 1.0e-9, ctx);
                }
            }
        }
    }

    @Test
    void 复合机器方块未命中与常规裁剪耗时低于每次布尔求交() {
        VoxelShape machineVis = machineComposite();
        VoxelShape machineOcc = machineOcclusion();
        BlockPos pos = new BlockPos(10, 64, -5);
        Vec3 missStart = new Vec3(8.0, 64.92, -4.05);
        Vec3 missEnd = new Vec3(13.0, 64.92, -4.05);
        Vec3 unitMissStart = new Vec3(8.0, 64.95, -4.5);
        Vec3 unitMissEnd = new Vec3(13.0, 64.95, -4.5);

        int warmup = 1_500;
        for (int i = 0; i < warmup; i++) {
            legacyClip(machineVis, machineOcc, missStart, missEnd, pos);
            ObservationVisibility.clipBlockShapes(machineVis, machineOcc, missStart, missEnd, pos);
            legacyClip(Shapes.block(), machineOcc, unitMissStart, unitMissEnd, pos);
            ObservationVisibility.clipBlockShapes(Shapes.block(), machineOcc, unitMissStart, unitMissEnd, pos);
        }

        int iterations = 6_000;
        long legacyStart = System.nanoTime();
        for (int i = 0; i < iterations; i++) {
            legacyClip(machineVis, machineOcc, missStart, missEnd, pos);
            legacyClip(Shapes.block(), machineOcc, unitMissStart, unitMissEnd, pos);
        }
        long legacyNanos = System.nanoTime() - legacyStart;

        long fastStart = System.nanoTime();
        for (int i = 0; i < iterations; i++) {
            ObservationVisibility.clipBlockShapes(machineVis, machineOcc, missStart, missEnd, pos);
            ObservationVisibility.clipBlockShapes(Shapes.block(), machineOcc, unitMissStart, unitMissEnd, pos);
        }
        long fastNanos = System.nanoTime() - fastStart;

        assertTrue(fastNanos < legacyNanos,
                () -> "优化裁剪应明显快于每次 Shapes.join：fastNs=" + fastNanos + ", legacyNs=" + legacyNanos);
    }
}
