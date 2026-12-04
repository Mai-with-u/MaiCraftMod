// SPDX-License-Identifier: GPL-3.0-only
/**
 * 联动模组：为第三方模组（Create、AE2、精妙背包……）写的适配，每个模组一个子包，只实现玩家行为层或能力定义的 spi 接口。
 *
 * <p>包根做两件事。一是联动接线件：联动入口 CompatModule、支持的模组 SupportedMod（联动清单的一行）、
 * 验证过的版本范围 VerifiedVersions、联动登记表 CompatRegistry（各途径一个登记槽 Slot）、
 * 以及模组接口对不上时的异常 ModApiMismatch。二是停用降级层：模组停用或接口对不上时，
 * 各途径的包装类照常接调用方、交 DegradedAnswer 给的"用不了"回答，联动交出的动作经 CompatAction 包一层
 * 按"不支持"如实收场，装错版本不让调用方的任务以内部错误收场。
 *
 * <p>跨模组通用的玩家动作（备手走近再点、按序几步、界面投料）与"上次看到的库存隔一阵就算没看过"
 * 的时效记账都写在玩家行为层，几个模组子包用同一份；只跟着某一个模组走的读法与动作由那个模组的子包自己收住，不留在包根。
 * 启动时按联动清单逐行检查，装了且版本在范围内才登记；联动包之间互不依赖，也不依赖能力的内部包。
 * 直接调用模组类的读写实现不在这里，在 NeoForge 模块里；这里只用 Minecraft 与 Java 的类型描述要读什么、点什么。
 */
package org.maiwithu.maicraft.compat;
