// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.experience;

/** 联合代价里可以单独标记为尚未观察到的部分；未知不能被当成零损耗参与训练。 */
public enum CostPart {
    TICKS,
    HP,
    HUNGER,
    WEAR,
    ITEMS
}
