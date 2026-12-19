// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.advancedae;

import java.util.List;

import org.maiwithu.maicraft.ability.machine.spi.MachineRole;
import org.maiwithu.maicraft.compat.MachineCatalogEntry;

/**
 * 高级 AE（AdvancedAE）当前认得的机器目录：编号就是主方块的注册 ID。
 * 当前登记核心批量加工机器反应仓（advanced_ae:reaction_chamber）。
 */
public final class AdvancedAeMachineCatalog {

    /** 反应仓主方块注册 ID。 */
    public static final String REACTION_CHAMBER = "advanced_ae:reaction_chamber";
    /** 反应仓主菜单注册 ID。 */
    public static final String REACTION_CHAMBER_MENU = "advanced_ae:reaction_chamber";

    private AdvancedAeMachineCatalog() {
    }

    /** 认得的全部高级 AE 机器列表。 */
    public static List<MachineCatalogEntry> kinds() {
        return List.of(new MachineCatalogEntry(REACTION_CHAMBER, "反应仓", MachineRole.PROCESSING,
                List.of(REACTION_CHAMBER)));
    }
}
