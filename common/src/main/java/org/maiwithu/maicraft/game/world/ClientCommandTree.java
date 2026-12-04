// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.world;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import org.maiwithu.maicraft.game.player.PlayerContext;

/**
 * 命令树读取接口：支持客户端与纯服务端双端查询角色可用根命令与管理员专属命令。
 *
 * <p>服务端角色直接读取所在 {@link MinecraftServer} 的命令分发树并按角色真实权限源核验；
 * 客户端经惰性隔离类读取收到的命令树与内置单人服命令树。只读，不执行命令、不改权限。
 */
public final class ClientCommandTree {

    /**
     * 服务器发给这个角色的命令树里有没有这条根命令（不带 /，小写）：有就是角色能用。
     * 还没连上、命令树还没到时答没有。寻死先看有没有 /suicide、/kill 就用它。
     */
    public boolean offered(String commandName) {
        return ClientOnly.offered(commandName);
    }

    /** 双端查询给定角色上下文是否被允许使用该根命令（不带 /，小写）：上下文为空早退返回假，服务端直查权威命令树，客户端查收到的命令树。 */
    public boolean offered(PlayerContext context, String commandName) {
        if (context == null || context.player() == null) {
            return false;
        }
        if (context.player() instanceof ServerPlayer serverPlayer) {
            return offeredOnServer(serverPlayer, commandName);
        }
        return ClientOnly.offered(commandName);
    }

    /** 这条根命令（不带 /，小写）普通玩家用不了：只有内置服务器在、命令树里有它、零级权限用不了才算。 */
    public boolean adminOnly(String commandName) {
        return ClientOnly.adminOnly(commandName);
    }

    /** 双端查询该根命令是否仅管理员可用：上下文为空早退返回假，服务端直查权威命令树，客户端查内置单人服命令树。 */
    public boolean adminOnly(PlayerContext context, String commandName) {
        if (context == null || context.player() == null) {
            return false;
        }
        if (context.player() instanceof ServerPlayer serverPlayer) {
            return adminOnlyOnServer(serverPlayer.server, commandName);
        }
        return ClientOnly.adminOnly(commandName);
    }

    private static boolean offeredOnServer(ServerPlayer player, String commandName) {
        try {
            MinecraftServer server = player.server;
            if (server == null) return false;
            var node = server.getCommands().getDispatcher().getRoot().getChild(commandName);
            return node != null && node.canUse(player.createCommandSourceStack());
        } catch (RuntimeException unavailable) {
            // 命令树重载或停服期间读不出时按未提供处理，不误触发无权命令。
            return false;
        }
    }

    private static boolean adminOnlyOnServer(MinecraftServer server, String commandName) {
        try {
            if (server == null) return false;
            var node = server.getCommands().getDispatcher().getRoot().getChild(commandName);
            return node != null && !node.canUse(server.createCommandSourceStack().withPermission(0));
        } catch (RuntimeException unavailable) {
            // 命令树正在重载、服务器正在关：读不出就不算管理员命令，交给名单兜底。
            return false;
        }
    }

    /** 仅客户端侧的命令树读取：惰性隔离 Minecraft 单例，防止专用服务端触发类加载失败。 */
    private static final class ClientOnly {
        private ClientOnly() {}

        private static boolean offered(String commandName) {
            Minecraft minecraft = Minecraft.getInstance();
            ClientPacketListener connection = minecraft == null ? null : minecraft.getConnection();
            return connection != null && connection.getCommands().getRoot().getChild(commandName) != null;
        }

        private static boolean adminOnly(String commandName) {
            try {
                Minecraft minecraft = Minecraft.getInstance();
                MinecraftServer server = minecraft == null ? null : minecraft.getSingleplayerServer();
                return adminOnlyOnServer(server, commandName);
            } catch (RuntimeException unavailable) {
                return false;
            }
        }
    }
}
