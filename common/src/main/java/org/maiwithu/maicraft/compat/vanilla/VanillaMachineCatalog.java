// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.vanilla;

import java.util.List;

import org.maiwithu.maicraft.ability.machine.spi.MachineRole;
import org.maiwithu.maicraft.compat.MachineCatalogEntry;

/**
 * 原版方块里认得的机器：编号是方块的注册 ID。熔炉与烟熏炉都是"点开界面投料收产物"的三槽炉子
 * （原料、燃料、产物），行为一样，只是烧的配方类别不同，按同一份机器类型建。
 */
final class VanillaMachineCatalog {

    static final String MOD_ID = "minecraft";

    private VanillaMachineCatalog() {
    }

    /** 认得的全部机器。 */
    static List<MachineCatalogEntry> kinds() {
        return List.of(
                new MachineCatalogEntry("minecraft:furnace", "熔炉", MachineRole.PROCESSING,
                        List.of("minecraft:furnace")),
                new MachineCatalogEntry("minecraft:smoker", "烟熏炉", MachineRole.PROCESSING,
                        List.of("minecraft:smoker")));
    }
}
