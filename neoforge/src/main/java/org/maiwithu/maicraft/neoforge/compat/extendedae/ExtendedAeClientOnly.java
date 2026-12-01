// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.neoforge.compat.extendedae;

import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.player.Player;

/**
 * ExtendedAE 仅客户端路径的惰性隔离类：集中封装对 {@code Minecraft.getInstance()} 的访问，
 * 仅在客户端无参兜底路径触发加载，保证专用服务端 JVM 零客户端类引用。
 */
final class ExtendedAeClientOnly {

    private ExtendedAeClientOnly() {}

    /** 读取客户端当前本地玩家，未进世界时返回 null。 */
    static Player currentPlayer() {
        return Minecraft.getInstance().player;
    }
}
