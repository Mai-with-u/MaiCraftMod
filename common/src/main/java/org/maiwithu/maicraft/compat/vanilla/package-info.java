// SPDX-License-Identifier: GPL-3.0-only
/**
 * 原版方块自带的机器（熔炉、烟熏炉）：不依赖任何模组，代码只用 Minecraft 本身的类型，
 * 所以整个包都在 common 里，不用像模组机器那样分读写实现。
 *
 * <p>机器能力只认机器类型接口，机器类型的登记口在联动登记表里；原版机器不挂哪个模组、
 * 也没有装没装的检查，由登记表装载联动清单之后始终登记（见 CompatRegistry 的原版登记一段）。
 */
package org.maiwithu.maicraft.compat.vanilla;
