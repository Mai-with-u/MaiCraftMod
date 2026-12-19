// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.spi;

/**
 * 一段挖掘的工具耐久账：照一份报价动手要挖几格，用哪件工具、它撑不撑得下来；
 * 撑不住时要现做几把、挖完身上那件（含新做的）还剩多少耐久。
 * 只在估算里问、只给推演账往下记账用；动手时以现场为准，不放进报价。
 *
 * @param toolSpecifier 用哪件工具挖（物品 ID）
 * @param blocks        这一段要挖的格数
 * @param toMake        耐久不够时要现做几把；够用为 0
 * @param usesLeftAfter 这一段挖完，身上的工具（不够用的时候算上新做的最后一把）还剩多少耐久
 */
public record ToolWear(String toolSpecifier, int blocks, int toMake, int usesLeftAfter) {
}
