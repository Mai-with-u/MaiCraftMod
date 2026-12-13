// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.world;

import java.util.Locale;

import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.ItemStack;

/**
 * 一件物品本身是不是装东西的容器（容器类物品）：桶一族倒完流体空桶会留下，物品自带容器组件的
 * （潜影盒这类能装着内容的，挂 DataComponents.CONTAINER）装着东西。判据是物品的通用属性，
 * 不给哪一种桶开特例。容器类物品投进机器后，空容器会留在机器的槽里占位，这一笔去向要写进任务结果；
 * 机器投料与 use 的摘要共用这一份判据。
 */
public final class ContainerItems {

    private ContainerItems() {}

    /** 这件物品是容器类物品吗：注册 ID 是桶一族；给物品 ID，空与不是桶的按不是算。 */
    public static boolean isContainerItem(String itemId) {
        return isBucketId(itemId);
    }

    /** 这堆东西是容器类物品吗：自带容器组件（潜影盒这类），或是桶一族；空的一律不是。 */
    public static boolean isContainerItem(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return false;
        if (stack.has(DataComponents.CONTAINER)) return true;
        return isBucketId(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
    }

    // ID 认桶一族：空桶 minecraft:bucket，或任何 _bucket 结尾的满桶（水桶、岩浆桶、模组的桶）。
    // 组件判不出桶：桶的"用完留空桶"写在物品代码里，1.21.1 的物品组件表上看不出来，只有 ID 这条兜底。
    private static boolean isBucketId(String itemId) {
        if (itemId == null || itemId.isBlank()) return false;
        String path = itemId.toLowerCase(Locale.ROOT).trim();
        int colon = path.indexOf(':');
        if (colon >= 0) path = path.substring(colon + 1);
        return path.equals("bucket") || path.endsWith("_bucket");
    }
}
