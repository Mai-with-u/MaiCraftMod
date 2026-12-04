// SPDX-License-Identifier: GPL-3.0-only
/**
 * 机械动力：喷气背包（Create Jetpack）的联动：喷气背包当一种出行方式（via=jetpack，飞到能落脚的平台），
 * 意外往下掉时开悬停刹住（比放水桶先问）。联动入口 CreateJetpackCompat 把这两样交给登记表；
 * 读开关与燃料、拨开关（SwitchesTo）、悬停刹坠、到落点正上方关背包快落再开一下缓冲（FastDrop）、
 * 走路或起飞前的备手（JetpackStow）都在包内，每一下读写都经联动入口包一层。
 *
 * <p>读写接口只用 Minecraft 与 Java 的类型描述要读什么、点什么；直接调用模组类的读写实现在 NeoForge 模块里。
 */
package org.maiwithu.maicraft.compat.createjetpack;
