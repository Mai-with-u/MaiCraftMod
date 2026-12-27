// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.world;

import java.util.Optional;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;

/** 注册表里流体和标准满桶的对应关系，倒桶核实去向和备料用同一份读数。 */
public final class FluidBuckets {
    private FluidBuckets() {}

    /** 经游戏注册表 Fluid.getBucket() 解析流体对应的标准桶物品注册 ID。 */
    public static Optional<String> bucketFor(String fluidId) {
        if (fluidId == null) return Optional.empty();
        ResourceLocation key = ResourceLocation.tryParse(fluidId);
        if (key == null) return Optional.empty();
        Optional<Fluid> fluid = BuiltInRegistries.FLUID.getOptional(key);
        if (fluid.isEmpty() || fluid.get() == Fluids.EMPTY) return Optional.empty();
        Item bucket = fluid.get().getBucket();
        if (bucket == null || bucket == Items.AIR) return Optional.empty();
        return Optional.of(BuiltInRegistries.ITEM.getKey(bucket).toString());
    }

    /** 反向查找某个桶物品对应的源流体注册 ID（空桶返回空）。 */
    public static Optional<String> fluidIn(String itemId) {
        if (itemId == null || itemId.isBlank() || "minecraft:bucket".equals(itemId)) {
            return Optional.empty();
        }
        ResourceLocation key = ResourceLocation.tryParse(itemId);
        if (key == null) return Optional.empty();
        Optional<Item> itemOpt = BuiltInRegistries.ITEM.getOptional(key);
        if (itemOpt.isEmpty() || itemOpt.get() == Items.AIR) return Optional.empty();
        Item target = itemOpt.get();
        for (Fluid fluid : BuiltInRegistries.FLUID) {
            if (fluid.getBucket() == target && fluid.isSource(fluid.defaultFluidState())) {
                return Optional.of(BuiltInRegistries.FLUID.getKey(fluid).toString());
            }
        }
        return Optional.empty();
    }
}
