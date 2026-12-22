// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.experience;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 把不同资源折成刻的补回价格：每点生命、每点饥饿、每点耐久和每件物品补回来各要多少刻。
 * 价格由调用方从已知需求的最低补齐代价或边际补回成本推导，不在经验模块里写死游戏常数。
 */
public record ResourcePrices(double hp, double hunger, double wear, Map<String, Double> items) {

    public ResourcePrices {
        if (!Double.isFinite(hp) || hp < 0 || !Double.isFinite(hunger) || hunger < 0
                || !Double.isFinite(wear) || wear < 0) {
            throw new IllegalArgumentException("补回价格必须有限且非负");
        }
        Map<String, Double> copy = new LinkedHashMap<>();
        if (items != null) {
            for (Map.Entry<String, Double> entry : items.entrySet()) {
                String item = entry.getKey();
                Double price = entry.getValue();
                if (item == null || item.isBlank() || price == null || !Double.isFinite(price) || price < 0) {
                    throw new IllegalArgumentException("物品补回价格必须有限且非负");
                }
                if (price > 0) copy.put(item, price);
            }
        }
        items = Collections.unmodifiableMap(copy);
    }

    /** 只比较时间时所有非时间资源都按零价格处理。 */
    public static ResourcePrices timeOnly() {
        return new ResourcePrices(0, 0, 0, Map.of());
    }

    /** 读取某样物品的补回价格；没给价格按未知零价算，调用方应在可比时才拿它排序。 */
    public double item(String itemId) {
        return items.getOrDefault(itemId, 0.0);
    }
}
