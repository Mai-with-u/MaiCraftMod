// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.neoforge.compat.immersiveportals;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import org.maiwithu.maicraft.behavior.travel.spi.PortalFace;

import qouteall.imm_ptl.core.portal.Portal;
import qouteall.imm_ptl.core.portal.shape.RectangularPortalShape;

/** Portal Wand 的普通门没有占位方块。读取实体两侧的实际坐标和朝向，保留缩放门供步行避让。 */
public final class PortalEntities implements PortalFace.Sight {
    @Override public List<PortalFace> read(Player player, AABB area) {
        List<PortalFace> faces = new ArrayList<>();
        for (Portal portal : player.level().getEntitiesOfClass(Portal.class, area)) {
            // 下界门有自己的门格和穿门动作。这里只读普通门，不把镜面、装饰或禁止此人进入的门当捷径。
            if (portal.getType() != Portal.ENTITY_TYPE || portal.getDestDim() == null
                    || !portal.canTeleportEntity(player)) continue;
            AABB bounds = portal.getThinBoundingBox();
            Vec3 entrance = new Vec3(portal.getX(), bounds.minY, portal.getZ());
            // 门可以绕竖轴旋转。地板门、天花板门或出门后会翻转的门不能靠水平直走穿越。
            boolean walkable = portal.isVisible() && portal.getPortalShape() instanceof RectangularPortalShape
                    && Math.max(Math.abs(portal.getAxisH().y), Math.abs(portal.getAxisW().y)) > .999999
                    && portal.transformLocalVecNonScale(new Vec3(0, 1, 0)).y > .999999
                    && bounds.getYsize() > player.getEyeHeight();
            // 同一面门重新加载会换临时编号，出行跨区块按存档里的身份复核。
            faces.add(new PortalFace(portal.getUUID(), bounds, entrance, portal.getNormal(),
                    portal.getDestDim().location().toString(), portal.transformPoint(entrance),
                    portal.getContentDirection(), portal.getScaling(), walkable));
        }
        return faces;
    }
}
