// SPDX-License-Identifier: GPL-3.0-only
/**
 * 双端通用纯 {@code Level} 寻路算路内核：在游戏主线程从 {@code Level}、保护区、神圣保护格与动态障碍
 * 采集紧凑只读网格快照，并在快照上执行加权 A* 算路与第一批动作原语展开。
 *
 * <p>本包严禁引用任何客户端类与 Baritone 类，先服务于纯服务端模式寻路驱动，后续亦供客户端切换共用。
 */
package org.maiwithu.maicraft.behavior.navigation.engine;
