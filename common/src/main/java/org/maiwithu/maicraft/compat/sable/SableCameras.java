// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.sable;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.player.Player;

/**
 * 读与切换 Sable 载具镜头的客户端读写接缝：由 NeoForge 联动读写端实现，只翻译不判断。
 *
 * <p>离线测试或未提供载具镜头的环境使用 {@link #NONE}，不触碰任何 Sable 客户端类型。
 */
public interface SableCameras {

    /** 无载具镜头的默认空实现：永远回答未坐在子世界载具上、切换返回假。 */
    SableCameras NONE = new SableCameras() {
        @Override public boolean ridingSubLevel(ClientLevel level, Player player) {
            return false;
        }

        @Override public boolean switchCamera(boolean unlocked) {
            return false;
        }
    };

    /** 角色此刻是否正骑乘位于 Sable 客户端物理子世界上的坐骑或座位实体。 */
    boolean ridingSubLevel(ClientLevel level, Player player);

    /**
     * 把客户端视角切换为 Sable 物理子世界视角。
     *
     * @param unlocked 为真时切进可自由转头的解锁子世界视角，为假时切进跟随子世界视角
     * @return 成功切换返回真
     */
    boolean switchCamera(boolean unlocked);
}
