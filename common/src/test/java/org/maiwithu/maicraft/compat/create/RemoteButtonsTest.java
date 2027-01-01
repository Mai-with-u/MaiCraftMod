// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.create;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import net.minecraft.core.BlockPos;

import org.junit.jupiter.api.Test;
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

/** 遥控器的键名解析，以及带结构身份时让给载具驾驶、不带结构身份时保留原地面遥控试按。 */
class RemoteButtonsTest {

    @Test
    void 键名换成遥控器的键序号() {
        assertEquals(0, RemoteButtons.button("遥控器:上"));
        assertEquals(1, RemoteButtons.button("遥控器：后"));
        assertEquals(4, RemoteButtons.button("遥控器:Jump"));
        assertEquals(5, RemoteButtons.button("遥控器:潜行"));
        assertEquals(-1, RemoteButtons.button("遥控器:W"));
        assertEquals(-1, RemoteButtons.button("遥控器"));
    }

    @Test
    void 指定物理结构时让给载具驾驶_不指结构时保留原地面遥控试按() {
        RemoteButtons driver = new RemoteButtons(offlineCompat(), offlineServices());
        List<VehicleDriver.Press> inputs = List.of(new VehicleDriver.Press("遥控器:上", 20));
        assertTrue(driver.test(new VehicleDriver.TestRequest("ship-1", BlockPos.ZERO, inputs, Permissions.DEFAULT)).isEmpty(),
                "带 structureId 时必须返回空，避免拦截 Simulated 载具驾驶");
        assertTrue(driver.test(new VehicleDriver.TestRequest("", BlockPos.ZERO, inputs, Permissions.DEFAULT)).isPresent(),
                "不带 structureId 的地面遥控器试按照常接手");
    }

    private static CreateCompat offlineCompat() {
        return new CreateCompat(stub(CreateKinetics.class), stub(CreateBelts.class), stub(CreateChainConveyors.class),
                stub(CreateChainRiding.class), stub(CreateStations.class), stub(CreateTools.class),
                stub(CreateValues.class),
                stub(CreateSchematics.class), stub(CreateFilters.class), stub(CreateLogistics.class),
                stub(CreateContraptions.class), stub(CreateElevators.class), stub(CreateRailways.class),
                stub(CreateClipboards.class));
    }

    private static <T> T stub(Class<T> type) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type },
                (proxy, method, args) -> null));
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
