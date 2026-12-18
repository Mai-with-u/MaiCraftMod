// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.enderio;

import java.util.Optional;

/**
 * 合金炉一个加工周期要等多久的估算（纯函数）：合金配方按配方能量除以机器每刻耗电，
 * 熔炼按每件 1500 µI 乘投入件数；钳在 2 秒到 1 分钟之间，能量或耗电读不到按 10 秒。
 */
final class AlloySmelterCycleEstimate {

    /** 估算不出来时的兜底等待秒数。 */
    static final int DEFAULT_SECONDS = 10;
    /** 钳制下界（秒）：太短的话第一眼回头看根本还没出。 */
    static final int MIN_SECONDS = 2;
    /** 钳制上界（秒）：再大的炉子一批也不会超过一分钟。 */
    static final int MAX_SECONDS = 60;
    /** 原版熔炼一件的耗能（µI）。F 游戏事实，来源：EnderIO 配置默认值 vanillaItemEnergy（EnergyConfig）。 */
    static final long SMELTING_ENERGY_PER_ITEM_UI = 1_500;

    private AlloySmelterCycleEstimate() {
    }

    /**
     * 估算一个加工周期的秒数，向上取整。
     *
     * @param recipeEnergyUi    合金配方的能量字段（µI）；熔炼配方不读它，给空就行
     * @param smeltingRecipe    是不是熔炼条目（产出随投入件数放大）
     * @param itemCount         这次投进去的总件数（熔炼按它放大）
     * @param energyUsePerTick  机器每刻耗电（µI/t，按电容等级缩放）；读不到给空
     */
    static int seconds(Optional<Long> recipeEnergyUi, boolean smeltingRecipe, int itemCount,
            Optional<Integer> energyUsePerTick) {
        int use = energyUsePerTick.orElse(0);
        if (use <= 0) return DEFAULT_SECONDS;
        Long energy;
        if (smeltingRecipe) {
            energy = (long) Math.max(1, itemCount) * SMELTING_ENERGY_PER_ITEM_UI;
        } else {
            energy = recipeEnergyUi.orElse(null);
        }
        if (energy == null || energy <= 0) return DEFAULT_SECONDS;
        long whole = (energy + use - 1) / use;
        return (int) Math.max(MIN_SECONDS, Math.min(MAX_SECONDS, whole));
    }
}
