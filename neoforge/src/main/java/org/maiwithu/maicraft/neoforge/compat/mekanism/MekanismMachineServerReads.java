// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.neoforge.compat.mekanism;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import mekanism.api.energy.IEnergyContainer;
import mekanism.api.inventory.IInventorySlot;
import mekanism.common.inventory.slot.BasicInventorySlot;
import mekanism.common.inventory.slot.EnergyInventorySlot;
import mekanism.common.inventory.slot.InputInventorySlot;
import mekanism.common.inventory.slot.OutputInventorySlot;
import mekanism.common.tile.base.TileEntityMekanism;
import mekanism.common.tile.prefab.TileEntityProgressMachine;
import mekanism.common.util.UnitDisplayUtils.EnergyUnit;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;

import com.google.gson.JsonObject;

import org.maiwithu.maicraft.compat.mekanism.MekanismReplyFields;
import org.maiwithu.maicraft.server.compat.mekanism.MekanismMachineReads;
import org.maiwithu.maicraft.server.compat.mekanism.MekanismMachineReplyJson;

/**
 * 在服务端读通用机械机器运行读数的实现：机器方块实体上直接读在不在干活（机器的工作标志）、
 * 加工进度（只加工机类有进度刻）、电量缓冲（各面电量容器合计，换算成 FE，和能量网读数同一口径）与
 * 物品格内容（按格子的角色分输入/输出/电池/附加，发电机的燃料格按类型算在附加这一组里），
 * 并把读数按 {@link MekanismMachineReplyJson} 写成 mekanism.machine 的回答体。
 * 键名与客户端读回答共用 MekanismReplyFields 那一条登记。只翻译，不判断。
 */
public final class MekanismMachineServerReads implements MekanismMachineReads, MekanismMachineReplyJson {

    @Override public Optional<MachineRuntime> machine(ServerLevel level, BlockPos at) {
        if (!(level.getBlockEntity(at) instanceof TileEntityMekanism tile)) return Optional.empty();
        // 每类格都给一组：格里有东西列出每一叠，全空着给空列表——说明这组格确实是空的，不是没读到。
        Map<String, List<Stack>> groups = new LinkedHashMap<>();
        for (IInventorySlot slot : tile.getInventorySlots(null)) {
            String kind = kindOf(slot);
            if (kind == null) continue;
            List<Stack> stacks = groups.computeIfAbsent(kind, key -> new ArrayList<>());
            ItemStack held = slot.getStack();
            if (!held.isEmpty()) {
                stacks.add(new Stack(BuiltInRegistries.ITEM.getKey(held.getItem()).toString(), held.getCount()));
            }
        }
        List<Slots> slots = new ArrayList<>();
        groups.forEach((kind, stacks) -> slots.add(new Slots(kind, stacks)));
        return Optional.of(new MachineRuntime(tile.getActive(), progressOf(tile), energyOf(tile), slots));
    }

    // 机器运行读数写成回答体：键按 MekanismReplyFields 的登记写，组格键按"slot_ + 格角色"取登记的对应。
    // 写法与客户端折读数一致：进度只加工机有（读不到不写键）、电量按 FE、格内容是"物品 ID ×件数"连成的字符串。
    @Override public JsonObject json(MachineRuntime runtime) {
        JsonObject out = new JsonObject();
        out.addProperty(MekanismReplyFields.WORKING.name(), runtime.working());
        runtime.progress().ifPresent(progress -> out.addProperty(MekanismReplyFields.PROGRESS.name(), progress));
        runtime.energy().ifPresent(energy -> {
            out.addProperty(MekanismReplyFields.ENERGY_STORED.name(), energy.stored());
            out.addProperty(MekanismReplyFields.ENERGY_MAX.name(), energy.max());
        });
        for (Slots slots : runtime.slots()) {
            out.addProperty(MekanismReplyFields.slotField(slots.kind()).name(), contentsOf(slots));
        }
        return out;
    }

    // 一组格的内容写成一句："minecraft:iron_ore ×3，minecraft:bucket ×1"；全空着给空串——说明这组格确实是空的。
    private static String contentsOf(Slots slots) {
        StringBuilder joined = new StringBuilder();
        for (Stack stack : slots.stacks()) {
            if (joined.length() > 0) joined.append("，");
            joined.append(stack.itemId()).append(" ×").append(stack.count());
        }
        return joined.toString();
    }

    // 加工机的进度是"这一份做到几成"；发电机、能量立方没有进度刻，不给。
    private static Optional<Double> progressOf(TileEntityMekanism tile) {
        if (!(tile instanceof TileEntityProgressMachine machine) || machine.getTicksRequired() <= 0) {
            return Optional.empty();
        }
        return Optional.of(machine.getScaledProgress());
    }

    // 各面的电量容器合计成一份缓冲，按焦耳存的换算成 FE：和打开能量立方看到的同一口径。
    private static Optional<Energy> energyOf(TileEntityMekanism tile) {
        List<IEnergyContainer> containers = tile.getEnergyContainers(null);
        if (containers.isEmpty()) return Optional.empty();
        long stored = 0;
        long max = 0;
        for (IEnergyContainer container : containers) {
            stored += EnergyUnit.FORGE_ENERGY.convertTo(container.getEnergy());
            max += EnergyUnit.FORGE_ENERGY.convertTo(container.getMaxEnergy());
        }
        return Optional.of(new Energy(stored, max));
    }

    // 按格子自己的类分角色：输入、输出、电池；其余真存东西的格子（流体与化学品容器格、发电机的燃料格）都算附加格。
    private static String kindOf(IInventorySlot slot) {
        if (slot instanceof InputInventorySlot) return "input";
        if (slot instanceof OutputInventorySlot) return "output";
        if (slot instanceof EnergyInventorySlot) return "power";
        if (slot instanceof BasicInventorySlot) return "extra";
        return null;
    }
}
