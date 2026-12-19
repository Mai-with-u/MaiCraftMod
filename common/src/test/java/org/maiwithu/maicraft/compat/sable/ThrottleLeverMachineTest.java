// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.sable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
import net.minecraft.server.Bootstrap;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.Blocks;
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

/** 油门拉杆独立机器：档位参数校验、安全交互距离内直接发包（跳过靠近）、超距先靠近与同步超时。 */
class ThrottleLeverMachineTest {

    @BeforeAll
    static void bootMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static ThrottleLeverMachine machine() {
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
        return new ThrottleLeverMachine(new SimulatedCompat(parts, structures), services);
    }

    @Test
    void 解析档位与非法参数校验() {
        assertEquals(0, ThrottleLeverMachine.parseSignal("0"));
        assertEquals(5, ThrottleLeverMachine.parseSignal("5"));
        assertEquals(15, ThrottleLeverMachine.parseSignal("15"));
        assertNull(ThrottleLeverMachine.parseSignal(" 5 "), "含空格的非规范写法拒绝，避免与读回值不等打转");
        assertNull(ThrottleLeverMachine.parseSignal("05"), "含前导零的非规范写法拒绝");
        assertNull(ThrottleLeverMachine.parseSignal("+5"), "带正号的非规范写法拒绝");
        assertNull(ThrottleLeverMachine.parseSignal("-1"));
        assertNull(ThrottleLeverMachine.parseSignal("16"));
        assertNull(ThrottleLeverMachine.parseSignal("abc"));
        assertNull(ThrottleLeverMachine.parseSignal(""));

        ThrottleLeverMachine lever = machine();
        assertTrue(lever.change(BlockPos.ZERO, "other", "5", Permissions.DEFAULT).isEmpty());
        Action bad = lever.change(BlockPos.ZERO, "signal", "20", Permissions.DEFAULT).orElseThrow();
        ActionStatus.Failed failed = assertInstanceOf(ActionStatus.Failed.class, bad.tick(TickContext.of(1, null)));
        assertEquals(Problem.Kind.INVALID_PARAMETER, failed.problem().kind());
        assertEquals(Optional.of("油门拉杆已调到 12 档（原 0 档）"), lever.describeChange("signal", "0", "12"));
        assertFalse(ThrottleLeverMachine.inverted(Blocks.LEVER.defaultBlockState()));
    }

    @Test
    void 安全交互距离内直接发包跳过靠近_船在动也能立刻拨() {
        AtomicInteger approachCalls = new AtomicInteger();
        BringsPlayerClose reach = (target, permissions) -> {
            approachCalls.incrementAndGet();
            return new Action() {
                @Override public ActionStatus tick(TickContext context) { return ActionStatus.done(); }
                @Override public String describe() { return "靠近"; }
            };
        };
        FakeSite site = new FakeSite(new Vec3(0, 65, 0), 4.5, new Vec3(0, 65, 4.9), 0, true);
        Action action = ThrottleLeverMachine.adjustAction(BlockPos.ZERO, 9, Permissions.DEFAULT, reach, site);

        ActionStatus first = action.tick(TickContext.of(1, null));
        assertInstanceOf(ActionStatus.Running.class, first);
        assertEquals(0, approachCalls.get(), "已经在安全交互距离内，不应走靠近");
        assertEquals(List.of(9), site.sent);

        ActionStatus second = action.tick(TickContext.of(2, null));
        assertInstanceOf(ActionStatus.Done.class, second, "客户端同步到目标档位后立刻完成");
    }

    @Test
    void 超距时先走靠近再发包_同步超时后交给读回且不重发() {
        FakeSite site = new FakeSite(new Vec3(0, 65, 0), 4.5, new Vec3(0, 65, 8.0), 0, false);
        AtomicInteger approachCalls = new AtomicInteger();
        BringsPlayerClose reach = (target, permissions) -> {
            approachCalls.incrementAndGet();
            return new Action() {
                @Override public ActionStatus tick(TickContext context) {
                    site.eye = new Vec3(0, 65, 6.0);
                    return ActionStatus.done();
                }

                @Override public String describe() {
                    return "靠近油门拉杆";
                }
            };
        };
        Action action = ThrottleLeverMachine.adjustAction(BlockPos.ZERO, 15, Permissions.DEFAULT, reach, site);

        // 第 1 刻发起靠近，第 2 刻靠近完成，第 3 刻发包，之后等待 40 刻同步超时收场。
        assertInstanceOf(ActionStatus.Running.class, action.tick(TickContext.of(1, null)));
        assertEquals(1, approachCalls.get());
        assertInstanceOf(ActionStatus.Running.class, action.tick(TickContext.of(2, null)));
        assertInstanceOf(ActionStatus.Running.class, action.tick(TickContext.of(3, null)));
        assertEquals(List.of(15), site.sent);
        ActionStatus end = null;
        for (int t = 4; t <= 4 + ThrottleLeverMachine.SYNC_TICKS; t++) {
            end = action.tick(TickContext.of(t, null));
            if (end instanceof ActionStatus.Done) break;
        }
        assertInstanceOf(ActionStatus.Done.class, end);
        assertEquals(List.of(15), site.sent, "只发包一次，等待同步超时时不重发");
    }

    /** 替身现场：可控制眼位、拉杆位置与客户端同步是否回写。 */
    private static final class FakeSite implements ThrottleLeverMachine.LeverSite {
        Vec3 eye;
        final double reach;
        final Vec3 center;
        Integer current;
        final boolean autoSync;
        final List<Integer> sent = new ArrayList<>();

        FakeSite(Vec3 eye, double reach, Vec3 center, Integer current, boolean autoSync) {
            this.eye = eye;
            this.reach = reach;
            this.center = center;
            this.current = current;
            this.autoSync = autoSync;
        }

        @Override public boolean ready() { return true; }
        @Override public Vec3 eye() { return eye; }
        @Override public double blockReach() { return reach; }
        @Override public Vec3 leverCenter() { return center; }
        @Override public Integer readSignal() { return current; }
        @Override public void writeSignal(int signal) {
            sent.add(signal);
            if (autoSync) current = signal;
        }
    }
}
