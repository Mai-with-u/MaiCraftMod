// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.enchant;

import java.util.List;

import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.ItemStack;

import org.maiwithu.maicraft.behavior.menu.SlotSnapshot;
import org.maiwithu.maicraft.kernel.result.Problem;

/** 铁砧同步的结果与费用。用游戏给出的成品判断，附魔冲突、惩罚和创造模式都不在这里重算。 */
record AnvilQuote(SlotSnapshot product, int cost, int levels, boolean creative) {

    boolean matches(AnvilQuote other) {
        return other != null && cost == other.cost && levels == other.levels && creative == other.creative
                && ItemStack.matches(product.stack(), other.product.stack());
    }

    boolean named(String name) {
        var custom = product.stack().get(DataComponents.CUSTOM_NAME);
        return custom != null && custom.getString().equals(name);
    }

    /** 给出的名字要对得上；只打书时也不能抹掉已有名字。 */
    boolean ready(AnvilInput input) {
        if (cost <= 0 || product.count() != 1 || !product.stack().is(input.left().stack().getItem())) return false;
        if (input.name() != null && !named(input.name())) return false;
        var oldName = input.left().stack().get(DataComponents.CUSTOM_NAME);
        if (input.name() == null && oldName != null && !named(oldName.getString())) return false;
        return input.book().isEmpty() || !ItemFacts.of(product.stack()).enchantmentLines()
                .equals(ItemFacts.of(input.left().stack()).enchantmentLines());
    }

    /** 只看报价不要求等级足够，获准取出才核对预算与实际可用等级。 */
    Problem refusal(Integer limit) {
        if (limit == null) return null;
        if (cost > limit) return Problem.of(Problem.Kind.NEED_APPROVAL,
                "铁砧报价 " + cost + " 级，超过上限 " + limit + " 级，未取出");
        if (!creative && cost > levels) return Problem.of(Problem.Kind.NEED_ITEM,
                "铁砧需要 " + cost + " 级，当前 " + levels + " 级，未取出");
        return null;
    }

    int carried(List<SlotSnapshot> slots) {
        return slots.stream().filter(product::sameIdentity).mapToInt(SlotSnapshot::count).sum();
    }

    boolean settled(AnvilQuote now, int before, List<SlotSnapshot> bag) {
        // 铁砧先清空工作槽，背包和经验可能晚几刻才到，两边都对上才承认已取到。
        return now != null && now.product.isEmpty() && carried(bag) == before + 1
                && now.levels == levels - spent();
    }

    int spent() {
        return creative ? 0 : cost;
    }

    static String describe(ItemStack stack) {
        ItemFacts facts = ItemFacts.of(stack);
        return stack.getHoverName().getString() + "（" + facts.itemId() + "）"
                + String.join("、", facts.enchantmentLines());
    }
}
