// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.farmersdelight;

import java.util.List;

import org.maiwithu.maicraft.ability.machine.spi.MachineRole;
import org.maiwithu.maicraft.compat.MachineCatalogEntry;

/**
 * 农夫乐事里认得的机器：编号是方块的注册 ID。厨锅点开界面投料收餐，
 * 灶台与煎锅没有界面，手持食材右键投料、产物掉在旁边捡。
 */
final class FarmersDelightMachineCatalog {

    private FarmersDelightMachineCatalog() {
    }

    /** 认得的全部机器。 */
    static List<MachineCatalogEntry> kinds() {
        return List.of(new MachineCatalogEntry("farmersdelight:cooking_pot", "农夫乐事厨锅", MachineRole.PROCESSING,
                        List.of("farmersdelight:cooking_pot")),
                new MachineCatalogEntry("farmersdelight:stove", "农夫乐事灶台", MachineRole.PROCESSING,
                        List.of("farmersdelight:stove")),
                new MachineCatalogEntry("farmersdelight:skillet", "农夫乐事煎锅", MachineRole.PROCESSING,
                        List.of("farmersdelight:skillet")));
    }
}
