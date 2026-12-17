// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.farmersdelight;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * 农夫乐事灶台与煎锅烤一份东西要多久，投料前估出来给调用方排等待：
 * 两样都是营火配方（配方定义里 cookingtime 字段），灶台照配方原值烤；
 * 煎锅烤得快——配方时长折到五分之一再按火焰附加加速，但最快不低于 3 秒。
 * 纯函数，不动手；读不到配方时长时按各方块的默认值折算。
 */
final class FarmersDelightCookingTimes {

    /** 灶台按营火配方的默认时长烤：原版营火配方默认 200 刻（10 秒）。类别：游戏事实（原版营火配方默认值）。 */
    private static final int STOVE_DEFAULT_TICKS = 200;
    /**
     * 煎锅没读到配方时长时按 600 刻（30 秒）的基准折算。类别：游戏事实
     * （SkilletBlock.getSkilletCookingTime 对非正时长取 600）。
     */
    private static final int SKILLET_FALLBACK_TICKS = 600;
    /** 煎锅把配方时长折到五分之一，火焰附加每级再多降 5%。类别：游戏事实（SkilletBlock 的折算公式）。 */
    private static final float SKILLET_TIME_FACTOR = 0.2F;
    private static final float SKILLET_FIRE_ASPECT_STEP = 0.05F;
    /** 煎锅折得再快也不低于 60 刻（3 秒）。类别：游戏事实（SkilletBlock.MINIMUM_COOKING_TIME）。 */
    private static final int SKILLET_MINIMUM_TICKS = 60;

    private FarmersDelightCookingTimes() {
    }

    /** 灶台烤一份要几刻：配方定义里写了 cookingtime 就按它，读不到按营火默认的 10 秒。 */
    static int stoveTicks(JsonObject recipeDefinition) {
        int ticks = cookingTimeOf(recipeDefinition, STOVE_DEFAULT_TICKS);
        return clampWait(ticks);
    }

    /** 煎锅煎一份要几刻：按煎锅自己的折算公式算出实值（不带火焰附加，投料时才知道），再夹进等待范围。 */
    static int skilletTicks(JsonObject recipeDefinition) {
        int original = cookingTimeOf(recipeDefinition, SKILLET_FALLBACK_TICKS);
        return clampWait(foldForSkillet(original, 0));
    }

    /** 煎锅的折算：30 秒基准折到五分之一，火焰附加每级再降 5%，最低 3 秒、不快过配方原值。 */
    static int foldForSkillet(int originalCookingTime, int fireAspectLevel) {
        int original = originalCookingTime > 0 ? originalCookingTime : SKILLET_FALLBACK_TICKS;
        int seconds = original / 20;
        float factor = SKILLET_TIME_FACTOR - fireAspectLevel * SKILLET_FIRE_ASPECT_STEP;
        int result = (int) (seconds * factor) * 20;
        return Math.max(SKILLET_MINIMUM_TICKS, Math.min(result, original));
    }

    /** 配方定义里一次加工要几刻；没写或不是正数时给调用方的默认值。 */
    private static int cookingTimeOf(JsonObject recipeDefinition, int fallbackTicks) {
        if (recipeDefinition == null) return fallbackTicks;
        JsonElement value = recipeDefinition.get("cookingtime");
        if (value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber()
                && value.getAsInt() > 0) {
            return value.getAsInt();
        }
        return fallbackTicks;
    }

    /** 等待周期夹在 2 秒到 1 分钟之间：短了走过去还没出锅，长了直播里不该干站一分钟。 */
    private static int clampWait(int ticks) {
        return Math.max(40, Math.min(ticks, 20 * 60));
    }
}
