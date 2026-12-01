// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.sable;

import java.util.Objects;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.player.Player;

import org.maiwithu.maicraft.ability.photograph.spi.VehicleCameras;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * Sable 物理载具外视角适配：把拍照能力的 {@link VehicleCameras} 扩展点接到 {@link SableCompat} 的受保护读写调用上。
 */
final class SableVehicleCamera implements VehicleCameras {

    private final SableCompat compat;

    SableVehicleCamera(SableCompat compat) {
        this.compat = Objects.requireNonNull(compat, "compat");
    }

    @Override public boolean available(TickContext context) {
        PlayerContext playerContext = context == null ? null : context.player();
        if (playerContext == null || !(playerContext.gameLevel() instanceof ClientLevel level)) return false;
        Player player = playerContext.player();
        return player != null && compat.ridingSubLevel(level, player);
    }

    @Override public boolean switchToVehicleCamera(boolean unlocked) {
        return compat.switchVehicleCamera(unlocked);
    }
}
