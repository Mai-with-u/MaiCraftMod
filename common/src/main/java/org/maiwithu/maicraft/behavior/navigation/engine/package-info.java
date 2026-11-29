// SPDX-License-Identifier: GPL-3.0-only
/**
 * 双端通用纯 {@code Level} 寻路算路内核与驱动：在游戏主线程从 {@code Level}、保护区、神圣保护格
 * 与动态障碍采集紧凑只读网格快照，在有界后台算路池中执行加权 A* 算路与第一批动作原语展开，
 * 并由 {@code ServerWalkDriver} 逐刻驱动角色移动、交互开门、许可内挖掘与垫块脱困。
 *
 * <p>本包严禁引用任何客户端类、服务端实现类与 Baritone 类，先服务于纯服务端模式，后续亦供客户端驱动共用。
 */
package org.maiwithu.maicraft.behavior.navigation.engine;
