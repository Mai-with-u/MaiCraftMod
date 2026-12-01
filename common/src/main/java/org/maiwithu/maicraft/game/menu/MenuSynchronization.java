// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.menu;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.server.level.ServerPlayer;

import org.maiwithu.maicraft.game.player.PlayerContext;

/**
 * 根据当前运行端与连接延迟估计容器槽位同步的等待窗口：
 * 客户端存在网络往返延迟，画面先变不代表服务端已完成整笔同步；
 * 服务端角色直接运行在服务端权威世界里，打开菜单当刻即可直接读取槽位，无需跨刻等待。
 */
public final class MenuSynchronization {
    private MenuSynchronization() {}

    /** 当前上下文是否位于服务端权威端、打开菜单即可视为已同步，无需跨刻等待服务端发槽位包。 */
    public static boolean immediatelySynced(PlayerContext context) {
        return context != null && context.player() instanceof ServerPlayer;
    }

    /** 估计容器槽位同步需要等待的刻数：服务端权威端返回 0，上下文为空直接返回保底 3 刻不加载客户端类，客户端按连接往返延迟换算。 */
    public static int windowTicks(PlayerContext context) {
        // 上下文或角色为空时直接返回保底值，避免专用服在上下文短暂为空时穿透触发 ClientOnly 类加载。
        if (context == null || context.player() == null) {
            return 3;
        }
        // 服务端玩家直接读写权威容器，零等待窗口，且不加载任何仅客户端类。
        if (immediatelySynced(context)) {
            return 0;
        }
        return ClientOnly.windowTicks(context);
    }

    /** 仅客户端侧的连接延迟读取：惰性隔离客户端类引用，防止专用服务端加载本类时触发类解析失败。 */
    private static final class ClientOnly {
        private ClientOnly() {}

        private static int windowTicks(PlayerContext context) {
            if (context == null || context.localPlayer() == null) {
                return 3;
            }
            Minecraft minecraft = Minecraft.getInstance();
            ClientPacketListener connection = minecraft == null ? null : minecraft.getConnection();
            var entry = connection == null ? null : connection.getPlayerInfo(context.localPlayer().getUUID());
            long latencyMillis = entry == null ? 0L : Math.max(0, entry.getLatency());
            int roundTripTicks = (int) ((latencyMillis + 49L) / 50L);
            return Math.max(3, roundTripTicks + 2);
        }
    }
}
