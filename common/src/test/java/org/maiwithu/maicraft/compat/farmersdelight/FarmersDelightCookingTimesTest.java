// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.farmersdelight;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.google.gson.JsonObject;

import org.junit.jupiter.api.Test;

/**
 * 灶台与煎锅烤一份的时长估算：灶台照营火配方的时长，煎锅按它自己的折算公式（折到五分之一，
 * 最低 3 秒），读不到按各方块的默认值；等待周期夹在 2 秒到 1 分钟。
 */
class FarmersDelightCookingTimesTest {

    private static JsonObject withCookingTime(int ticks) {
        JsonObject definition = new JsonObject();
        definition.addProperty("cookingtime", ticks);
        return definition;
    }

    @Test
    void 灶台按配方的cookingtime_读不到按营火默认的10秒() {
        assertEquals(200, FarmersDelightCookingTimes.stoveTicks(withCookingTime(200)));
        assertEquals(600, FarmersDelightCookingTimes.stoveTicks(withCookingTime(600)));
        assertEquals(200, FarmersDelightCookingTimes.stoveTicks(null), "读不到配方按营火默认 200 刻");
        assertEquals(200, FarmersDelightCookingTimes.stoveTicks(new JsonObject()), "定义里没写时长按默认");
    }

    @Test
    void 煎锅折到五分之一_最低3秒_不快过配方原值() {
        assertEquals(120, FarmersDelightCookingTimes.foldForSkillet(600, 0), "30 秒的配方煎锅 6 秒煎好");
        assertEquals(60, FarmersDelightCookingTimes.foldForSkillet(200, 0), "10 秒的配方折出 2 秒，顶到 3 秒下限");
        assertEquals(80, FarmersDelightCookingTimes.foldForSkillet(600, 1), "火焰附加一级折到 4 秒");
        assertEquals(60, FarmersDelightCookingTimes.foldForSkillet(600, 9), "火焰附加折过头时顶回 3 秒下限");
    }

    @Test
    void 煎锅读不到配方按600刻基准折_等待周期夹在2秒到1分钟() {
        assertEquals(120, FarmersDelightCookingTimes.skilletTicks(null));
        assertEquals(120, FarmersDelightCookingTimes.skilletTicks(new JsonObject()));
        assertEquals(120, FarmersDelightCookingTimes.skilletTicks(withCookingTime(600)));
        assertEquals(40, FarmersDelightCookingTimes.stoveTicks(withCookingTime(10)), "太短的夹到 2 秒下限");
        assertEquals(1200, FarmersDelightCookingTimes.stoveTicks(withCookingTime(5000)), "太长的夹到 1 分钟上限");
    }
}
