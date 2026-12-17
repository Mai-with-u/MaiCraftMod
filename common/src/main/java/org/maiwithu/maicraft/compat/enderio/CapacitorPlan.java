// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.enderio;

import java.util.Optional;

/**
 * 合金炉投料前的电容检查（纯函数）：没装电容它一动不动，真人会先把电容塞进电容槽。
 * 有电容先装、没有去拿一只基础电容、拿不到就 NEED_ITEM；电容等级只影响容量与耗电速度，
 * 不影响能不能做，装了哪个写进说明。
 */
final class CapacitorPlan {

    /** 电容的着落：先把手上的装进去 / 先去拿一只 / 世界里拿不到按缺东西结束。 */
    enum Path {
        /** 身上有任一电容：投料前先放进电容槽。 */
        INSTALL_FIRST,
        /** 身上没有：按备料去拿一只基础电容（M4）。 */
        OBTAIN,
        /** 拿不到：NEED_ITEM，写明合金炉没装电容不会干活。 */
        NEED_ITEM
    }

    /** 基础电容（M4）的物品 ID：容量与耗电按它的等级起步。类别：游戏事实（EIOItems 注册）。 */
    static final String BASIC_CAPACITOR = "enderio:basic_capacitor";

    private CapacitorPlan() {
    }

    /**
     * 电容怎么有着落：装了就不用管；没装时身上有先装，没有能拿到就去拿，拿不到 NEED_ITEM。
     *
     * @param installed  电容槽里现在有没有电容（服务端读数或开着的界面说的）
     * @param onBody     角色身上现在有没有任一电容
     * @param obtainable 世界里拿不拿得到一只电容（按备料的判断；拿不拿得准由拿到那一步结算）
     */
    static Optional<Path> decide(boolean installed, boolean onBody, boolean obtainable) {
        if (installed) return Optional.empty();
        if (onBody) return Optional.of(Path.INSTALL_FIRST);
        return Optional.of(obtainable ? Path.OBTAIN : Path.NEED_ITEM);
    }

    /** 一条着落的说明：写进投料计划与结果，让人与 LLM 都知道电容这步为什么这样走。 */
    static String noteOf(Path path) {
        return switch (path) {
            case INSTALL_FIRST -> "合金炉电容槽空着：投料前先把手上的电容放进电容槽（等级只影响容量与耗电速度）";
            case OBTAIN -> "合金炉电容槽空着、身上也没有：先去拿一只基础电容（enderio:basic_capacitor）";
            case NEED_ITEM -> "合金炉没装电容不会干活，也拿不到电容";
        };
    }
}
