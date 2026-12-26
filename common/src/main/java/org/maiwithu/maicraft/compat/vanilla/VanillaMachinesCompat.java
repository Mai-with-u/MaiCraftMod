// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.vanilla;

import org.maiwithu.maicraft.compat.CompatModule;
import org.maiwithu.maicraft.compat.CompatRegistry;

/**
 * 原版机器的登记入口。原版不是模组，也用不着装没装、版本对不对的检查；
 * 走联动入口这一层只是让机器类型与别的机器走同一条登记口，由登记表包好同一层。
 */
public final class VanillaMachinesCompat extends CompatModule {

    private VanillaMachinesCompat() {
        super(VanillaMachineCatalog.MOD_ID, "原版");
    }

    /** 登记表装载联动清单之后建这一份并调用；见 CompatRegistry 的原版登记一段。 */
    public static VanillaMachinesCompat create() {
        return new VanillaMachinesCompat();
    }

    @Override public void contribute(CompatRegistry registry) {
        // 熔炉与烟熏炉行为一样，各自按自己的目录条目登记，machine_inspect 里就是两台不同的机器。
        for (var kind : VanillaMachineCatalog.kinds()) {
            registry.machineType(this, services -> new VanillaMachineType(kind, services));
        }
        // 漏斗、木桶、投掷器、发射器都是点开界面放取的存取容器，各按自己的目录条目登记成一台。
        for (var kind : VanillaMachineCatalog.containerKinds()) {
            registry.machineType(this, services -> new VanillaContainerType(kind, services));
        }
    }
}
