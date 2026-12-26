// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.vanilla;

import java.util.List;

import org.maiwithu.maicraft.ability.machine.spi.MachineRole;
import org.maiwithu.maicraft.compat.MachineCatalogEntry;

/**
 * 原版方块里认得的机器：编号是方块的注册 ID。炉子两类（熔炉、烟熏炉）都是"点开界面投料收产物"的三槽炉子
 * （原料、燃料、产物），行为一样，只是烧的配方类别不同，按同一份机器类型建；
 * 带界面存取容器四类（漏斗、木桶、投掷器、发射器）都是纯存放格子、不加工的方块实体，
 * 投料取物都点开界面搬，按同一份容器机器类型建。
 */
final class VanillaMachineCatalog {

    static final String MOD_ID = "minecraft";

    private VanillaMachineCatalog() {
    }

    /** 认得的炉子。 */
    static List<MachineCatalogEntry> kinds() {
        return List.of(
                new MachineCatalogEntry("minecraft:furnace", "熔炉", MachineRole.PROCESSING,
                        List.of("minecraft:furnace")),
                new MachineCatalogEntry("minecraft:smoker", "烟熏炉", MachineRole.PROCESSING,
                        List.of("minecraft:smoker")));
    }

    /** 认得的带界面存取容器：麦麦的存储工作流会往里放、从里取的方格容器。 */
    static List<MachineCatalogEntry> containerKinds() {
        return List.of(
                new MachineCatalogEntry("minecraft:hopper", "漏斗", MachineRole.LOGISTICS,
                        List.of("minecraft:hopper")),
                new MachineCatalogEntry("minecraft:barrel", "木桶", MachineRole.STORAGE,
                        List.of("minecraft:barrel")),
                new MachineCatalogEntry("minecraft:dropper", "投掷器", MachineRole.LOGISTICS,
                        List.of("minecraft:dropper")),
                new MachineCatalogEntry("minecraft:dispenser", "发射器", MachineRole.LOGISTICS,
                        List.of("minecraft:dispenser")));
    }
}
