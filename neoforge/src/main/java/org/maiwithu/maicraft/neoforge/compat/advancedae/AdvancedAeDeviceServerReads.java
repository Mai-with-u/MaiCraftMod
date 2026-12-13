// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.neoforge.compat.advancedae;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import appeng.api.config.Settings;
import appeng.api.config.YesNo;
import appeng.api.inventories.InternalInventory;
import appeng.api.orientation.RelativeSide;
import appeng.api.stacks.AEFluidKey;
import appeng.api.stacks.GenericStack;
import appeng.api.upgrades.IUpgradeInventory;
import appeng.helpers.externalstorage.GenericStackInv;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.core.Direction;
import net.pedroksl.advanced_ae.common.entities.ReactionChamberEntity;

import org.maiwithu.maicraft.compat.ServerReplyField;
import org.maiwithu.maicraft.compat.advancedae.AdvancedAeReads;
import org.maiwithu.maicraft.compat.advancedae.AdvancedAeReplyFields;
import org.maiwithu.maicraft.server.compat.DeviceReply;
import org.maiwithu.maicraft.server.compat.DeviceReply.DeviceSnapshot;

/**
 * 高级 AE 服务端只读操作（advanced_ae.device）的 NeoForge 读写实现：
 * 零反射直接读取 ReactionChamberEntity 的双流体槽（槽 1 输入、槽 0 输出）、
 * 输入输出物品槽快照、加工进度、缓冲电量、自动输出开关、允许输出面、升级卡与缺电/输出告警。
 */
public final class AdvancedAeDeviceServerReads implements DeviceReply.Reader {

    // 反应仓是整格方块：问答骨架不解析面名，side 恒为 null，照整格读。
    @Override public Optional<DeviceSnapshot> read(ServerLevel level, BlockPos at, Direction side) {
        BlockEntity entity = level.getBlockEntity(at);
        if (!(entity instanceof ReactionChamberEntity chamber)) return Optional.empty();
        String blockId = BuiltInRegistries.BLOCK.getKey(chamber.getBlockState().getBlock()).toString();
        String autoExport = chamber.getConfigManager().getSetting(Settings.AUTO_EXPORT) == YesNo.YES ? "yes" : "no";
        Map<String, String> settings = Map.of(AdvancedAeReplyFields.SETTING_AUTO_EXPORT, autoExport);
        List<String> upgrades = readUpgrades(chamber.getUpgrades());
        Map<String, Object> readings = new LinkedHashMap<>();
        readings.put(AdvancedAeReplyFields.WORKING.name(), chamber.isWorking());
        readings.put(AdvancedAeReplyFields.POWERED.name(), chamber.getMainNode().isPowered());
        readings.put(AdvancedAeReplyFields.ACTIVE.name(), chamber.getMainNode().isActive());
        fillTank(readings, AdvancedAeReplyFields.INPUT_FLUID, AdvancedAeReplyFields.INPUT_FLUID_MB,
                AdvancedAeReplyFields.INPUT_FLUID_CAPACITY_MB, chamber.getTank(), 1);
        fillTank(readings, AdvancedAeReplyFields.OUTPUT_FLUID, AdvancedAeReplyFields.OUTPUT_FLUID_MB,
                AdvancedAeReplyFields.OUTPUT_FLUID_CAPACITY_MB, chamber.getTank(), 0);
        readings.put(AdvancedAeReplyFields.PROCESSING_TIME.name(), chamber.getProcessingTime());
        readings.put(AdvancedAeReplyFields.MAX_PROCESSING_TIME.name(), chamber.getMaxProcessingTime());
        readings.put(AdvancedAeReplyFields.ENERGY_STORED.name(), chamber.getInternalCurrentPower());
        readings.put(AdvancedAeReplyFields.ENERGY_CAPACITY.name(), chamber.getInternalMaxPower());
        readings.put(AdvancedAeReplyFields.SETTING_AUTO_EXPORT, autoExport);
        readings.put(AdvancedAeReplyFields.OUTPUT_SIDES.name(), readOutputSides(chamber));
        readings.put(AdvancedAeReplyFields.SHOW_WARNING.name(), chamber.showWarning());
        readings.put(AdvancedAeReplyFields.INPUT_ITEMS.name(), readInventoryTexts(chamber.getInput()));
        readings.put(AdvancedAeReplyFields.OUTPUT_ITEMS.name(), readInventoryTexts(chamber.getOutput()));
        return Optional.of(new DeviceSnapshot("reaction_chamber", blockId, settings, upgrades, readings));
    }

    private static void fillTank(Map<String, Object> readings, ServerReplyField fluid, ServerReplyField amountMb,
                                 ServerReplyField capacityMb, GenericStackInv tank, int slot) {
        GenericStack stack = tank != null && slot >= 0 && slot < tank.size() ? tank.getStack(slot) : null;
        if (stack != null && stack.what() instanceof AEFluidKey fluidKey && stack.amount() > 0L) {
            readings.put(fluid.name(), BuiltInRegistries.FLUID.getKey(fluidKey.getFluid()).toString());
            readings.put(amountMb.name(), stack.amount());
        } else {
            readings.put(fluid.name(), "empty");
            readings.put(amountMb.name(), 0L);
        }
        readings.put(capacityMb.name(), (long) AdvancedAeReads.TANK_CAPACITY_MB);
    }

    private static List<String> readOutputSides(ReactionChamberEntity chamber) {
        List<String> out = new ArrayList<>();
        for (RelativeSide side : chamber.getAllowedOutputs()) {
            out.add(side.name().toLowerCase(Locale.ROOT));
        }
        return List.copyOf(out);
    }

    private static List<String> readUpgrades(IUpgradeInventory inv) {
        if (inv == null) return List.of();
        List<String> out = new ArrayList<>(inv.size());
        for (int i = 0; i < inv.size(); i++) {
            ItemStack stack = inv.getStackInSlot(i);
            out.add(stack.isEmpty() ? "" : BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
        }
        return List.copyOf(out);
    }

    private static List<String> readInventoryTexts(InternalInventory inv) {
        if (inv == null) return List.of();
        List<String> out = new ArrayList<>();
        for (int i = 0; i < inv.size(); i++) {
            ItemStack stack = inv.getStackInSlot(i);
            if (!stack.isEmpty()) {
                out.add(BuiltInRegistries.ITEM.getKey(stack.getItem()) + " x" + stack.getCount());
            }
        }
        return List.copyOf(out);
    }
}
