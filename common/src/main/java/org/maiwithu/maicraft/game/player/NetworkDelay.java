// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.player;

import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.server.level.ServerPlayer;

/**
 * 到服务器一个来回要几刻：服务端角色直接运行在服务端返回 0；
 * 客户端按连接里自己的延迟（毫秒）折成游戏刻，读不到为 -1。等服务器同步结果时按它多等。
 */
public final class NetworkDelay {

    private NetworkDelay() {}

    /** 返回当前上下文到服务端的往返刻数：上下文或角色为空直接返回 -1 不加载客户端类，服务端权威端为 0，客户端按连接延迟折算。 */
    public static int roundTripTicks(PlayerContext context) {
        if (context == null || context.player() == null) {
            return -1;
        }
        // 服务端角色本地权威执行，零网络往返延迟，不触发客户端连接与本地玩家类加载。
        if (context.player() instanceof ServerPlayer) {
            return 0;
        }
        return ClientOnly.roundTripTicks(context);
    }

    /** 将毫秒级连接延迟向上取整折算成游戏刻（每刻 50 毫秒），负值按 0 处理。 */
    static int latencyToTicks(int latencyMillis) {
        return (Math.max(0, latencyMillis) + 49) / 50;
    }

    /** 仅客户端侧的延迟读取：惰性隔离客户端连接与本地玩家类，防止专用服类加载报错。 */
    private static final class ClientOnly {
        private ClientOnly() {}

        private static int roundTripTicks(PlayerContext context) {
            ClientPacketListener connection = context.connection();
            LocalPlayer self = context.localPlayer();
            var entry = connection == null || self == null ? null : connection.getPlayerInfo(self.getUUID());
            return entry == null ? -1 : latencyToTicks(entry.getLatency());
        }
    }
}
