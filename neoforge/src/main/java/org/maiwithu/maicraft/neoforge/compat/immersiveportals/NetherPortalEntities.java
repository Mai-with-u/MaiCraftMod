// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.neoforge.compat.immersiveportals;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;

import org.maiwithu.maicraft.behavior.travel.spi.NetherPortalSight;

import qouteall.imm_ptl.core.portal.LoadingIndicatorEntity;
import qouteall.imm_ptl.core.portal.PortalPlaceholderBlock;
import qouteall.imm_ptl.core.portal.nether_portal.NetherPortalEntity;

/** 读取本维度已经同步的下界门。正反两个实体共用同一片门面。 */
public final class NetherPortalEntities implements NetherPortalSight {
    @Override
    public List<Opening> look(Player player, BlockPos center, int radius) {
        Level level = player.level();
        AABB bounds = new AABB(center).inflate(radius);
        Set<Opening> found = new HashSet<>();
        for (NetherPortalEntity portal : level.getEntitiesOfClass(NetherPortalEntity.class, bounds)) {
            var shape = portal.blockPortalShape;
            // 门被拆时方块与实体不一定同时消失，现场还得确实有门面。
            if (shape == null || !shape.axis.isHorizontal() || portal.getDestDim() == null
                    || !portal.isVisible() || !portal.canTeleportEntity(player)) continue;
            if (shape.area.stream().allMatch(cell -> level.isLoaded(cell)
                    && level.getBlockState(cell).is(PortalPlaceholderBlock.instance))) {
                found.add(new Opening(shape.area, shape.axis, portal.getDestDim().location().toString()));
            }
        }
        for (LoadingIndicatorEntity indicator : level.getEntitiesOfClass(LoadingIndicatorEntity.class, bounds)) {
            // 生成提示同步的是门框内侧的包围盒，保留两角供点火位置核对。
            var box = indicator.getBox();
            if (!box.l.equals(box.h)) found.add(new Opening(Set.of(box.l, box.h), null, null));
        }
        return List.copyOf(found);
    }
}
