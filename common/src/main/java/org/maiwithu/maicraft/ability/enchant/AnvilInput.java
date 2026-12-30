// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.enchant;

import net.minecraft.core.BlockPos;

import org.maiwithu.maicraft.behavior.menu.SlotSnapshot;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.task.TaskInput;

/** 出发前认下两件材料，到了铁砧再按原格号和整套物品组件核对。 */
record AnvilInput(BlockPos at, Permissions permissions, int slot, SlotSnapshot left,
                  int bookSlot, SlotSnapshot book, String name, Integer maxLevels) implements TaskInput {

    @Override public String describe() {
        return maxLevels == null ? "查看铁砧报价" : "在铁砧上加工一件物品";
    }
}
