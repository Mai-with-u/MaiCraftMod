// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Block;

/**
 * 方块注册 ID 换成方块对象：联动模组的机器认领哪些方块，登记时写的是
 * "minecraft:furnace" 这样的注册 ID，进世界认方块前要先换成 Block 对象。
 * 注册表里没有的（这个版本里去掉了、ID 拼错了）不算进来，不让一个坏 ID 弄空整份认领。
 */
public final class BlockIds {

    private BlockIds() {}

    /** 注册 ID 列表换成方块对象的集合；注册表里没有的不算进来。 */
    public static Set<Block> blocksOf(List<String> ids) {
        Set<Block> blocks = new HashSet<>();
        for (String id : ids) {
            ResourceLocation key = ResourceLocation.tryParse(id);
            if (key != null) BuiltInRegistries.BLOCK.getOptional(key).ifPresent(blocks::add);
        }
        return Set.copyOf(blocks);
    }
}
