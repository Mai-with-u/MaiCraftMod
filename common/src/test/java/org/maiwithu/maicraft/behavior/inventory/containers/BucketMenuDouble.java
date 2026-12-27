// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.inventory.containers;

import java.util.Optional;

import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import org.maiwithu.maicraft.behavior.menu.MenuOpening;
import org.maiwithu.maicraft.behavior.menu.OpenedMenu;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;

/** 两个投料入口共用的机器界面替身，第一格收水，第二格放一只无关的空桶。 */
public final class BucketMenuDouble implements MenuOpening {
    final ContainerTransferTest.FakeTransferMenu menu = new ContainerTransferTest.FakeTransferMenu(false);

    public BucketMenuDouble(int carried, int capacity) {
        menu.acceptsWater = capacity;
        for (int i = 0; i < carried; i++) menu.player.set(i, new ItemStack(Items.WATER_BUCKET));
        menu.container.set(1, new ItemStack(Items.BUCKET));
    }

    public BucketInput input() { return new BucketInput("test:machine", ignored -> 0, (pos, permissions) -> this); }
    @Override public Optional<OpenedMenu> opened() { return Optional.of(menu); }
    @Override public ActionStatus tick(TickContext tick) { return ActionStatus.done(); }
    @Override public String describe() { return "打开流体输入格"; }
}
