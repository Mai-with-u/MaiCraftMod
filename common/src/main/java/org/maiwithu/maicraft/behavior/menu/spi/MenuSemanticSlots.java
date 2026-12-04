// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.menu.spi;

import java.util.List;

/**
 * 机器界面的语义槽位查询：按语义槽名（UPGRADE、STORAGE_CELL 这类模组槽位语义）列界面槽位号。
 * 查询由联动模组实现（要处理网络工具箱动态插槽这类偏移），放取物品的公共流程在 SemanticSlotSwapAction 一份里。
 */
public interface MenuSemanticSlots {

    /** 列某类语义槽的界面槽位号，按界面顺序；没有该类槽给空表。 */
    List<Integer> slotsOf(String semanticId);
}
