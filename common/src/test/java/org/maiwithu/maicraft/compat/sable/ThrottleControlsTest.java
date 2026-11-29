// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.sable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.AttachFace;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** 油门拉杆的命名、基准原点、单台/多台解析以及附着方块强充能传导范围。 */
class ThrottleControlsTest {

    @BeforeAll
    static void bootMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static SableStructures.Structure ship(BlockPos plotCenter) {
        SableStructures.Pose pose = new SableStructures.Pose(Vec3.ZERO, new double[]{0, 0, 0, 1}, Vec3.ZERO, new Vec3(1, 1, 1));
        return new SableStructures.Structure("ship-1", "", new AABB(0, 0, 0, 5, 5, 5), pose, pose,
                plotCenter.offset(-5, -5, -5), plotCenter.offset(5, 5, 5), true, plotCenter);
    }

    @Test
    void 基准原点优先取排序最前的组装器_否则取地块中心() {
        BlockPos center = new BlockPos(1000, 64, 1000);
        BlockPos a1 = new BlockPos(1002, 64, 1000);
        BlockPos a2 = new BlockPos(999, 65, 1000);
        StructureGeometry.Scan withAssemblers = new StructureGeometry.Scan(true, List.of(), 10, List.of(), List.of(),
                List.of(a1, a2), Map.of(), List.of());
        assertEquals(a2, ThrottleControls.origin(ship(center), withAssemblers));

        StructureGeometry.Scan withoutAssemblers = new StructureGeometry.Scan(true, List.of(), 10, List.of(), List.of(),
                List.of(), Map.of(), List.of());
        assertEquals(center, ThrottleControls.origin(ship(center), withoutAssemblers));
    }

    @Test
    void 识别单台简写与全半角冒号坐标写法() {
        assertTrue(ThrottleControls.addressed("油门"));
        assertTrue(ThrottleControls.addressed("油门拉杆"));
        assertTrue(ThrottleControls.addressed("Throttle"));
        assertTrue(ThrottleControls.addressed("油门:0,1,-2"));
        assertTrue(ThrottleControls.addressed("油门拉杆： 0, 1, -2"));
        assertTrue(ThrottleControls.addressed("throttle:-1,0,3"));
        assertFalse(ThrottleControls.addressed("打字机:W"));
        assertFalse(ThrottleControls.addressed("遥控器:上"));
        assertFalse(ThrottleControls.addressed("signal"));
    }

    @Test
    void 单台简写归一化为规范名_多台简写报错并列全名单() {
        BlockPos origin = new BlockPos(100, 64, 100);
        BlockPos first = origin.offset(0, 1, -2);
        BlockPos second = origin.offset(2, 1, 0);

        ThrottleControls.Resolution single = ThrottleControls.resolve("油门", origin, List.of(first));
        assertTrue(single.matched());
        assertEquals(first, single.pos());
        assertEquals("油门:0,1,-2", single.canonical());

        ThrottleControls.Resolution ambiguous = ThrottleControls.resolve("throttle", origin, List.of(second, first));
        assertFalse(ambiguous.matched());
        assertTrue(ambiguous.problem().contains("油门:0,1,-2") && ambiguous.problem().contains("油门:2,1,0"),
                ambiguous.problem());

        ThrottleControls.Resolution exact = ThrottleControls.resolve("油门拉杆：2, 1, 0", origin, List.of(first, second));
        assertTrue(exact.matched());
        assertEquals(second, exact.pos());
        assertEquals("油门:2,1,0", exact.canonical());

        ThrottleControls.Resolution missing = ThrottleControls.resolve("油门:9,9,9", origin, List.of(first));
        assertFalse(missing.matched());
        assertTrue(missing.problem().contains("油门:0,1,-2"), missing.problem());
    }

    @Test
    void 贴在实心红石导体上的油门拉杆会强充能传导到附着块其余五邻格_玻璃不传导() {
        BlockPos lever = new BlockPos(0, 1, 0);
        BlockPos below = lever.below();
        BlockState floorLever = Blocks.LEVER.defaultBlockState()
                .setValue(BlockStateProperties.ATTACH_FACE, AttachFace.FLOOR)
                .setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.NORTH);
        assertEquals(Direction.DOWN, ThrottleControls.attachedDirection(floorLever));

        List<BlockPos> viaStone = ThrottleControls.poweredCells(lever, floorLever,
                pos -> pos.equals(below) ? Blocks.STONE.defaultBlockState() : Blocks.AIR.defaultBlockState());
        assertTrue(viaStone.contains(below.below()), "实心石头正下方邻格应被强充能传导到");
        assertTrue(viaStone.contains(below.east()), "实心石头东侧邻格应被强充能传导到");
        assertFalse(viaStone.contains(lever), "不包含油门拉杆自身格");

        List<BlockPos> viaGlass = ThrottleControls.poweredCells(lever, floorLever,
                pos -> pos.equals(below) ? Blocks.GLASS.defaultBlockState() : Blocks.AIR.defaultBlockState());
        assertEquals(6, viaGlass.size(), "附着在玻璃上只驱动自身六邻格，不向玻璃其余五邻格传导");
        assertFalse(viaGlass.contains(below.below()));
    }
}
