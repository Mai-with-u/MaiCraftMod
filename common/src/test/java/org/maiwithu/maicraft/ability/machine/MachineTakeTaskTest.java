// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.machine;

import java.util.HashMap;
import java.util.List;
import java.util.Optional;

import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.ability.machine.spi.MachineRole;
import org.maiwithu.maicraft.behavior.recipe.GameRecipeTable;
import org.maiwithu.maicraft.behavior.recipe.RecipeLookup;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.goal.Target;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.kernel.task.TickResult;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 走向机器时捡到同种物品，不能一起算进这次收出。 */
class MachineTakeTaskTest {
    @BeforeAll
    static void boot() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void creditsOnlyItemsConfirmedByBothPickupAndInventory() {
        assertEquals(0, take(0, 1));
        assertEquals(1, take(1, 2));
        assertEquals(0, take(1, 0));
    }

    private int take(int output, int gain) {
        var world = new MachineTestDoubles.FakeWorld();
        world.blocks.put(BlockPos.ZERO, Blocks.FURNACE.defaultBlockState());
        var type = new MachineTestDoubles.FakeMachineType("test:output", "测试机器",
                MachineRole.PROCESSING, state -> state.is(Blocks.FURNACE));
        String item = "minecraft:quartz";
        var contents = new HashMap<String, Integer>();
        contents.put(item, output);
        type.takeActions.add(new MachineTestDoubles.ScriptedLook(contents, item, true));
        var services = new MachineServices(() -> null, world, List.of(type), List.of(),
                new MachineTestDoubles.FakeArea(), new RecipeLookup(List.of(), new GameRecipeTable(Optional::empty)),
                new MachineTestDoubles.FakeNeeds(), new MachineTestDoubles.FakeClose(), new MachineTestDoubles.FakeClicks(),
                new MachineTestDoubles.FakeSeen(), new MachineTestDoubles.FakePlaces());
        var task = new MachineTakeTask(new MachineTakeInput(new Target.Position(0, 0, 0, null),
                item, 1, Permissions.DEFAULT), services);
        task.start(TickContext.of(0, null));
        task.tick(TickContext.of(1, null));
        // 路上捡的也会计入整趟背包增量，只有点击后确认的部分属于机器。
        world.carried.put(item, gain);
        for (int i = 2; i < 12; i++) {
            if (task.tick(TickContext.of(i, null)) instanceof TickResult.Finished finished) {
                return ((MachineTakeDetails) finished.result().details()).taken();
            }
        }
        throw new AssertionError("收货没有结束");
    }
}
