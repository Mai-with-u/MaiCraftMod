// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.sable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import net.minecraft.SharedConstants;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.approach.BringsPlayerClose;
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
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;

/** 舵轮独立机器：angle 与 angle_limit 参数校验、安全交互距离内直发跳过靠近、超距先靠近与到位复核上限。 */
class SteeringWheelMachineTest {

    @BeforeAll
    static void bootMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static SteeringWheelMachine machine() {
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
        PlayerServices services = new PlayerServices(() -> null, (target, p) -> null, new Interactions(null),
                id -> Optional.empty(), noGear, inner -> inner, (req, p) -> null, nobody, id -> Set.of(),
                MenuLayouts.VANILLA, new BlockScanService(), ServerReads.NONE, empty, DigToolRule.HELD);
        return new SteeringWheelMachine(new SimulatedCompat(parts, structures), services);
    }

    @Test
    void 解析转角和角度上限与非法参数拒收() {
        assertEquals(0, SteeringWheelMachine.parseAngle("0"));
        assertEquals(-90, SteeringWheelMachine.parseAngle("-90"));
        assertEquals(360, SteeringWheelMachine.parseAngle("360"));
        assertNull(SteeringWheelMachine.parseAngle("-0"));
        assertNull(SteeringWheelMachine.parseAngle("+45"));
        assertNull(SteeringWheelMachine.parseAngle("45.5"));
        assertNull(SteeringWheelMachine.parseAngle("361"));

        assertEquals(1, SteeringWheelMachine.parseAngleLimit("1"));
        assertEquals(180, SteeringWheelMachine.parseAngleLimit("180"));
        assertEquals(360, SteeringWheelMachine.parseAngleLimit("360"));
        assertNull(SteeringWheelMachine.parseAngleLimit("0"));
        assertNull(SteeringWheelMachine.parseAngleLimit("361"));
        assertNull(SteeringWheelMachine.parseAngleLimit("090"));

        SteeringWheelMachine wheel = machine();
        assertTrue(wheel.change(BlockPos.ZERO, "other", "10", Permissions.DEFAULT).isEmpty());
        Action badAngle = wheel.change(BlockPos.ZERO, "angle", "abc", Permissions.DEFAULT).orElseThrow();
        assertEquals(Problem.Kind.INVALID_PARAMETER,
                assertInstanceOf(ActionStatus.Failed.class, badAngle.tick(TickContext.of(1, null))).problem().kind());
        Action badLimit = wheel.change(BlockPos.ZERO, "angle_limit", "0", Permissions.DEFAULT).orElseThrow();
        assertEquals(Problem.Kind.INVALID_PARAMETER,
                assertInstanceOf(ActionStatus.Failed.class, badLimit.tick(TickContext.of(1, null))).problem().kind());

        assertEquals(Optional.of("舵轮已复位到 0°（原 45°）"), wheel.describeChange("angle", "45", "0"));
        assertEquals(Optional.of("舵轮目标转角已调到 -60°（原 0°）"), wheel.describeChange("angle", "0", "-60"));
        assertEquals(Optional.of("舵轮角度上限已调到 ±90°（原 ±180°）"), wheel.describeChange("angle_limit", "180", "90"));
    }

    @Test
    void 安全交互距离内直接发包修改角度和上限_跳过靠近() {
        AtomicInteger approachCalls = new AtomicInteger();
        BringsPlayerClose reach = (target, permissions) -> {
            approachCalls.incrementAndGet();
            return new Action() {
                @Override public ActionStatus tick(TickContext context) { return ActionStatus.done(); }
                @Override public String describe() { return "靠近"; }
            };
        };
        FakeSite site = new FakeSite(new Vec3(0, 65, 0), 4.5, new Vec3(0, 65, 4.9), 0f, 180, true);
        Action angleAction = SteeringWheelMachine.adjustAngleAction(BlockPos.ZERO, -45, Permissions.DEFAULT, reach, site);
        assertInstanceOf(ActionStatus.Running.class, angleAction.tick(TickContext.of(1, null)));
        assertEquals(0, approachCalls.get(), "安全交互距离内直接发包，不走靠近");
        assertEquals(List.of(-45f), site.sentAngles);
        assertInstanceOf(ActionStatus.Done.class, angleAction.tick(TickContext.of(2, null)));

        Action limitAction = SteeringWheelMachine.adjustLimitAction(BlockPos.ZERO, 90, Permissions.DEFAULT, reach, site);
        assertInstanceOf(ActionStatus.Running.class, limitAction.tick(TickContext.of(3, null)));
        assertEquals(List.of(90), site.sentLimits);
        assertInstanceOf(ActionStatus.Done.class, limitAction.tick(TickContext.of(4, null)));
    }

    @Test
    void 超出当前角度上限时拒绝发包_超距先靠近后发包() {
        FakeSite cappedSite = new FakeSite(new Vec3(0, 65, 0), 4.5, new Vec3(0, 65, 2.0), 0f, 90, true);
        BringsPlayerClose unused = (target, permissions) -> null;
        Action overLimit = SteeringWheelMachine.adjustAngleAction(BlockPos.ZERO, 120, Permissions.DEFAULT, unused, cappedSite);
        ActionStatus.Failed failed = assertInstanceOf(ActionStatus.Failed.class, overLimit.tick(TickContext.of(1, null)));
        assertEquals(Problem.Kind.INVALID_PARAMETER, failed.problem().kind());
        assertTrue(cappedSite.sentAngles.isEmpty(), "超限时不应发包");

        FakeSite farSite = new FakeSite(new Vec3(0, 65, 0), 4.5, new Vec3(0, 65, 8.0), 30f, 180, false);
        AtomicInteger approachCalls = new AtomicInteger();
        BringsPlayerClose reach = (target, permissions) -> {
            approachCalls.incrementAndGet();
            return new Action() {
                @Override public ActionStatus tick(TickContext context) {
                    farSite.eye = new Vec3(0, 65, 6.0);
                    return ActionStatus.done();
                }

                @Override public String describe() {
                    return "靠近舵轮";
                }
            };
        };
        Action resetZero = SteeringWheelMachine.adjustAngleAction(BlockPos.ZERO, 0, Permissions.DEFAULT, reach, farSite);
        assertInstanceOf(ActionStatus.Running.class, resetZero.tick(TickContext.of(1, null)));
        assertEquals(1, approachCalls.get());
        assertInstanceOf(ActionStatus.Running.class, resetZero.tick(TickContext.of(2, null)));
        assertInstanceOf(ActionStatus.Running.class, resetZero.tick(TickContext.of(3, null)));
        assertEquals(List.of(0f), farSite.sentAngles);
        ActionStatus end = null;
        for (int t = 4; t <= 4 + SteeringWheelMachine.SYNC_TICKS; t++) {
            end = resetZero.tick(TickContext.of(t, null));
            if (end instanceof ActionStatus.Done) break;
        }
        assertInstanceOf(ActionStatus.Done.class, end);
        assertEquals(List.of(0f), farSite.sentAngles, "同步超时后交给上层读回，不重发");
    }

    /** 替身现场：可控制眼位、舵轮状态与客户端同步是否自动回写。 */
    private static final class FakeSite implements SteeringWheelMachine.WheelSite {
        Vec3 eye;
        final double reach;
        final Vec3 center;
        float angle;
        int limit;
        boolean held;
        final boolean autoSync;
        final List<Float> sentAngles = new ArrayList<>();
        final List<Integer> sentLimits = new ArrayList<>();

        FakeSite(Vec3 eye, double reach, Vec3 center, float angle, int limit, boolean autoSync) {
            this.eye = eye;
            this.reach = reach;
            this.center = center;
            this.angle = angle;
            this.limit = limit;
            this.autoSync = autoSync;
        }

        @Override public boolean ready() { return true; }
        @Override public Vec3 eye() { return eye; }
        @Override public double blockReach() { return reach; }
        @Override public Vec3 wheelCenter() { return center; }
        @Override public SimulatedParts.WheelState readState() {
            return new SimulatedParts.WheelState(angle, angle, limit, held, Direction.NORTH, true);
        }
        @Override public void writeAngle(float value) {
            sentAngles.add(value);
            if (autoSync) {
                angle = value;
                held = false;
            }
        }
        @Override public void writeLimit(int value) {
            sentLimits.add(value);
            if (autoSync) limit = value;
        }
    }
}
