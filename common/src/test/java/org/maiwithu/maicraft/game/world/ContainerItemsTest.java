// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.world;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** 容器类物品的判据：桶一族按 ID 认，自带容器组件的按组件认；普通的材料与工具不算。 */
class ContainerItemsTest {

    @BeforeAll
    static void 引导注册表() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void 桶一族按ID认_原版与模组的都算() {
        assertTrue(ContainerItems.isContainerItem("minecraft:bucket"));
        assertTrue(ContainerItems.isContainerItem("minecraft:lava_bucket"));
        assertTrue(ContainerItems.isContainerItem("somesmod:creative_fluid_bucket"));
        // 大小写与游戏读 ID 的规矩一样。
        assertTrue(ContainerItems.isContainerItem("Minecraft:Bucket"));
    }

    @Test
    void 自带容器组件的物品按组件认() {
        assertTrue(ContainerItems.isContainerItem(new ItemStack(Items.SHULKER_BOX)), "潜影盒自带容器组件");
        assertFalse(ContainerItems.isContainerItem(new ItemStack(Items.IRON_INGOT)));
        assertFalse(ContainerItems.isContainerItem(ItemStack.EMPTY));
    }

    @Test
    void 普通物品与不认识的ID不算_空输入不算() {
        assertFalse(ContainerItems.isContainerItem("minecraft:iron_ingot"));
        assertFalse(ContainerItems.isContainerItem("minecraft:iron_pickaxe"));
        assertFalse(ContainerItems.isContainerItem("test:unknown_ingot"), "注册表里查不到的按不是算");
        assertFalse(ContainerItems.isContainerItem((String) null));
        assertFalse(ContainerItems.isContainerItem("  "));
    }
}
