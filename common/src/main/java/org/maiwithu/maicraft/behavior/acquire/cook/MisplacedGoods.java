// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.cook;

import java.util.function.Predicate;

import net.minecraft.world.item.ItemStack;

import org.maiwithu.maicraft.behavior.menu.SlotSnapshot;

/**
 * 收尾时炉格里的错位判断：这一趟装过东西的炉子，投入口或产出格里却是配方以外的东西——
 * 多半是投料途中槽位被换上了别的。给一句如实说明交给发起任务；没装过东西的炉子里是别人的东西，
 * 归"正忙换炉子"管，不在这里报。纯函数。
 */
final class MisplacedGoods {

    private MisplacedGoods() {
    }

    /**
     * 炉格里有没有错位的陌生物品：投入口不是这次的原料、或产出格不是这次配方的成品，给一句说明；都没有为 null。
     *
     * @param oursInside   这一趟往这台炉子里装没装过东西（没装过就不归错位管）
     * @param ingredient   这个物品是不是这次配方的原料
     * @param result       这个物品是不是这次配方的成品
     */
    static String report(boolean oursInside, SlotSnapshot input, SlotSnapshot output,
            Predicate<ItemStack> ingredient, Predicate<ItemStack> result) {
        if (!oursInside) return null;
        if (!input.isEmpty() && !ingredient.test(input.stack())) {
            return "投入口里出现了" + input.stack().getHoverName().getString()
                    + "，不是这次要烧的原料——投料途中可能错位，装进去的东西被换掉了；没有动它";
        }
        if (!output.isEmpty() && !result.test(output.stack())) {
            return "产出格里放着" + output.stack().getHoverName().getString()
                    + "，不是这次配方的成品；没有动它";
        }
        return null;
    }
}
