// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.sable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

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
import org.maiwithu.maicraft.ability.vehicle.spi.VehicleReader;

/** 载具控制回路读取：油门拉杆直连、经实心附着块传导、经无线红石链路两跳，以及静态接线与驾驶座判定。 */
class VehicleReadingTest {

    private static final BlockPos ORIGIN = new BlockPos(1000, 64, 1000);

    @BeforeAll
    static void bootMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static SableStructures.Structure ship() {
        SableStructures.Pose pose = new SableStructures.Pose(new Vec3(10, 64, 10), new double[]{0, 0, 0, 1},
                Vec3.atCenterOf(ORIGIN), new Vec3(1, 1, 1));
        return new SableStructures.Structure("ship-1", "测试车", new AABB(8, 63, 8, 13, 68, 13), pose, pose,
                ORIGIN.offset(-2, -2, -2), ORIGIN.offset(4, 4, 4), true, ORIGIN);
    }

    @Test
    void 油门拉杆直连与经实心附着块传导都能认出角色_且只提舵轮不会读() {
        BlockPos lever = ORIGIN.offset(0, 1, -2);
        BlockPos seat = ORIGIN.offset(0, 1, -1);
        BlockPos attachedStone = lever.below();
        BlockPos transmission = attachedStone.below();
        BlockState floorLever = Blocks.LEVER.defaultBlockState()
                .setValue(BlockStateProperties.ATTACH_FACE, AttachFace.FLOOR)
                .setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.NORTH);

        Map<BlockPos, BlockState> states = Map.of(lever, floorLever, attachedStone, Blocks.STONE.defaultBlockState());
        Map<BlockPos, String> ids = Map.of(
                lever, StructureGeometry.THROTTLE_LEVER,
                transmission, "simulated:analog_transmission");
        StructureGeometry.Scan scan = new StructureGeometry.Scan(true, List.of(new AABB(ORIGIN)), 6,
                List.of(seat),
                List.of(new StructureGeometry.Part(lever, StructureGeometry.THROTTLE_LEVER),
                        new StructureGeometry.Part(transmission, "simulated:analog_transmission"),
                        new StructureGeometry.Part(ORIGIN.offset(1, 0, 0), "offroad:wheel_mount")),
                List.of(ORIGIN), Map.of(), List.of());

        VehicleReading.ReadSource source = new VehicleReading.ReadSource(
                pos -> states.getOrDefault(pos, Blocks.AIR.defaultBlockState()),
                ids::get,
                (t, r) -> List.of(),
                t -> false,
                pos -> pos.equals(lever) ? 5 : null,
                (tx, r) -> null,
                null,
                cell -> false,
                cell -> 0.0);

        VehicleReader.View view = VehicleReading.buildView(ship(), scan, source);
        assertEquals("car", view.kind());
        assertEquals(1, view.seats().size());
        assertTrue(view.seats().getFirst().driver(), "座位够得着油门拉杆应标为驾驶座");
        assertEquals(1, view.controls().size());
        VehicleReader.Input input = view.controls().getFirst();
        assertEquals("油门:0,1,-2", input.control());
        assertEquals("直连红石", input.frequency());
        assertEquals("power", input.role());
        assertTrue(input.basis().contains("直连着模拟传动器") && input.basis().contains("当前 5/15 档"), input.basis());
        assertFalse(view.note().contains("油门拉杆还不会"), view.note());
    }

    @Test
    void 油门拉杆经无线红石链路两跳追到执行件_改档位不改frequency() {
        BlockPos lever = ORIGIN.offset(0, 1, 0);
        BlockPos tx = lever.east();
        BlockPos rx = ORIGIN.offset(3, 1, 0);
        BlockPos propeller = rx.north();
        BlockPos steering = ORIGIN.offset(-1, 1, 0);
        Map<BlockPos, String> ids = new HashMap<>();
        ids.put(lever, StructureGeometry.THROTTLE_LEVER);
        ids.put(tx, VehicleReading.REDSTONE_LINK);
        ids.put(rx, VehicleReading.REDSTONE_LINK);
        ids.put(propeller, "aeronautics:propeller_bearing");

        StructureGeometry.Scan scan = new StructureGeometry.Scan(true, List.of(new AABB(ORIGIN)), 10,
                List.of(ORIGIN.offset(0, 1, 1)),
                List.of(new StructureGeometry.Part(lever, StructureGeometry.THROTTLE_LEVER),
                        new StructureGeometry.Part(tx, VehicleReading.REDSTONE_LINK),
                        new StructureGeometry.Part(rx, VehicleReading.REDSTONE_LINK),
                        new StructureGeometry.Part(propeller, "aeronautics:propeller_bearing"),
                        new StructureGeometry.Part(steering, StructureGeometry.STEERING_WHEEL)),
                List.of(ORIGIN), Map.of(), List.of());

        AtomicInteger currentSignal = new AtomicInteger(0);
        VehicleReading.ReadSource source = new VehicleReading.ReadSource(
                pos -> Blocks.AIR.defaultBlockState(),
                ids::get,
                (t, r) -> List.of(),
                t -> false,
                pos -> pos.equals(lever) ? currentSignal.get() : null,
                (transmitter, receivers) -> transmitter.equals(tx)
                        ? new SimulatedParts.LinkMatch("minecraft:iron_ingot", "minecraft:redstone", List.of(rx)) : null,
                null,
                cell -> false,
                cell -> 0.0);

        VehicleReader.View atZero = VehicleReading.buildView(ship(), scan, source);
        currentSignal.set(15);
        VehicleReader.View atFull = VehicleReading.buildView(ship(), scan, source);

        VehicleReader.Input zeroInput = atZero.controls().getFirst();
        VehicleReader.Input fullInput = atFull.controls().getFirst();
        assertEquals("minecraft:iron_ingot + minecraft:redstone", zeroInput.frequency());
        assertEquals(zeroInput.frequency(), fullInput.frequency(), "档位变化绝不能改变静态接线 frequency");
        assertEquals(1, zeroInput.receivers());
        assertEquals("power", zeroInput.role());
        assertTrue(zeroInput.basis().contains("当前 0/15 档") && fullInput.basis().contains("当前 15/15 档"));
        assertFalse(atZero.note().contains("舵轮还不会"), atZero.note());
        assertTrue(atZero.controls().stream().anyMatch(item -> item.control().equals("舵轮:-1,1,0:左")));
        assertTrue(atZero.controls().stream().anyMatch(item -> item.control().equals("舵轮:-1,1,0:右")));
    }

    @Test
    void 舵轮两跳回路拆左右两路_自驱握持不误判成他驱() {
        BlockPos wheel = ORIGIN.offset(0, 1, -1);
        BlockPos seat = ORIGIN.offset(0, 1, 0);
        BlockPos shaft = wheel.below();
        BlockPos wheelMount = shaft.below();
        BlockState wheelState = Blocks.FURNACE.defaultBlockState()
                .setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.NORTH);
        Map<BlockPos, BlockState> states = Map.of(wheel, wheelState);
        Map<BlockPos, String> ids = Map.of(
                wheel, StructureGeometry.STEERING_WHEEL,
                shaft, "create:shaft",
                wheelMount, "offroad:wheel_mount");
        StructureGeometry.Scan scan = new StructureGeometry.Scan(true, List.of(new AABB(ORIGIN)), 6,
                List.of(seat),
                List.of(new StructureGeometry.Part(wheel, StructureGeometry.STEERING_WHEEL),
                        new StructureGeometry.Part(wheelMount, "offroad:wheel_mount")),
                List.of(ORIGIN), Map.of(), List.of());

        SimulatedParts.WheelState heldState = new SimulatedParts.WheelState(45f, 45f, 180, true, Direction.NORTH, true);
        // 本机自己正在握持舵轮（即使没坐驾驶座），driving 必须报 self，绝不能误判成 other。
        VehicleReading.ReadSource selfHeld = new VehicleReading.ReadSource(
                pos -> states.getOrDefault(pos, Blocks.AIR.defaultBlockState()),
                ids::get, (t, r) -> List.of(), t -> false, pos -> null, (tx, r) -> null,
                null, cell -> false, cell -> 0.0,
                pos -> pos.equals(wheel) ? heldState : null,
                pos -> pos.equals(wheel));
        VehicleReader.View selfView = VehicleReading.buildView(ship(), scan, selfHeld);
        assertEquals("car", selfView.kind());
        assertTrue(selfView.seats().getFirst().driver(), "座位够得着舵轮应标为驾驶座");
        assertEquals("self", selfView.state().driving());
        assertEquals(2, selfView.controls().size());
        VehicleReader.Input left = selfView.controls().get(0);
        VehicleReader.Input right = selfView.controls().get(1);
        assertEquals("舵轮:0,1,-1:左", left.control());
        assertEquals("steer_left", left.role());
        assertEquals("传动轴", left.frequency());
        assertTrue(left.basis().contains("负角") && left.basis().contains("当前 45° / 上限 ±180°"), left.basis());
        assertEquals("舵轮:0,1,-1:右", right.control());
        assertEquals("steer_right", right.role());

        // 别人握持舵轮且本机没坐驾驶座时，才判为 other。
        VehicleReading.ReadSource otherHeld = new VehicleReading.ReadSource(
                pos -> states.getOrDefault(pos, Blocks.AIR.defaultBlockState()),
                ids::get, (t, r) -> List.of(), t -> false, pos -> null, (tx, r) -> null,
                null, cell -> false, cell -> 0.0,
                pos -> pos.equals(wheel) ? heldState : null,
                pos -> false);
        assertEquals("other", VehicleReading.buildView(ship(), scan, otherHeld).state().driving());
    }

    @Test
    void 同一执行件既直连拉杆又紧贴同频收端时按坐标去重不重复计数() {
        BlockPos lever = ORIGIN.offset(0, 1, 0);
        BlockPos actuator = lever.east();
        BlockPos tx = lever.north();
        BlockPos rx = actuator.north();
        Map<BlockPos, String> ids = Map.of(
                lever, StructureGeometry.THROTTLE_LEVER,
                actuator, "aeronautics:propeller_bearing",
                tx, VehicleReading.REDSTONE_LINK,
                rx, VehicleReading.REDSTONE_LINK);
        StructureGeometry.Scan scan = new StructureGeometry.Scan(true, List.of(new AABB(ORIGIN)), 6,
                List.of(ORIGIN.offset(0, 1, 1)),
                List.of(new StructureGeometry.Part(lever, StructureGeometry.THROTTLE_LEVER),
                        new StructureGeometry.Part(actuator, "aeronautics:propeller_bearing"),
                        new StructureGeometry.Part(tx, VehicleReading.REDSTONE_LINK),
                        new StructureGeometry.Part(rx, VehicleReading.REDSTONE_LINK)),
                List.of(ORIGIN), Map.of(), List.of());
        VehicleReading.ReadSource source = new VehicleReading.ReadSource(
                pos -> Blocks.AIR.defaultBlockState(),
                ids::get,
                (t, r) -> List.of(),
                t -> false,
                pos -> pos.equals(lever) ? 3 : null,
                (transmitter, receivers) -> transmitter.equals(tx)
                        ? new SimulatedParts.LinkMatch("minecraft:iron_ingot", "minecraft:redstone", List.of(rx)) : null,
                null,
                cell -> false,
                cell -> 0.0);

        VehicleReader.View view = VehicleReading.buildView(ship(), scan, source);
        VehicleReader.Input input = view.controls().getFirst();
        assertEquals(List.of("aeronautics:propeller_bearing"), input.drives(), "同一格执行件不能重复计成 ×2");
    }

    @Test
    void 讲台遥控器与命中本船的手持遥控器均能识别回路和占用并区分近远驾驶座() {
        BlockPos lectern = ORIGIN.offset(0, 1, -1);
        BlockPos closeSeat = ORIGIN.offset(0, 1, 0);
        BlockPos farSeat = ORIGIN.offset(0, 1, 2);
        BlockPos rxProp = ORIGIN.offset(3, 1, 0);
        BlockPos prop = rxProp.above();
        BlockPos burner = ORIGIN.offset(0, 3, 0);
        Map<BlockPos, String> ids = Map.of(
                lectern, StructureGeometry.LECTERN_CONTROLLER,
                rxProp, VehicleReading.REDSTONE_LINK,
                prop, "aeronautics:propeller_bearing",
                burner, "aeronautics:adjustable_burner");
        StructureGeometry.Scan scan = new StructureGeometry.Scan(true, List.of(new AABB(ORIGIN)), 8,
                List.of(closeSeat, farSeat),
                List.of(new StructureGeometry.Part(lectern, StructureGeometry.LECTERN_CONTROLLER),
                        new StructureGeometry.Part(rxProp, VehicleReading.REDSTONE_LINK),
                        new StructureGeometry.Part(prop, "aeronautics:propeller_bearing"),
                        new StructureGeometry.Part(burner, "aeronautics:adjustable_burner")),
                List.of(ORIGIN), Map.of(), List.of());

        // 讲台被别人占着、本机没坐驾驶座 -> driving="other"；讲台仅近座标为 driver。
        VehicleReading.ReadSource otherUsingLectern = new VehicleReading.ReadSource(
                pos -> Blocks.AIR.defaultBlockState(), ids::get, (t, r) -> List.of(), t -> false, pos -> null,
                (tx, r) -> null, null, cell -> false, cell -> 0.0, pos -> null, pos -> false,
                (pos, r) -> pos.equals(lectern)
                        ? List.of(new SimulatedParts.KeyLink(0, "minecraft:iron_ingot", "minecraft:redstone", List.of(rxProp)))
                        : List.of(),
                pos -> false, pos -> pos.equals(lectern),
                (r, extra) -> List.of(), Set.of());
        VehicleReader.View view = VehicleReading.buildView(ship(), scan, otherUsingLectern);
        assertEquals("airship", view.kind());
        assertEquals("other", view.state().driving());
        assertTrue(view.seats().get(0).driver(), "坐姿眼位 <= 1.65 格的近座应标为驾驶座");
        assertFalse(view.seats().get(1).driver(), "坐姿眼位 > 1.65 格的远座不能标为讲台驾驶座");
        assertEquals(1, view.controls().size());
        assertEquals("讲台:0,1,-1:上", view.controls().getFirst().control());
        assertEquals("power", view.controls().getFirst().role());

        // 纯手持遥控器命中飞控红石代理频率（船上无固定控制件）-> 仍认成飞艇且收录遥控器键。
        StructureGeometry.Scan remoteOnlyScan = new StructureGeometry.Scan(true, List.of(new AABB(ORIGIN)), 5,
                List.of(farSeat),
                List.of(new StructureGeometry.Part(burner, "aeronautics:adjustable_burner")),
                List.of(ORIGIN), Map.of(), List.of());
        String proxyFreq = "minecraft:gold_ingot + minecraft:redstone";
        VehicleReading.ReadSource remoteSource = new VehicleReading.ReadSource(
                pos -> Blocks.AIR.defaultBlockState(), ids::get, (t, r) -> List.of(), t -> false, pos -> null,
                (tx, r) -> null, null, cell -> false, cell -> 0.0, pos -> null, pos -> false,
                (pos, r) -> List.of(), pos -> false, pos -> false,
                (r, extra) -> extra.contains(proxyFreq)
                        ? List.of(new SimulatedParts.KeyLink(4, "minecraft:gold_ingot", "minecraft:redstone", List.of()))
                        : List.of(),
                Set.of(proxyFreq));
        VehicleReader.View remoteView = VehicleReading.buildView(ship(), remoteOnlyScan, remoteSource);
        assertEquals("airship", remoteView.kind());
        assertTrue(remoteView.seats().getFirst().driver(), "随身遥控器命中本船时任一座位可作驾驶座");
        assertEquals(1, remoteView.controls().size());
        assertEquals("遥控器:跳", remoteView.controls().getFirst().control());
        assertTrue(remoteView.controls().getFirst().basis().contains("飞控红石代理"));
    }
}
