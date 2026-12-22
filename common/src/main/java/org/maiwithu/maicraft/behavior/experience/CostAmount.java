// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.experience;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 一次动作已经确认的联合代价：角色被占用的刻、生命点、饥饿点、工具耐久点，以及按物品写法记的净耗件数。
 * 同一笔观测的时间和损耗装在同一个对象里，预测时不能分别抽签拼出没有发生过的组合。
 */
public record CostAmount(double ticks, double hp, double hunger, double wear, Map<String, Double> items) {

    public CostAmount {
        if (!Double.isFinite(ticks) || ticks < 0 || !Double.isFinite(hp) || hp < 0
                || !Double.isFinite(hunger) || hunger < 0 || !Double.isFinite(wear) || wear < 0) {
            throw new IllegalArgumentException("代价必须有限且非负");
        }
        Map<String, Double> copy = new LinkedHashMap<>();
        if (items != null) {
            for (Map.Entry<String, Double> entry : items.entrySet()) {
                String item = entry.getKey();
                Double amount = entry.getValue();
                if (item == null || item.isBlank() || amount == null || !Double.isFinite(amount) || amount < 0) {
                    throw new IllegalArgumentException("物品净耗必须有限且非负");
                }
                if (amount > 0) copy.put(item, amount);
            }
        }
        items = Collections.unmodifiableMap(copy);
    }

    /** 没有任何代价。 */
    public static CostAmount zero() {
        return new CostAmount(0, 0, 0, 0, Map.of());
    }

    /** 只记耗时、没有其他已确认损耗的代价。 */
    public static CostAmount time(double ticks) {
        return new CostAmount(ticks, 0, 0, 0, Map.of());
    }

    /** 两份普适代价相加，物品净耗按物品写法合并。 */
    public CostAmount plus(CostAmount other) {
        Map<String, Double> merged = new LinkedHashMap<>(items);
        for (Map.Entry<String, Double> entry : other.items.entrySet()) {
            merged.merge(entry.getKey(), entry.getValue(), Double::sum);
        }
        return new CostAmount(ticks + other.ticks, hp + other.hp, hunger + other.hunger,
                wear + other.wear, merged);
    }

    /** 只替换时间项的同一个代价向量；成功耗时按规模缩放时保留损耗与结局的联合关系。 */
    public CostAmount withTicks(double newTicks) {
        return new CostAmount(newTicks, hp, hunger, wear, items);
    }

    /** 按调用方给出的补回价格折算成刻；时间本身按 1 刻计。 */
    public double value(ResourcePrices prices) {
        double total = ticks + hp * prices.hp() + hunger * prices.hunger() + wear * prices.wear();
        for (Map.Entry<String, Double> entry : items.entrySet()) {
            total += entry.getValue() * prices.item(entry.getKey());
        }
        return total;
    }
}
