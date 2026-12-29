// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.immersiveportals;

import java.util.HashSet;
import java.util.List;

import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;

import org.maiwithu.maicraft.behavior.navigation.spi.MovingStructure;
import org.maiwithu.maicraft.behavior.travel.spi.PortalFace;
import org.maiwithu.maicraft.behavior.travel.spi.NetherPortalSight;
import org.maiwithu.maicraft.compat.CompatModule;
import org.maiwithu.maicraft.compat.CompatRegistry;
import org.maiwithu.maicraft.compat.ModApiMismatch;

/** 沉浸式传送门只提供角色所在世界的门面，走路和点火仍由出行处理。 */
public final class ImmersivePortalsCompat extends CompatModule {
    public static final String MOD_ID = "ip_aeronautics";
    private final NetherPortalSight sight;

    private final PortalFace.Sight faces;

    public ImmersivePortalsCompat(NetherPortalSight sight, PortalFace.Sight faces) {
        super(MOD_ID, "沉浸式传送门");
        this.sight = sight;
        this.faces = faces;
    }

    @Override
    public void contribute(CompatRegistry registry) {
        PortalFace.Sight ordinary = new PortalFace.Sight() {
            @Override public boolean available() { return active(); }

            @Override public List<PortalFace> read(Player player, AABB area) {
                // 联动失效时停止报路，也保留已经记住的门。
                if (!active()) return List.of();
                try {
                    return call("看普通传送门", () -> faces.read(player, area));
                } catch (ModApiMismatch mismatch) {
                    return List.of();
                }
            }
        };
        registry.portalFaces(ordinary);
        // 两套寻路都读同一份障碍。正反两面同在一处，只挡一次；穿门动作自己按键，不撤销避让。
        registry.obstacleSource(this, (level, player, area, sink) -> {
            var seen = new HashSet<AABB>();
            for (PortalFace face : ordinary.read(player, area)) {
                if (seen.add(face.bounds())) {
                    sink.add(new MovingStructure("portal/" + face.id(), face.obstacles(), face.bounds(),
                            true, new MovingStructure.Motion.Still(), null, false));
                }
            }
        });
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
