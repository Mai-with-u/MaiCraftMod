// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.sable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.interaction.spi.SubWorldBlockAccess;

/**
 * Sable 子世界通用方块定位与甲板登乘障碍过滤测试：
 * 验证按主世界坐标反查旋转子世界坐垫/方块、按谓词找最近子世界方块，以及船舷/栏杆遮挡的跨步过滤。
 */
class SableSubWorldBlocksTest {

    /** 绕竖直轴旋转 90° 的载具位姿（+x 转向 -z）。 */
    private static final double HALF = Math.sqrt(0.5);
    private static final SableStructures.Pose TURNED = new SableStructures.Pose(new Vec3(100, 70, 100),
            new double[]{0, HALF, 0, HALF}, new Vec3(10000, 64, 10000), new Vec3(1, 1, 1));
    private static final SableStructures.Pose STILL = new SableStructures.Pose(new Vec3(100, 70, 100),
            new double[]{0, 0, 0, 1}, new Vec3(10000, 64, 10000), new Vec3(1, 1, 1));

    @BeforeAll
    static void 引导注册表() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void 按世界坐标反查旋转子世界里的目标方块() {
        Map<BlockPos, BlockState> plot = new HashMap<>();
        BlockPos localFloor = new BlockPos(10002, 64, 10000);
        BlockPos localSeat = new BlockPos(10002, 65, 10000);
        plot.put(localFloor, Blocks.OAK_PLANKS.defaultBlockState());
        plot.put(localSeat, Blocks.OAK_STAIRS.defaultBlockState());
        SableStructures.Structure ship = structure("ship-1", TURNED);

        // 旋转 90° 后地块 (10002, 65, 10000) 中心落在主世界 (100.5, 71.5, 97.5) 附近。
        Vec3 seatWorld = TURNED.toWorld(Vec3.atCenterOf(localSeat));
        BlockPos worldCell = BlockPos.containing(seatWorld);

        Optional<SubWorldBlockAccess.SubWorldBlock> found = SableSubWorldBlocks.matchAtWorld(
                List.of(ship),
                (candidate, local) -> plot.getOrDefault(local, Blocks.AIR.defaultBlockState()),
                worldCell,
                state -> state.is(Blocks.OAK_STAIRS));

        assertTrue(found.isPresent(), "主世界该格虽为空气，应能按旋转位姿命中子世界目标格");
        assertEquals("ship-1", found.get().structureId());
        assertEquals(localSeat, found.get().localCell());
        assertTrue(found.get().state().is(Blocks.OAK_STAIRS));
    }

    @Test
    void 按标签或种类谓词在子世界里找最近坐垫_跳过禁用格与超距格() {
        Map<BlockPos, BlockState> plot = new HashMap<>();
        BlockPos nearSeat = new BlockPos(10000, 65, 10000);
        BlockPos farSeat = new BlockPos(10002, 65, 10000);
        plot.put(nearSeat, Blocks.RED_WOOL.defaultBlockState());
        plot.put(farSeat, Blocks.RED_WOOL.defaultBlockState());
        SableStructures.Structure ship = structure("ship-2", STILL);

        BlockPos playerCenter = new BlockPos(100, 71, 100);
        Optional<SubWorldBlockAccess.SubWorldBlock> nearest = SableSubWorldBlocks.findNearest(
                List.of(ship),
                (candidate, local) -> plot.getOrDefault(local, Blocks.AIR.defaultBlockState()),
                playerCenter,
                8,
                state -> state.is(Blocks.RED_WOOL),
                pos -> false);

        assertTrue(nearest.isPresent());
        assertEquals(nearSeat, nearest.get().localCell(), "应挑世界距离最近的坐垫");

        // 跳过最近的那一格时，应退选第二近的子世界坐垫。
        BlockPos nearWorld = nearest.get().worldCell();
        Optional<SubWorldBlockAccess.SubWorldBlock> second = SableSubWorldBlocks.findNearest(
                List.of(ship),
                (candidate, local) -> plot.getOrDefault(local, Blocks.AIR.defaultBlockState()),
                playerCenter,
                8,
                state -> state.is(Blocks.RED_WOOL),
                nearWorld::equals);
        assertTrue(second.isPresent());
        assertEquals(farSeat, second.get().localCell());

        // 半径过小够不到任何坐垫时返回空。
        Optional<SubWorldBlockAccess.SubWorldBlock> tooFar = SableSubWorldBlocks.findNearest(
                List.of(ship),
                (candidate, local) -> plot.getOrDefault(local, Blocks.AIR.defaultBlockState()),
                new BlockPos(200, 71, 200),
                4,
                state -> state.is(Blocks.RED_WOOL),
                pos -> false);
        assertTrue(tooFar.isEmpty());
    }

    @Test
    void 隔着船舷栏杆的登乘点被过滤_无遮挡船边正常放行() {
        // 甲板格在 (0.5, 65.0, 0.5)，船底板在 y=[64, 65]，船舷栏杆位于 x=[1, 2], y=[65, 66]。
        List<AABB> hullWithRail = List.of(
                new AABB(0, 64, 0, 1, 65, 1),
                new AABB(1, 64, 0, 2, 65, 1),
                new AABB(1, 65, 0, 2, 66, 1));
        Vec3 groundTwoBlocksOut = new Vec3(2.5, 64.0, 0.5);
        Vec3 deckSpot = new Vec3(0.5, 65.0, 0.5);
        assertFalse(DeckMode.clearStep(hullWithRail, groundTwoBlocksOut, deckSpot),
                "地上格与甲板格之间隔着船舷栏杆，不能选作登乘点");

        // 去掉船舷后，从紧贴船边的地上格迈上一格高的开放甲板完全畅通。
        List<AABB> openHull = List.of(new AABB(0, 64, 0, 1, 65, 1));
        Vec3 groundBeside = new Vec3(1.5, 64.0, 0.5);
        assertTrue(DeckMode.clearStep(openHull, groundBeside, deckSpot),
                "无船舷遮挡的开放船边应允许迈上甲板");
    }

    @Test
    void 解析带末尾空段的甲板线索_取整坐标反查旋转坐垫_且点击前等待潜行松开() {
        BlockPos localSeat = new BlockPos(10002, 65, 10000);
        DeckMode.ParsedHint across = DeckMode.parseHint("ACROSS|ship-1|" + localSeat.asLong() + "|");
        assertEquals(DeckMode.Kind.ACROSS, across.kind());
        assertEquals("ship-1", across.structureId());
        assertEquals(localSeat, across.deckLocal());
        assertNull(across.ground(), "ACROSS 末尾空段必须解析为 null 地面格而不触发越界");
        assertThrows(IllegalArgumentException.class, () -> DeckMode.parseHint("ACROSS|ship-1|123"));

        // 旋转后坐垫中心相对取整坐标中心斜向偏移约 1.13 格（超过旧 1.1 容差、落在 1.5 内），仍可反查命中。
        SableStructures.Pose slightTurn = new SableStructures.Pose(new Vec3(100.2, 70, 100.2),
                new double[]{0, HALF, 0, HALF}, new Vec3(10000, 64, 10000), new Vec3(1, 1, 1));
        SableStructures.Structure ship = structure("ship-1", slightTurn);
        Vec3 seatCenter = slightTurn.toWorld(Vec3.atCenterOf(localSeat));
        BlockPos offsetCell = BlockPos.containing(seatCenter).offset(1, 0, 1);
        double centerDist = Vec3.atCenterOf(offsetCell).distanceTo(seatCenter);
        assertTrue(centerDist > 1.1 && centerDist <= SableSubWorldBlocks.WORLD_LOOKUP_TOLERANCE,
                "测试前置距离应在 (1.1, 1.5] 内，实际 " + centerDist);
        Optional<SubWorldBlockAccess.SubWorldBlock> found = SableSubWorldBlocks.matchAtWorld(
                List.of(ship),
                (candidate, local) -> local.equals(localSeat) ? Blocks.RED_WOOL.defaultBlockState()
                        : Blocks.AIR.defaultBlockState(),
                offsetCell,
                state -> state.is(Blocks.RED_WOOL));
        assertTrue(found.isPresent(), "取整后的坐垫世界坐标应能在放宽的容差内命中小幅旋转载具上的坐垫");
        assertEquals(localSeat, found.get().localCell());

        assertTrue(StructureBlockUse.shouldWaitSneakRelease(true, 0));
        assertTrue(StructureBlockUse.shouldWaitSneakRelease(true, StructureBlockUse.SNEAK_RELEASE_WAIT_TICKS - 1));
        assertFalse(StructureBlockUse.shouldWaitSneakRelease(true, StructureBlockUse.SNEAK_RELEASE_WAIT_TICKS));
        assertFalse(StructureBlockUse.shouldWaitSneakRelease(false, 0));
    }

    private static SableStructures.Structure structure(String id, SableStructures.Pose pose) {
        return new SableStructures.Structure(id, "飞艇", new AABB(95, 68, 95, 106, 75, 106), pose, pose,
                new BlockPos(10000, 64, 10000), new BlockPos(10003, 66, 10003), false, new BlockPos(10000, 64, 10000));
    }
}
