// SPDX-License-Identifier: GPL-3.0-only
/**
 * Sable（物理结构）的联动：飞艇、船、车这类会动的方块结构。角色能观察结构（领 s#、看名字与动没动、
 * 数方块与座位、认出载具）、把结构的逐格碰撞当寻路障碍（自己站着的那艘不当墙）、乘结构出行与上下结构、
 * 在结构上施工、组装与拆回、看装在结构上的相机，也能问服务端一个结构的受力来决定配重。
 *
 * <p>联动入口 SableCompat 把各途径交给登记表。逐格读一艘船很贵：读一次按地块坐标记下（StructureScans），
 * 换位姿只换算不重读，结构相关的读法（观察、几何、点击、挖、放置、工地）都在这份共享的扫描记事本上。
 * 出行与驾驶按载具形态分工：飞艇（AirshipPilot 与装稳定器的 StabilizedPilot）、固定翼（FixedWingPilot）、
 * 车与船（GroundPilot）、用逐字打字遥控器或舵轮这类控制件开载具（TypewriterDriver），上下结构与船上走的步子（DeckSegment）共用；
 * 落点挑选、受力换算、蜂蜜胶补胶这些纯函数算在起飞与组装之前。其余创建登记、操控、开关细节都是包内私件，只指向入口。
 *
 * <p>读写接口只用 Minecraft 与 Java 的类型描述要读什么、点什么；直接调用 Sable 类的读写实现在 NeoForge 模块里。
 */
package org.maiwithu.maicraft.compat.sable;
