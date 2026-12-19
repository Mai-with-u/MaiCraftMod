// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.sable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.ability.vehicle.spi.FlightStabilizers;
import org.maiwithu.maicraft.ability.vehicle.spi.VehicleDriver;
import org.maiwithu.maicraft.behavior.interaction.Interactions;
import org.maiwithu.maicraft.behavior.inventory.hands.GearChanges;
import org.maiwithu.maicraft.behavior.menu.layout.MenuLayouts;
import org.maiwithu.maicraft.behavior.permission.Protection;
import org.maiwithu.maicraft.behavior.spi.PlayerServices;
import org.maiwithu.maicraft.game.interaction.DigToolRule;
import org.maiwithu.maicraft.game.player.BackpackStack;
import org.maiwithu.maicraft.game.player.BackpackView;
import org.maiwithu.maicraft.game.player.GearSlotName;
import org.maiwithu.maicraft.game.serverlink.ServerReads;
import org.maiwithu.maicraft.game.world.BlockScanService;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.task.Action;

/** 驾驶位选择与试测计划：纯油门拉杆可接手、混用时优先选够得着最多控制件的座位、试测支持混测并归一化油门名。 */
class TypewriterDriverTest {

    private static final BlockPos ORIGIN = new BlockPos(500, 64, 500);

    private static SableStructures.Structure ship() {
        SableStructures.Pose pose = new SableStructures.Pose(Vec3.ZERO, new double[]{0, 0, 0, 1}, Vec3.ZERO, new Vec3(1, 1, 1));
        return new SableStructures.Structure("ship-1", "", new AABB(0, 0, 0, 10, 10, 10), pose, pose,
                ORIGIN.offset(-5, -5, -5), ORIGIN.offset(5, 5, 5), true, ORIGIN);
    }

    @Test
    void 只有油门拉杆没有无线红石打字机也能选出驾驶位() {
        BlockPos throttle = ORIGIN.offset(0, 1, -1);
        BlockPos seat = ORIGIN.offset(0, 1, 0);
        StructureGeometry.Scan scan = new StructureGeometry.Scan(true, List.of(), 5, List.of(seat),
                List.of(new StructureGeometry.Part(throttle, StructureGeometry.THROTTLE_LEVER)),
                List.of(ORIGIN), Map.of(), List.of());

        Optional<TypewriterDriver.Station> picked = TypewriterDriver.pickStation(ship(), scan, Vec3.atCenterOf(seat),
                false, List.of(throttle));
        assertTrue(picked.isPresent());
        assertNull(picked.get().typewriter());
        assertEquals(List.of(throttle), picked.get().throttles());
        assertEquals(seat, picked.get().seat());
    }

    @Test
    void 混用时优先选能同时够得着无线红石打字机与油门拉杆的座位() {
        BlockPos typewriter = ORIGIN.offset(0, 1, 0);
        BlockPos throttle = ORIGIN.offset(3, 1, 0);
        BlockPos seatOnlyTypewriter = ORIGIN.offset(-1, 1, 0);
        BlockPos seatBoth = ORIGIN.offset(2, 1, 0);
        StructureGeometry.Scan scan = new StructureGeometry.Scan(true, List.of(), 8,
                List.of(seatOnlyTypewriter, seatBoth),
                List.of(new StructureGeometry.Part(typewriter, StructureGeometry.TYPEWRITER),
                        new StructureGeometry.Part(throttle, StructureGeometry.THROTTLE_LEVER)),
                List.of(ORIGIN), Map.of(), List.of());

        Optional<TypewriterDriver.Station> picked = TypewriterDriver.pickStation(ship(), scan,
                Vec3.atCenterOf(seatOnlyTypewriter), true, List.of(throttle));
        assertTrue(picked.isPresent());
        assertEquals(seatBoth, picked.get().seat(), "两个控制件都够得着的座位应优先于只够得着一个的座位");
    }

    @Test
    void 试测计划支持混测无线红石打字机与油门拉杆并归一化规范名() {
        BlockPos lever = ORIGIN.offset(0, 1, -2);
        List<TypewriterTrial.Planned> planned = TypewriterDriver.planTrial(
                List.of(new VehicleDriver.Press("打字机:W", 20),
                        new VehicleDriver.Press("油门", 15),
                        new VehicleDriver.Press("遥控器:上", 10),
                        new VehicleDriver.Press("拉杆:1,2,3", 10)),
                ORIGIN, List.of(lever));
        assertEquals(4, planned.size());
        assertEquals(TypewriterTrial.Kind.TYPEWRITER, planned.get(0).kind());
        assertEquals('W', planned.get(0).key());
        assertEquals(TypewriterTrial.Kind.THROTTLE, planned.get(1).kind());
        assertEquals(lever, planned.get(1).throttle());
        assertEquals("油门:0,1,-2", planned.get(1).reportedControl());
        assertEquals(TypewriterTrial.Kind.REMOTE, planned.get(2).kind());
        assertEquals(0, planned.get(2).key());
        assertEquals("遥控器:上", planned.get(2).reportedControl());
        assertEquals(TypewriterTrial.Kind.OTHER, planned.get(3).kind());
    }

    @Test
    void 混用多座载具上船选座同时覆盖无线红石打字机与油门拉杆() {
        BlockPos typewriter = ORIGIN.offset(0, 1, 0);
        BlockPos throttle = ORIGIN.offset(4, 1, 0);
        // 座位 A 离无线红石打字机很近但离油门拉杆 5 格（超 3.5）；座位 B 在中间距两者各 2 格。
        BlockPos seatA = ORIGIN.offset(-1, 1, 0);
        BlockPos seatB = ORIGIN.offset(2, 1, 0);
        StructureGeometry.Scan scan = new StructureGeometry.Scan(true, List.of(), 8,
                List.of(seatA, seatB),
                List.of(new StructureGeometry.Part(typewriter, StructureGeometry.TYPEWRITER),
                        new StructureGeometry.Part(throttle, StructureGeometry.THROTTLE_LEVER)),
                List.of(ORIGIN), Map.of(), List.of());

        Optional<TypewriterDriver.Station> boardStation = TypewriterDriver.pickStation(ship(), scan,
                Vec3.atCenterOf(seatA), true, ThrottleControls.sortedThrottles(scan));
        assertTrue(boardStation.isPresent());
        assertEquals(seatB, boardStation.get().seat(), "上船选座应同时覆盖无线红石打字机与油门拉杆");
    }

    @Test
    void 试推复原非零原档后_收尾releaseAll不再把它强行拉回0档_未复原的拉杆正常归零() {
        BlockPos restoredLever = ORIGIN.offset(0, 1, 0);
        BlockPos activeLever = ORIGIN.offset(1, 1, 0);
        TypewriterDriver.Station station = new TypewriterDriver.Station(null, List.of(restoredLever, activeLever),
                ORIGIN, ORIGIN.offset(0, 1, 1));
        TypewriterCockpit cockpit = new TypewriterCockpit(offlineCompat(), offlineServices(), "ship-1", station,
                false, List.of(restoredLever, activeLever));

        List<String> sent = new ArrayList<>();
        // 模拟试推：原档 6 → 推满 15 → 复原回 6；另一根拉杆推到 12 未复原。
        cockpit.setThrottle(restoredLever, 15, (pos, sig) -> sent.add(pos.toShortString() + "=" + sig));
        assertFalse(cockpit.released());
        cockpit.restoreThrottle(restoredLever, 6, (pos, sig) -> sent.add(pos.toShortString() + "=" + sig));
        assertTrue(cockpit.released(), "已复原后应视为已释放");

        cockpit.setThrottle(activeLever, 12, (pos, sig) -> sent.add(pos.toShortString() + "=" + sig));
        assertFalse(cockpit.released());

        sent.clear();
        cockpit.releaseThrottles((pos, sig) -> sent.add(pos.toShortString() + "=" + sig));
        assertTrue(cockpit.released());
        assertEquals(List.of(activeLever.toShortString() + "=0"), sent,
                "只应归零尚未复原的拉杆，已复原到原档 6 的拉杆不得再被覆盖成 0");
    }

    @Test
    void 缺无线红石打字机但操纵表仍指着无线红石打字机键时明确拦下_纯油门操纵表放行() {
        String problem = TypewriterDrive.missingTypewriterProblem(
                Map.of("power", "油门:0,1,-2", "yaw_left", "打字机:A"), false);
        assertNotNull(problem);
        assertTrue(problem.contains("yaw_left") && problem.contains("打字机:A") && problem.contains("没有无线红石打字机"),
                problem);
        assertNull(TypewriterDrive.missingTypewriterProblem(
                Map.of("power", "油门:0,1,-2", "yaw_left", "油门:1,1,-2"), false));
        assertNull(TypewriterDrive.missingTypewriterProblem(
                Map.of("power", "油门:0,1,-2", "yaw_left", "打字机:A"), true));
    }

    @Test
    void 发车前已处非零档位的受控油门拉杆自动拉回0档_原本为0的不重复发包() {
        BlockPos nonZero = ORIGIN.offset(0, 1, 0);
        BlockPos alreadyZero = ORIGIN.offset(1, 1, 0);
        Map<BlockPos, Integer> initial = Map.of(nonZero, 10, alreadyZero, 0);
        Map<BlockPos, Integer> zeroed = new LinkedHashMap<>();
        TypewriterDrive.zeroActiveThrottles(List.of(nonZero, alreadyZero, nonZero), initial::get, zeroed::put);
        assertEquals(Map.of(nonZero, 0), zeroed, "只应把发车前非零的受控拉杆拉回 0 档，且重复坐标不发两次");
    }

    @Test
    void 舵轮独立选座与试测规划及复位跟踪和发车前归零() {
        BlockPos wheel = ORIGIN.offset(0, 1, -1);
        BlockPos seat = ORIGIN.offset(0, 1, 0);
        StructureGeometry.Scan scan = new StructureGeometry.Scan(true, List.of(), 4, List.of(seat),
                List.of(new StructureGeometry.Part(wheel, StructureGeometry.STEERING_WHEEL)),
                List.of(ORIGIN), Map.of(), List.of());

        Optional<TypewriterDriver.Station> picked = TypewriterDriver.pickStation(ship(), scan, Vec3.atCenterOf(seat),
                false, List.of(), List.of(wheel));
        assertTrue(picked.isPresent());
        assertEquals(List.of(wheel), picked.get().wheels());
        assertEquals(seat, picked.get().seat());

        List<TypewriterTrial.Planned> trial = TypewriterDriver.planTrial(
                List.of(new VehicleDriver.Press("舵轮:左", 20), new VehicleDriver.Press("舵轮:0,1,-1:右", 15)),
                ORIGIN, List.of(), List.of(wheel));
        assertEquals(2, trial.size());
        assertEquals(TypewriterTrial.Kind.STEERING_WHEEL, trial.get(0).kind());
        assertEquals(SteeringWheelControls.Side.LEFT, trial.get(0).wheelSide());
        assertEquals("舵轮:0,1,-1:左", trial.get(0).reportedControl());
        assertEquals("舵轮:0,1,-1:右", trial.get(1).reportedControl());

        // 舵轮复位跟踪：驱动中的舵轮在 releaseSteeringWheels 时归零且 shouldStop=true；已复原的不重复覆写。
        // 批量下发时：非零角传 shouldStop=false，归零（0f）传 shouldStop=true 释放握持；releaseAll(null) 清理本机握持集合。
        BlockPos wheel2 = ORIGIN.offset(1, 1, -1);
        SimulatedCompat compat = offlineCompat();
        TypewriterDriver.Station station = new TypewriterDriver.Station(null, List.of(), List.of(wheel, wheel2), ORIGIN, seat);
        TypewriterCockpit cockpit = new TypewriterCockpit(compat, offlineServices(), "ship-1", station,
                false, List.of(), List.of(wheel, wheel2));
        List<String> sent = new ArrayList<>();
        cockpit.applySteeringWheels(Map.of(wheel, 90f), (pos, ang, stop) -> sent.add(pos.toShortString() + "=" + ang + ":" + stop));
        assertEquals(List.of(wheel.toShortString() + "=90.0:false"), sent);
        sent.clear();
        cockpit.applySteeringWheels(Map.of(wheel, 0f), (pos, ang, stop) -> sent.add(pos.toShortString() + "=" + ang + ":" + stop));
        assertEquals(List.of(wheel.toShortString() + "=0.0:true"), sent, "批量下发 0° 必须同时传 shouldStop=true 释放握持");
        assertTrue(cockpit.released());

        cockpit.setSteeringWheel(wheel, 90f, false, (pos, ang, stop) -> sent.add(pos.toShortString() + "=" + ang + ":" + stop));
        cockpit.restoreSteeringWheel(wheel, 0f, (pos, ang, stop) -> sent.add(pos.toShortString() + "=" + ang + ":" + stop));
        assertTrue(cockpit.released());
        cockpit.setSteeringWheel(wheel2, -60f, false, (pos, ang, stop) -> sent.add(pos.toShortString() + "=" + ang + ":" + stop));
        assertFalse(cockpit.released());
        sent.clear();
        cockpit.releaseSteeringWheels((pos, ang, stop) -> sent.add(pos.toShortString() + "=" + ang + ":" + stop));
        assertTrue(cockpit.released());
        assertEquals(List.of(wheel2.toShortString() + "=0.0:true"), sent);

        // 断线兜底 releaseAll(null) 时同步清理 SimulatedCompat.selfHeldWheels。
        compat.steeringWheelSet(null, "ship-1", wheel2, 45f, false);
        assertTrue(compat.steeringWheelHeldBySelf(wheel2));
        cockpit.setSteeringWheel(wheel2, 45f, false, (pos, ang, stop) -> {});
        cockpit.releaseAll(null);
        assertFalse(compat.steeringWheelHeldBySelf(wheel2), "断线兜底 releaseAll(null) 应同步清除本机握持记录");
        assertTrue(cockpit.released());

        // 发车前非零舵轮自动归零释放，已归零未握持的不重发。
        SimulatedParts.WheelState offCenter = new SimulatedParts.WheelState(45f, 45f, 180, false,
                Direction.NORTH, true);
        SimulatedParts.WheelState centered = new SimulatedParts.WheelState(0f, 0f, 180, false,
                Direction.NORTH, true);
        List<String> preZeroed = new ArrayList<>();
        TypewriterDrive.zeroActiveWheels(List.of(wheel, wheel2, wheel),
                pos -> pos.equals(wheel) ? offCenter : centered,
                (pos, ang, stop) -> preZeroed.add(pos.toShortString() + "=" + ang + ":" + stop));
        assertEquals(List.of(wheel.toShortString() + "=0.0:true"), preZeroed);
    }

    @Test
    void 讲台选座只挑1_65格内近座_无近座改站讲台旁且5刻保活与全松开正常() {
        BlockPos lectern = ORIGIN.offset(0, 1, 0);
        BlockPos farSeat = ORIGIN.offset(0, 1, 2);
        BlockPos closeSeat = ORIGIN.offset(0, 1, 1);

        // 只有远座（距讲台约 2.03 格 > 1.65）：宁可不坐远座（seat == null），改站讲台旁。
        StructureGeometry.Scan farOnly = new StructureGeometry.Scan(true, List.of(), 4, List.of(farSeat),
                List.of(new StructureGeometry.Part(lectern, StructureGeometry.LECTERN_CONTROLLER)),
                List.of(ORIGIN), Map.of(), List.of());
        Optional<TypewriterDriver.Station> pickedFar = TypewriterDriver.pickStation(ship(), farOnly,
                Vec3.atCenterOf(farSeat), false, List.of(), List.of(), List.of(lectern), false);
        assertTrue(pickedFar.isPresent());
        assertNull(pickedFar.get().seat(), "超过 1.65 格的远座不能选给讲台遥控器");
        assertEquals(lectern, pickedFar.get().spot(), "无近座时停靠目标应落到讲台旁");

        // 有近座（距讲台约 1.06 格 <= 1.65）：准确选中近座。
        StructureGeometry.Scan withClose = new StructureGeometry.Scan(true, List.of(), 5, List.of(farSeat, closeSeat),
                List.of(new StructureGeometry.Part(lectern, StructureGeometry.LECTERN_CONTROLLER)),
                List.of(ORIGIN), Map.of(), List.of());
        Optional<TypewriterDriver.Station> pickedClose = TypewriterDriver.pickStation(ship(), withClose,
                Vec3.atCenterOf(farSeat), false, List.of(), List.of(), List.of(lectern), false);
        assertTrue(pickedClose.isPresent());
        assertEquals(closeSeat, pickedClose.get().seat());

        // pickDeck 站讲台旁优先挑站姿眼位 <= 1.65 格内的甲板格。
        StructureGeometry.Deck closeDeck = new StructureGeometry.Deck(ORIGIN.offset(1, 1, 0), Vec3.atCenterOf(ORIGIN.offset(1, 1, 0)));
        StructureGeometry.Deck farDeck = new StructureGeometry.Deck(ORIGIN.offset(2, 1, 0), Vec3.atCenterOf(ORIGIN.offset(2, 1, 0)));
        assertEquals(closeDeck, TypewriterDriver.pickDeck(List.of(farDeck, closeDeck), lectern,
                Vec3.atCenterOf(lectern), true).orElseThrow());

        // 试测计划支持讲台简写、带坐标讲台与手持遥控器归一化。
        List<TypewriterTrial.Planned> trial = TypewriterDriver.planTrial(
                List.of(new VehicleDriver.Press("讲台:前", 20), new VehicleDriver.Press("遥控器:jump", 15)),
                ORIGIN, List.of(), List.of(), List.of(lectern));
        assertEquals(2, trial.size());
        assertEquals(TypewriterTrial.Kind.LECTERN, trial.get(0).kind());
        assertEquals(0, trial.get(0).key());
        assertEquals("讲台:0,1,0:上", trial.get(0).reportedControl());
        assertEquals(TypewriterTrial.Kind.REMOTE, trial.get(1).kind());
        assertEquals(4, trial.get(1).key());
        assertEquals("遥控器:跳", trial.get(1).reportedControl());

        // 5 刻保活与全松开兜底：首刻 press=true、第 4 刻不重发、第 5 刻重发 press=true、收尾全部 press=false。
        TypewriterCockpit cockpit = new TypewriterCockpit(offlineCompat(), offlineServices(), "ship-1",
                pickedClose.get(), false, List.of(), List.of(), lectern, true);
        List<String> events = new ArrayList<>();
        ControllerOutputs.Frame frame = new ControllerOutputs.Frame(Map.of(lectern, Set.of(0)), Set.of(4));
        cockpit.applyControllers(10, frame,
                (pos, btns, press) -> events.add("L:" + btns + ":" + press),
                (btns, press) -> events.add("R:" + btns + ":" + press));
        assertEquals(List.of("L:[0]:true", "R:[4]:true"), events);
        assertFalse(cockpit.released());

        events.clear();
        cockpit.applyControllers(14, frame,
                (pos, btns, press) -> events.add("L:" + btns + ":" + press),
                (btns, press) -> events.add("R:" + btns + ":" + press));
        assertTrue(events.isEmpty(), "不足 5 刻不应重复发保活包");

        cockpit.applyControllers(15, frame,
                (pos, btns, press) -> events.add("L:" + btns + ":" + press),
                (btns, press) -> events.add("R:" + btns + ":" + press));
        assertEquals(List.of("L:[0]:true", "R:[4]:true"), events, "满 5 刻必须重发 press=true 保活");

        events.clear();
        cockpit.releaseControllers(
                (pos, btns, press) -> events.add("L:" + btns + ":" + press),
                (btns, press) -> events.add("R:" + btns + ":" + press));
        assertEquals(List.of("L:[0]:false", "R:[4]:false"), events, "退出时必须全发 press=false");
        assertTrue(cockpit.released());
    }

    @Test
    void 四刻交替PWM下持续按键仍定期刷新保活_不会30刻超时断动力() {
        BlockPos lectern = ORIGIN.offset(0, 1, 0);
        TypewriterDriver.Station station = new TypewriterDriver.Station(null, List.of(), List.of(),
                List.of(lectern), ORIGIN, ORIGIN.offset(0, 1, 1), List.of());
        TypewriterCockpit cockpit = new TypewriterCockpit(offlineCompat(), offlineServices(), "ship-1",
                station, false, List.of(), List.of(), lectern, true);
        long[] lastLectern0 = { -1 };
        long[] lastRemote0 = { -1 };
        long[] maxLecternGap = { 0 };
        long[] maxRemoteGap = { 0 };
        for (long tick = 0; tick <= 40; tick++) {
            // 按钮 0 持续按住，每 4 刻交替加入/松开按钮 1 与按钮 2，模拟 ControllerOutputs 4 刻 PWM。
            int phase = (int) ((tick / 4) % 2);
            Set<Integer> buttons = phase == 0 ? Set.of(0, 1) : Set.of(0, 2);
            ControllerOutputs.Frame frame = new ControllerOutputs.Frame(Map.of(lectern, buttons), buttons);
            long now = tick;
            cockpit.applyControllers(now, frame,
                    (pos, sent, press) -> {
                        if (press && sent.contains(0)) {
                            if (lastLectern0[0] >= 0) maxLecternGap[0] = Math.max(maxLecternGap[0], now - lastLectern0[0]);
                            lastLectern0[0] = now;
                        }
                    },
                    (sent, press) -> {
                        if (press && sent.contains(0)) {
                            if (lastRemote0[0] >= 0) maxRemoteGap[0] = Math.max(maxRemoteGap[0], now - lastRemote0[0]);
                            lastRemote0[0] = now;
                        }
                    });
        }
        assertTrue(lastLectern0[0] >= 36 && maxLecternGap[0] <= ControllerControls.KEEPALIVE_TICKS,
                "讲台持续按键 0 刷新间隔超限：maxGap=" + maxLecternGap[0] + " last=" + lastLectern0[0]);
        assertTrue(lastRemote0[0] >= 36 && maxRemoteGap[0] <= ControllerControls.KEEPALIVE_TICKS,
                "遥控器持续按键 0 刷新间隔超限：maxGap=" + maxRemoteGap[0] + " last=" + lastRemote0[0]);
    }

    @Test
    void 稳定器回退不同控制件时先断开旧讲台并重建驾驶位回到准备阶段() {
        BlockPos typewriter = ORIGIN.offset(0, 1, 0);
        BlockPos lecternA = ORIGIN.offset(0, 1, -1);
        BlockPos lecternB = ORIGIN.offset(4, 1, -1);
        BlockPos seatNearA = ORIGIN.offset(0, 1, 0);
        List<BlockPos> stoppedLecterns = new ArrayList<>();
        SimulatedParts trackingParts = new SimulatedParts() {
            @Override public void pullAssembler(BlockPos at) {}
            @Override public Set<Integer> typewriterKeys(ClientLevel level, String structureId, BlockPos local) { return null; }
            @Override public List<KeyLink> typewriterLinks(ClientLevel level, String structureId, BlockPos local, List<BlockPos> receivers) { return null; }
            @Override public Map<Integer, List<String>> typewriterBindings(ClientLevel level, String structureId, BlockPos local) { return null; }
            @Override public void typewriterBind(ClientLevel level, String structureId, BlockPos local, Map<Integer, List<String>> bindings) {}
            @Override public boolean typewriterUsedBy(ClientLevel level, String structureId, BlockPos local, UUID player) { return false; }
            @Override public void typewriterKey(BlockPos local, int key, boolean press) {}
            @Override public List<AABB> glueBoxes(ClientLevel level, AABB area) { return List.of(); }
            @Override public List<AABB> honeyGlueBoxes(ClientLevel level, AABB area) { return List.of(); }
            @Override public void honeyGlue(BlockPos from, BlockPos to) {}
            @Override public void typewriterDisconnect(ClientLevel level, String structureId, BlockPos local) {}
            @Override public void lecternStop(ClientLevel level, String structureId, BlockPos local, Player player) {
                stoppedLecterns.add(local);
            }
        };
        SableStructures structures = new SableStructures() {
            @Override public List<Structure> near(ClientLevel level, Player viewer, AABB region) { return List.of(); }
            @Override public BlockState block(ClientLevel level, String id, BlockPos local) { return null; }
            @Override public List<AABB> attachedEntities(ClientLevel level, String id) { return List.of(); }
        };
        SimulatedCompat compat = new SimulatedCompat(trackingParts, structures);
        TypewriterDriver.Station station = new TypewriterDriver.Station(typewriter, List.of(), List.of(),
                List.of(lecternA, lecternB), ORIGIN, seatNearA, List.of());
        // 稳定器走讲台 A，常规角色改走无线红石打字机 + 讲台 B + 手持遥控器。
        FlightStabilizers emptyStab = new FlightStabilizers() {
            @Override public Optional<Setup> read(String structureId) { return Optional.empty(); }
            @Override public boolean holdAltitude(String structureId, BlockPos local, double y) { return false; }
            @Override public boolean switchOn(String structureId, BlockPos local) { return false; }
            @Override public boolean setHorizontalSpeed(String structureId, BlockPos local, double speed) { return false; }
        };
        VehicleDriver.Stabilized stabilized = new VehicleDriver.Stabilized(
                emptyStab,
                Map.of("+x", "讲台:0,1,-1:右", "-x", "讲台:0,1,-1:左", "+z", "讲台:0,1,-1:下", "-z", "讲台:0,1,-1:上"),
                List.of(), List.of(), List.of());
        VehicleDriver.DriveRequest req = new VehicleDriver.DriveRequest("ship-1", new Vec3(0, 80, 50), true, 80,
                "airship", "+z",
                Map.of("power", "打字机:W", "lift", "讲台:4,1,-1:跳", "yaw_left", "遥控器:左"),
                Permissions.DEFAULT, stabilized, Set.of());
        TypewriterDrive drive = new TypewriterDrive(compat, offlineServices(), req, station);
        assertFalse(drive.cockpit().usesTypewriter());
        assertEquals(lecternA, drive.cockpit().activeLectern());
        assertFalse(drive.cockpit().usesRemote());

        drive.fallBack(null, "读回不对", 20);
        assertEquals(List.of(lecternA), stoppedLecterns, "回退切换控制件时必须先断开不再使用的旧讲台 A");
        assertTrue(drive.cockpit().usesTypewriter(), "回退后驾驶位应启用无线红石打字机");
        assertEquals(lecternB, drive.cockpit().activeLectern(), "回退后驾驶位应切到常规讲台 B");
        assertTrue(drive.cockpit().usesRemote(), "回退后驾驶位应启用手持遥控器");
        assertTrue(drive.preparing(), "控制件组合变化后必须退回 Step.PREPARE 重新准备");

        // 非阻塞项 1：未完成接管确认途中取消时 disconnect 仍须发一次 lecternStop（不门控 lecternConnected）。
        stoppedLecterns.clear();
        drive.cockpit().disconnect(null);
        assertEquals(List.of(lecternB), stoppedLecterns, "未确认连接时取消也应调用 lecternStop 防服务端残留占用");
    }

    @Test
    void 混装无线红石打字机与讲台相距较远时_按讲台目标选位不被带去无线红石打字机() {
        BlockPos typewriter = ORIGIN.offset(0, 1, 0);
        BlockPos lectern = ORIGIN.offset(5, 1, 0);
        BlockPos seatNearTw = ORIGIN.offset(0, 1, 1);
        StructureGeometry.Scan scan = new StructureGeometry.Scan(true, List.of(), 8,
                List.of(seatNearTw),
                List.of(new StructureGeometry.Part(typewriter, StructureGeometry.TYPEWRITER),
                        new StructureGeometry.Part(lectern, StructureGeometry.LECTERN_CONTROLLER)),
                List.of(ORIGIN), Map.of(), List.of());

        Optional<TypewriterDriver.BoardTarget> target = TypewriterDriver.planBoardTarget(
                ship(), scan, Vec3.atCenterOf(seatNearTw), List.of("讲台:5,1,0:上"), false);
        assertTrue(target.isPresent());
        assertNull(target.get().station().seat(), "离讲台超 1.65 格的无线红石打字机座位不应选给讲台");
        assertEquals(lectern, target.get().standTarget(), "上船站位目标应落到目标讲台而非无线红石打字机");
        assertTrue(target.get().lecternStand(), "无近座时必须标记为讲台站位以便收紧靠近距离");
    }

    private static SimulatedCompat offlineCompat() {
        SimulatedParts parts = new SimulatedParts() {
            @Override public void pullAssembler(BlockPos at) {}
            @Override public Set<Integer> typewriterKeys(ClientLevel level, String structureId, BlockPos local) { return null; }
            @Override public List<KeyLink> typewriterLinks(ClientLevel level, String structureId, BlockPos local, List<BlockPos> receivers) { return null; }
            @Override public Map<Integer, List<String>> typewriterBindings(ClientLevel level, String structureId, BlockPos local) { return null; }
            @Override public void typewriterBind(ClientLevel level, String structureId, BlockPos local, Map<Integer, List<String>> bindings) {}
            @Override public boolean typewriterUsedBy(ClientLevel level, String structureId, BlockPos local, UUID player) { return false; }
            @Override public void typewriterKey(BlockPos local, int key, boolean press) {}
            @Override public List<AABB> glueBoxes(ClientLevel level, AABB area) { return List.of(); }
            @Override public List<AABB> honeyGlueBoxes(ClientLevel level, AABB area) { return List.of(); }
            @Override public void honeyGlue(BlockPos from, BlockPos to) {}
            @Override public void typewriterDisconnect(ClientLevel level, String structureId, BlockPos local) {}
        };
        SableStructures structures = new SableStructures() {
            @Override public List<Structure> near(ClientLevel level, Player viewer, AABB region) { return List.of(); }
            @Override public BlockState block(ClientLevel level, String id, BlockPos local) { return null; }
            @Override public List<AABB> attachedEntities(ClientLevel level, String id) { return List.of(); }
        };
        return new SimulatedCompat(parts, structures);
    }

    private static PlayerServices offlineServices() {
        Protection nobody = new Protection((d, x, y, z) -> Optional.empty(), List::of, n -> Optional.empty(), "self");
        GearChanges noGear = new GearChanges() {
            @Override public Optional<Action> wear(String itemId, GearSlotName slot) { return Optional.empty(); }
            @Override public Optional<Action> takeOff(GearSlotName slot) { return Optional.empty(); }
        };
        BackpackView empty = new BackpackView() {
            @Override public List<BackpackStack> stacks() { return List.of(); }
            @Override public int usedSlots() { return 0; }
            @Override public int totalSlots() { return 36; }
        };
        return new PlayerServices(() -> null, (target, p) -> null, new Interactions(null),
                id -> Optional.empty(), noGear, inner -> inner, (req, p) -> null, nobody, id -> Set.of(),
                MenuLayouts.VANILLA, new BlockScanService(), ServerReads.NONE, empty, DigToolRule.HELD);
    }
}
