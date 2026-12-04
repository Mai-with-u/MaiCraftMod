// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.neoforge.compat.sable;

import dev.ryanhcode.sable.Sable;
import dev.ryanhcode.sable.mixinhelpers.camera.new_camera_types.SableCameraTypes;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;

import org.maiwithu.maicraft.compat.sable.SableCameras;

/**
 * Sable 载具镜头的 NeoForge 客户端读写实现：判断角色坐骑是否处在客户端物理子世界内，并按需切换到 Sable 的子世界视角。
 *
 * <p>仅负责把 Sable 的枚举常量与子世界查询翻译为 {@link SableCameras}，不含构图与回退决策。
 */
public final class SableCameraReads implements SableCameras {

    @Override public boolean ridingSubLevel(ClientLevel level, Player player) {
        if (level == null || player == null) return false;
        Entity vehicle = player.getVehicle();
        if (vehicle == null) return false;
        // 与 Sable 相机混入保持同一判断：坐骑实体坐标落在客户端物理子世界内时，子世界镜头才接管相机。
        return Sable.HELPER.getContaining(level, vehicle.position()) instanceof ClientSubLevel;
    }

    @Override public boolean switchCamera(boolean unlocked) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.options == null) return false;
        CameraType chosen = unlocked ? SableCameraTypes.SUB_LEVEL_VIEW_UNLOCKED : SableCameraTypes.SUB_LEVEL_VIEW;
        minecraft.options.setCameraType(chosen);
        return true;
    }
}
