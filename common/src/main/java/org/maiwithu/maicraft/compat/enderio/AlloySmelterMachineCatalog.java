// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.enderio;

import java.util.List;

import org.maiwithu.maicraft.ability.machine.spi.MachineRole;
import org.maiwithu.maicraft.compat.MachineCatalogEntry;

/**
 * EnderIO 里认得的机器：编号是方块的注册 ID。一期只有合金炉一种；
 * 斯特林发电机、能量导线与其余机器不在这份清单里。
 */
final class AlloySmelterMachineCatalog {

    private AlloySmelterMachineCatalog() {
    }

    /** 认得的全部机器。 */
    static List<MachineCatalogEntry> kinds() {
        return List.of(new MachineCatalogEntry("enderio:alloy_smelter", "EnderIO 合金炉", MachineRole.PROCESSING,
                List.of("enderio:alloy_smelter")));
    }
}
