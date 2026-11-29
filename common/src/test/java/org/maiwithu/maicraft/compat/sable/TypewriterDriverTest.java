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
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.ability.vehicle.spi.VehicleDriver;
import org.maiwithu.maicraft.behavior.interaction.Interactions;
import org.maiwithu.maicraft.behavior.inventory.hands.GearChanges;
import org.maiwithu.maicraft.behavior.menu.MenuLayouts;
import org.maiwithu.maicraft.behavior.permission.Protection;
import org.maiwithu.maicraft.behavior.spi.PlayerServices;
import org.maiwithu.maicraft.game.interaction.DigToolRule;
import org.maiwithu.maicraft.game.player.BackpackStack;
import org.maiwithu.maicraft.game.player.BackpackView;
import org.maiwithu.maicraft.game.player.GearSlotName;
import org.maiwithu.maicraft.game.serverlink.ServerReads;
import org.maiwithu.maicraft.game.world.BlockScanService;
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
                        new VehicleDriver.Press("遥控器:上", 10)),
                ORIGIN, List.of(lever));
        assertEquals(3, planned.size());
        assertEquals(TypewriterTrial.Kind.TYPEWRITER, planned.get(0).kind());
        assertEquals('W', planned.get(0).key());
        assertEquals(TypewriterTrial.Kind.THROTTLE, planned.get(1).kind());
        assertEquals(lever, planned.get(1).throttle());
        assertEquals("油门:0,1,-2", planned.get(1).reportedControl());
        assertEquals(TypewriterTrial.Kind.OTHER, planned.get(2).kind());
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
