// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.spi;

import java.util.List;
import java.util.Locale;

import org.maiwithu.maicraft.behavior.acquire.field.DropsFrom;

/**
 * 一次拿东西的请求：要什么、要多少、拿来做什么。
 *
 * <p>数量统一是"这次要多拿几件"，不是背包里已有的总数；缺多少由引擎按身上的重新清点算。
 * 用途是一句给人看的标签，例如"施工备料""烧炼的燃料"：腾背包时它跟着写进丢弃备注，
 * 结果里 LLM 靠它知道这些东西是为什么拿的。内部来源（工具、原料、燃料）再发请求时也带用途。
 *
 * @param wanted  想要的东西（一种物品或一个标签）
 * @param count   这次要多拿几件，至少为 1
 * @param purpose 用途标签，例如"施工备料"
 * @param prefer  倾向用的材料（物品 ID 或 # 标签）：几种做法都行时用到它们的排前面，沿配方链往下传；没有为空
 * @param recipe  点名的配方注册 ID：给了就只按这一条做，缺料时按它报缺什么，不换别的做法（硬选择）；
 *                内部来源备料的里层请求不带它；没有为空串
 * @param dropsFrom 掉落线索：LLM 说这样东西从哪些方块挖得到、从哪些生物打得到，采掘与狩猎把它并进原版对照；
 *                  只管这一样东西，来源备料时发的里层请求不带它；没有为 {@link DropsFrom#NONE}
 * @param foodReport 饿急弄吃的的通报：饱食度到危险线的那一次请求带上，从不是自己放的箱子里拿到现成口粮时
 *                   通报发起的一方（只拿刚好够的件数）；和掉落线索一样只管这一样东西，
 *                   来源备料时发的里层请求不带它；平时为 {@link StarvingFoodReport#NONE}
 */
public record ItemRequest(WantedItem wanted, int count, String purpose, List<String> prefer, String recipe,
        DropsFrom dropsFrom, StarvingFoodReport foodReport) {

    public ItemRequest {
        if (wanted == null) throw new IllegalArgumentException("请求里必须有想要的东西");
        if (count < 1) throw new IllegalArgumentException("要拿的数量至少为 1：" + count);
        if (purpose == null || purpose.isBlank()) throw new IllegalArgumentException("请求必须带用途标签");
        prefer = prefer == null ? List.of() : List.copyOf(prefer);
        // 点名的配方统一小写、去空白；没点（空串）与点错的区分交给配方来源答，这里只管形状。
        recipe = recipe == null ? "" : recipe.strip().toLowerCase(Locale.ROOT);
        dropsFrom = dropsFrom == null ? DropsFrom.NONE : dropsFrom;
        foodReport = foodReport == null ? StarvingFoodReport.NONE : foodReport;
    }

    /** 不带饿急通报的请求：除了饿急了弄口粮，拿东西都是这一种。 */
    public ItemRequest(WantedItem wanted, int count, String purpose, List<String> prefer, DropsFrom dropsFrom) {
        this(wanted, count, purpose, prefer, "", dropsFrom, StarvingFoodReport.NONE);
    }

    /** 没有掉落线索的请求：来源备料时的里层请求都是这种。 */
    public ItemRequest(WantedItem wanted, int count, String purpose, List<String> prefer) {
        this(wanted, count, purpose, prefer, DropsFrom.NONE);
    }

    /** 点名按某条配方做的请求：obtain 的 recipe 参数走它；配方由合成来源按硬选择消费。 */
    public ItemRequest(WantedItem wanted, int count, String purpose, List<String> prefer, String recipe) {
        this(wanted, count, purpose, prefer, recipe, DropsFrom.NONE, StarvingFoodReport.NONE);
    }

    /** 没有材料倾向的请求。 */
    public ItemRequest(WantedItem wanted, int count, String purpose) {
        this(wanted, count, purpose, List.of());
    }

    /** 这次点名了按某条配方做：配方来源按它走硬选择，不排序也不给备选。 */
    public boolean designatesRecipe() {
        return !recipe.isEmpty();
    }

    /** 同样要的东西，只要这么几件：还缺多少就问多少，用途、倾向、点名配方、掉落线索、饿急通报都不变。 */
    public ItemRequest just(int fewerCount) {
        return new ItemRequest(wanted, fewerCount, purpose, prefer, recipe, dropsFrom, foodReport);
    }

    /** 同一个请求，换一份饿急通报：挑中一只不是自己放的箱子时绑上那只，从自己放的箱子里拿时去掉通报。 */
    public ItemRequest withFoodReport(StarvingFoodReport report) {
        return new ItemRequest(wanted, count, purpose, prefer, recipe, dropsFrom, report);
    }
}
