// SPDX-License-Identifier: GPL-3.0-only
/**
 * FTB Ultimine（连锁破坏）的联动：按住 FTB 的连锁键一次挖整条矿脉、整根树干或命中面一片。
 * 联动入口 UltimineCompat 把连锁挖交给登记表当加速挖方；连锁键的按住与松开、形状切换、
 * 服务器发回的选区读写（UltimineControls）、选区与形状的对认（ChainShapes、ChainSite 与其实时读法）
 * 都在包内，只指向入口。装的版本对不上时整个联动停用，挖掘退回逐格。
 *
 * <p>读写接口只用 Minecraft 与 Java 的类型描述要读什么、点什么；直接调用 FTB Ultimine 类的读写实现在 NeoForge 模块里。
 */
package org.maiwithu.maicraft.compat.ultimine;
