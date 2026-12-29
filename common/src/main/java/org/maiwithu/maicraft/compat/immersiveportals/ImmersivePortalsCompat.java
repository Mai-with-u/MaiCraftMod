// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.immersiveportals;

import java.util.List;

import org.maiwithu.maicraft.behavior.travel.spi.NetherPortalSight;
import org.maiwithu.maicraft.compat.CompatModule;
import org.maiwithu.maicraft.compat.CompatRegistry;
import org.maiwithu.maicraft.compat.ModApiMismatch;

/** 沉浸式传送门只提供角色所在世界的门面，走路和点火仍由出行处理。 */
public final class ImmersivePortalsCompat extends CompatModule {
    public static final String MOD_ID = "ip_aeronautics";
    private final NetherPortalSight sight;

    public ImmersivePortalsCompat(NetherPortalSight sight) {
        super(MOD_ID, "沉浸式传送门");
        this.sight = sight;
    }

    @Override
    public void contribute(CompatRegistry registry) {
        registry.netherPortals((player, center, radius) -> {
            // 接口不匹配时保留原版门的读取，不能把陌生占位格当成可走的入口。
            if (!active()) return List.of();
            try {
                return call("看下界门", () -> sight.look(player, center, radius));
            } catch (ModApiMismatch mismatch) {
                return List.of();
            }
        });
    }
}
