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
import net.minecraft.world.level.block.state.properties.BlockStateProperties;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** 舵轮命名解析、朝向正负角符号换算，以及侧向比较器与底/顶传动轴两跳回路追踪。 */
class SteeringWheelControlsTest {

    private static final BlockPos ORIGIN = new BlockPos(100, 64, 100);

    @BeforeAll
    static void bootMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void 舵轮规范名与单台简写和多台报错() {
        BlockPos one = ORIGIN.offset(0, 1, -2);
        BlockPos two = ORIGIN.offset(2, 1, -2);
        assertEquals("舵轮:0,1,-2:左", SteeringWheelControls.name(one, ORIGIN, SteeringWheelControls.Side.LEFT));
        assertEquals("舵轮:0,1,-2:右", SteeringWheelControls.name(one, ORIGIN, SteeringWheelControls.Side.RIGHT));

        assertTrue(SteeringWheelControls.addressed("舵轮:左"));
        assertTrue(SteeringWheelControls.addressed("steering_wheel:right"));
        assertTrue(SteeringWheelControls.addressed("wheel:0,1,-2:left"));
        assertFalse(SteeringWheelControls.addressed("打字机:W"));
        assertFalse(SteeringWheelControls.addressed("油门"));

        SteeringWheelControls.Resolution single = SteeringWheelControls.resolve("舵轮：左", ORIGIN, List.of(one));
        assertTrue(single.matched());
        assertEquals(one, single.pos());
        assertEquals(SteeringWheelControls.Side.LEFT, single.side());
        assertEquals("舵轮:0,1,-2:左", single.canonical());

        SteeringWheelControls.Resolution multiReject = SteeringWheelControls.resolve("舵轮:右", ORIGIN, List.of(two, one));
        assertFalse(multiReject.matched());
        assertTrue(multiReject.problem().contains("舵轮:0,1,-2:左") && multiReject.problem().contains("舵轮:2,1,-2:右"),
                multiReject.problem());

        SteeringWheelControls.Resolution exact = SteeringWheelControls.resolve("wheel: 2, 1, -2 : right", ORIGIN,
                List.of(one, two));
        assertTrue(exact.matched());
        assertEquals(two, exact.pos());
        assertEquals(SteeringWheelControls.Side.RIGHT, exact.side());
        assertEquals("舵轮:2,1,-2:右", exact.canonical());

        SteeringWheelControls.Resolution noSide = SteeringWheelControls.resolve("舵轮", ORIGIN, List.of(one));
        assertFalse(noSide.matched());
        assertTrue(noSide.problem().contains("方向"), noSide.problem());
    }

    @Test
    void 朝向决定右打舵的正负角符号_东与南反转() {
        assertEquals(1, SteeringWheelControls.rightSign(Direction.NORTH));
        assertEquals(1, SteeringWheelControls.rightSign(Direction.WEST));
        assertEquals(-1, SteeringWheelControls.rightSign(Direction.EAST));
        assertEquals(-1, SteeringWheelControls.rightSign(Direction.SOUTH));

        assertEquals(90f, SteeringWheelControls.targetAngleFor(Direction.NORTH, 180, SteeringWheelControls.Side.RIGHT, 0.5), 1e-4f);
        assertEquals(-90f, SteeringWheelControls.targetAngleFor(Direction.NORTH, 180, SteeringWheelControls.Side.LEFT, 0.5), 1e-4f);
        assertEquals(-90f, SteeringWheelControls.targetAngleFor(Direction.EAST, 180, SteeringWheelControls.Side.RIGHT, 0.5), 1e-4f);
        assertEquals(90f, SteeringWheelControls.targetAngleFor(Direction.SOUTH, 180, SteeringWheelControls.Side.LEFT, 0.5), 1e-4f);
    }

    @Test
    void 侧向比较器按左右分流且底面传动轴两跳共用() {
        // 舵轮朝北（NORTH，面向站在北侧的玩家）：
        // 右打舵（Side.RIGHT）触发比较器 FACING=EAST -> 物理格在西侧（NORTH.getCounterClockWise()，面向舵轮时的右手侧）；
        // 左打舵（Side.LEFT）触发比较器 FACING=WEST -> 物理格在东侧（NORTH.getClockWise()，面向舵轮时的左手侧）；
        // 背面（南侧，FACING=NORTH）比较器仅输出握持信号，左右两路均不串读。
        BlockPos wheel = ORIGIN.offset(0, 2, 0);
        BlockPos westComp = wheel.west();
        BlockPos westTx = westComp.west();
        BlockPos rx = ORIGIN.offset(5, 2, 0);
        BlockPos rightWheelMount = rx.north();
        BlockPos eastComp = wheel.east();
        BlockPos leftGearshift = eastComp.east();
        BlockPos backComp = wheel.south();
        BlockPos backBurner = backComp.south();
        BlockPos shaftBelow = wheel.below();
        BlockPos springBelow = shaftBelow.below();

        BlockState wheelState = Blocks.FURNACE.defaultBlockState()
                .setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.NORTH);
        BlockState westCompState = Blocks.COMPARATOR.defaultBlockState()
                .setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.EAST);
        BlockState eastCompState = Blocks.COMPARATOR.defaultBlockState()
                .setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.WEST);
        BlockState backCompState = Blocks.COMPARATOR.defaultBlockState()
                .setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.NORTH);

        Map<BlockPos, BlockState> states = Map.of(
                wheel, wheelState,
                westComp, westCompState,
                eastComp, eastCompState,
                backComp, backCompState);
        Map<BlockPos, String> ids = Map.ofEntries(
                Map.entry(wheel, StructureGeometry.STEERING_WHEEL),
                Map.entry(westComp, SteeringWheelControls.COMPARATOR),
                Map.entry(westTx, VehicleReading.REDSTONE_LINK),
                Map.entry(rx, VehicleReading.REDSTONE_LINK),
                Map.entry(rightWheelMount, "offroad:wheel_mount"),
                Map.entry(eastComp, SteeringWheelControls.COMPARATOR),
                Map.entry(leftGearshift, "simulated:directional_gearshift"),
                Map.entry(backComp, SteeringWheelControls.COMPARATOR),
                Map.entry(backBurner, "aeronautics:adjustable_burner"),
                Map.entry(shaftBelow, "create:shaft"),
                Map.entry(springBelow, "simulated:torsion_spring"));

        SteeringWheelControls.Circuit rightCircuit = SteeringWheelControls.traceCircuit(
                wheel, wheelState, SteeringWheelControls.Side.RIGHT, List.of(rx),
                pos -> states.getOrDefault(pos, Blocks.AIR.defaultBlockState()),
                ids::get,
                (tx, receivers) -> tx.equals(westTx)
                        ? new SimulatedParts.LinkMatch("minecraft:stone", "minecraft:redstone", List.of(rx)) : null);
        assertTrue(rightCircuit.hasComparator());
        assertTrue(rightCircuit.hasShaft());
        assertEquals(1, rightCircuit.receivers());
        assertTrue(rightCircuit.actuators().containsKey(rightWheelMount));
        assertTrue(rightCircuit.actuators().containsKey(springBelow));
        assertFalse(rightCircuit.actuators().containsKey(leftGearshift), "右侧比较器不该串读左侧执行件");
        assertFalse(rightCircuit.actuators().containsKey(backBurner), "右侧比较器不该串读背面握持信号比较器");
        assertEquals("比较器红石；传动轴；minecraft:stone + minecraft:redstone", rightCircuit.staticWiring());

        SteeringWheelControls.Circuit leftCircuit = SteeringWheelControls.traceCircuit(
                wheel, wheelState, SteeringWheelControls.Side.LEFT, List.of(rx),
                pos -> states.getOrDefault(pos, Blocks.AIR.defaultBlockState()),
                ids::get,
                (tx, receivers) -> null);
        assertTrue(leftCircuit.hasComparator());
        assertTrue(leftCircuit.hasShaft());
        assertTrue(leftCircuit.actuators().containsKey(leftGearshift));
        assertTrue(leftCircuit.actuators().containsKey(springBelow));
        assertFalse(leftCircuit.actuators().containsKey(rightWheelMount), "左侧比较器不该串读右侧执行件");
        assertFalse(leftCircuit.actuators().containsKey(backBurner), "左侧比较器不该串读背面握持信号比较器");
    }
}
