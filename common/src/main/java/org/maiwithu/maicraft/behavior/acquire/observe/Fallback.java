// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.observe;

/**
 * 划掉或走空的来源：名字之外，带失败发生在哪一格与失败种类。
 * 位置拿得到就记（走不到的箱子有坐标），拿不到就留空串，不编；
 * 种类区分"打开看了确认一件都没有"（empty_chest）、"目标已经不在那一格"（target_gone 这类问题的种类）
 * 和"动手时现场对不上、接不下这次执行"（stale_offer），它们是不同的失败，回放分开算。
 *
 * @param source 来源的名字
 * @param at     失败发生的位置（x,y,z@维度）；拿不到为空串
 * @param kind   失败种类：empty_chest、问题种类的小写名，或 stale_offer
 */
public record Fallback(String source, String at, String kind) {

    public Fallback {
        source = source == null ? "" : source;
        at = at == null ? "" : at;
        kind = kind == null ? "" : kind;
    }
}
