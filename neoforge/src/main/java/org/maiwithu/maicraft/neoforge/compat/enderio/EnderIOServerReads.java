// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.neoforge.compat.enderio;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.enderio.enderio.content.machines.alloy.AlloySmelterBlockEntity;
import com.enderio.enderio.foundation.state.MachineState;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;

import org.maiwithu.maicraft.compat.enderio.EnderIOReplyFields;
import org.maiwithu.maicraft.server.compat.DeviceReply;
import org.maiwithu.maicraft.server.compat.DeviceReply.DeviceSnapshot;

/**
 * EnderIO 合金炉服务端权威读数（{@code enderio.machine}）的 NeoForge 零反射实现：
 * 直接读方块实体的工作判据、加工进度、能量存储、熔炼模式、电容格与输入输出格、机器状态集合。
 * 只读，不修改世界状态；键名与客户端读回答共用 {@link EnderIOReplyFields} 那一条登记。
 */
public final class EnderIOServerReads implements DeviceReply.Reader {

    @Override public Optional<DeviceSnapshot> read(ServerLevel level, BlockPos at, Direction side) {
        // 合金炉是整格方块：不解析面名，side 恒为 null，照整格读。
        if (!(level.getBlockEntity(at) instanceof AlloySmelterBlockEntity blockEntity)) return Optional.empty();
        String blockId = BuiltInRegistries.BLOCK.getKey(blockEntity.getBlockState().getBlock()).toString();
        return Optional.of(new DeviceSnapshot("alloy_smelter", blockId, Map.of(), List.of(),
                readingsOf(blockEntity)));
    }

    // 一台合金炉的权威读数：activity 与客户端 POWERED 同口径（同一工作判据 isActive）。
    private static Map<String, Object> readingsOf(AlloySmelterBlockEntity blockEntity) {
        Map<String, Object> readings = new LinkedHashMap<>();
        readings.put(EnderIOReplyFields.ACTIVITY.name(), blockEntity.isActive() ? "RUNNING" : "IDLE");
        readings.put(EnderIOReplyFields.PROGRESS.name(), (double) blockEntity.getCraftingProgress());
        readings.put(EnderIOReplyFields.ENERGY_STORED.name(), (long) blockEntity.getEnergyStorage().getEnergyStored());
        readings.put(EnderIOReplyFields.ENERGY_MAX.name(), (long) blockEntity.getMaxEnergyStored());
        readings.put(EnderIOReplyFields.MODE.name(), blockEntity.getMode().getSerializedName());
        readings.put(EnderIOReplyFields.SLOTS_CAPACITOR.name(),
                slotEntries(List.of(blockEntity.getCapacitorItem())));
        readings.put(EnderIOReplyFields.SLOTS_INPUT.name(),
                slotEntries(blockEntity.INPUTS.getItemStacks(blockEntity.getInventory())));
        readings.put(EnderIOReplyFields.SLOTS_OUTPUT.name(),
                slotEntries(List.of(blockEntity.OUTPUT.getItemStack(blockEntity.getInventory()))));
        List<String> states = new ArrayList<>();
        for (MachineState state : blockEntity.getMachineStates()) {
            // 状态集合按 EnderIO 的枚举原样给：类型名加它自己的文案。
            states.add(state.type().getSerializedName() + ":" + state.component().getString());
        }
        readings.put(EnderIOReplyFields.STATES.name(), List.copyOf(states));
        return readings;
    }

    // 一组格翻成"物品 ×数量"的列表：空格不列，列表空就是这些格确实空着，与读不到分开。
    private static List<String> slotEntries(List<ItemStack> stacks) {
        List<String> entries = new ArrayList<>();
        for (ItemStack stack : stacks) {
            if (stack != null && !stack.isEmpty()) {
                entries.add(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString() + " ×" + stack.getCount());
            }
        }
        return List.copyOf(entries);
    }
}
