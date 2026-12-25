// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.spi;

/**
 * 一段挖掘的工具耐久账：照一份报价动手要挖几格，用哪件工具、它撑不撑得下来、撑不住时要现做几把。
 * 磨掉的耐久就是报价里要挖的格数（原版挖一格磨一格），推演账只记这个磨损数与现做把数，
 * 不记「挖完还剩多少」——还剩多少由读的一方拿真身与磨损账换算，几段账合并时磨损与把数各自相加。
 * 只在估算里问、只给推演账往下记账用；动手时以现场为准，不放进报价。
 *
 * @param toolSpecifier 用哪件工具挖（物品 ID）
 * @param blocks        这一段要挖的格数，也就是这一段磨掉的耐久点数
 * @param toMake        耐久不够时要现做几把；够用为 0
 */
public record ToolWear(String toolSpecifier, int blocks, int toMake) {
}
