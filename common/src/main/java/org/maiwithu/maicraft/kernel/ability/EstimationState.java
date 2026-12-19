// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.kernel.ability;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 估算推演中的变化：前面几步按估算做成以后，背包里大致会多出或少了什么。
 * 只给估算往下推演用，不改真实背包、世界记忆、任务或任何游戏现场；不可变，每加一笔返回新的一份。
 */
public final class EstimationState {

    private static final EstimationState EMPTY = new EstimationState(Map.of());

    /** 物品写法（具体物品 ID，或标签写法）到净变化件数的对应；只记非零的。 */
    private final Map<String, Long> itemChanges;

    private EstimationState(Map<String, Long> itemChanges) {
        this.itemChanges = Map.copyOf(itemChanges);
    }

    public static EstimationState empty() {
        return EMPTY;
    }

    /** 估算里前面某一步会多出几件这种物品（写标签时按标签写法存）。 */
    public EstimationState plus(String itemSpecifier, int count) {
        if (count <= 0) return this;
        Map<String, Long> next = new LinkedHashMap<>(itemChanges);
        // 多个步骤的总件数可能比一张要货单多，合并时不能翻成负数。
        next.merge(itemSpecifier, (long) count, Long::sum);
        return new EstimationState(next);
    }

    /** 前面估算会多出的东西各是多少件；没有时为空。 */
    public Map<String, Long> itemChanges() {
        return itemChanges;
    }

    public long extra(String itemSpecifier) {
        return itemChanges.getOrDefault(itemSpecifier, 0L);
    }
}
