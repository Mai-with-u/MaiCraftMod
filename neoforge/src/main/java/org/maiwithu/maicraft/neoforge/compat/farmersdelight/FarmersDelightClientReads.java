// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.neoforge.compat.farmersdelight;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.items.ItemStackHandler;
import vectorwing.farmersdelight.common.block.entity.AbstractStoveBlockEntity;
import vectorwing.farmersdelight.common.block.entity.CookingPotBlockEntity;
import vectorwing.farmersdelight.common.block.entity.CuttingBoardBlockEntity;
import vectorwing.farmersdelight.common.block.entity.SkilletBlockEntity;
import vectorwing.farmersdelight.common.utility.ItemUtils;

import org.maiwithu.maicraft.ability.machine.spi.MachineState;
import org.maiwithu.maicraft.compat.farmersdelight.FarmersDelightReads;

/**
 * 农夫乐事各方块的双端读写实现：厨锅、灶台、煎锅与切割板的方块实体把内容随方块更新包
 * 同步到客户端，在两个世界的方块实体上都直接可读。供热判断是模组自己的方法（读下方方块
 * 的标签与点没点着），双端都能算得出来；煎锅展示物品的火焰附加等级从它的附魔里读。
 * 煮的进度不暴露，这里也不读。只做翻译，不做判断。
 */
public final class FarmersDelightClientReads implements FarmersDelightReads {

    /** 厨锅库存里的餐品显示格、成品输出格。类别：游戏事实（CookingPotBlockEntity 的槽位常量）。 */
    private static final int MEAL_DISPLAY_SLOT = CookingPotBlockEntity.MEAL_DISPLAY_SLOT;
    private static final int OUTPUT_SLOT = CookingPotBlockEntity.OUTPUT_SLOT;

    @Override public Optional<List<MachineState.Shown>> meal(Level level, BlockPos at) {
        if (level != null && level.getBlockEntity(at) instanceof CookingPotBlockEntity pot) {
            List<MachineState.Shown> shown = new ArrayList<>();
            for (int slot : new int[] {MEAL_DISPLAY_SLOT, OUTPUT_SLOT}) {
                ItemStack stack = pot.getInventory().getStackInSlot(slot);
                if (!stack.isEmpty()) {
                    shown.add(new MachineState.Shown(
                            BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(), stack.getCount()));
                }
            }
            return Optional.of(List.copyOf(shown));
        }
        return Optional.empty();
    }

    @Override public Optional<Boolean> heated(Level level, BlockPos at) {
        if (level == null) return Optional.empty();
        if (level.getBlockEntity(at) instanceof CookingPotBlockEntity pot) {
            return Optional.of(pot.isHeated());
        }
        if (level.getBlockEntity(at) instanceof SkilletBlockEntity skillet) {
            return Optional.of(skillet.isHeated());
        }
        return Optional.empty();
    }

    @Override public Optional<List<MachineState.Shown>> stoveTop(Level level, BlockPos at) {
        if (level != null && level.getBlockEntity(at) instanceof AbstractStoveBlockEntity stove) {
            return Optional.of(shownOf(stove.getItems()));
        }
        return Optional.empty();
    }

    @Override public Optional<List<MachineState.Shown>> skilletContents(Level level, BlockPos at) {
        if (level != null && level.getBlockEntity(at) instanceof SkilletBlockEntity skillet) {
            // 锅里同时只有一份，读它那一格。
            return Optional.of(shownOf(skillet.getStoredStack()));
        }
        return Optional.empty();
    }

    @Override public Optional<Integer> skilletFireAspect(Level level, BlockPos at) {
        if (level != null && level.getBlockEntity(at) instanceof SkilletBlockEntity skillet) {
            // 展示的煎锅带火焰附加时煮得更快；等级从展示物品的附魔里读，模组自己也是这么算的。
            return Optional.of(ItemUtils.getValidatedEnchantmentLevel(Enchantments.FIRE_ASPECT,
                    level.registryAccess(), skillet.getSkilletAsItem()));
        }
        return Optional.empty();
    }

    @Override public Optional<List<MachineState.Shown>> cuttingBoardContents(Level level, BlockPos at) {
        if (level != null && level.getBlockEntity(at) instanceof CuttingBoardBlockEntity board) {
            // 板上同时只放一份（食材或雕上去的工具），读它那一格。
            return Optional.of(shownOf(board.getStoredItem()));
        }
        return Optional.empty();
    }

    @Override public Optional<Boolean> cuttingBoardCarved(Level level, BlockPos at) {
        if (level != null && level.getBlockEntity(at) instanceof CuttingBoardBlockEntity board) {
            return Optional.of(board.isItemCarvingBoard());
        }
        return Optional.empty();
    }

    /** 灶台顶面六格翻成"什么、几件"的名单：空格跳过。 */
    private static List<MachineState.Shown> shownOf(ItemStackHandler items) {
        List<MachineState.Shown> shown = new ArrayList<>();
        for (int slot = 0; slot < items.getSlots(); slot++) {
            ItemStack stack = items.getStackInSlot(slot);
            if (!stack.isEmpty()) {
                shown.add(new MachineState.Shown(
                        BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(), stack.getCount()));
            }
        }
        return List.copyOf(shown);
    }

    /** 单格的东西翻成名单：空格给空表。 */
    private static List<MachineState.Shown> shownOf(ItemStack stack) {
        if (stack.isEmpty()) return List.of();
        return List.of(new MachineState.Shown(
                BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(), stack.getCount()));
    }
}
