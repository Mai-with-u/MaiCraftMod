// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.world;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;

import org.maiwithu.maicraft.game.player.PlayerContext;

/**
 * 当前世界在线玩家列表：按名字查在线玩家的编号、按编号问在不在线。
 * 客户端模式读网络连接玩家列表，纯服务端模式直接读 {@link MinecraftServer#getPlayerList()}。
 */
public final class OnlinePlayers {

    private OnlinePlayers() {}

    /**
     * 名字对应的玩家编号（UUID 字符串）。
     * 只认此刻在线、已同步到玩家列表里的人；不在线或还没同步时为空，不猜也不编。
     */
    public static Optional<String> idByName(Minecraft minecraft, String name) {
        return ClientOnly.idByName(minecraft, name);
    }

    /** 纯服务端按名字查此刻在线玩家的 UUID 字符串。 */
    public static Optional<String> idByName(MinecraftServer server, String name) {
        if (server == null || name == null || name.isBlank()) return Optional.empty();
        ServerPlayer player = server.getPlayerList().getPlayerByName(name);
        return player == null ? Optional.empty() : Optional.of(player.getUUID().toString());
    }

    /** 玩家列表（Tab）里在线的一个人：名字与编号。 */
    public record Online(String name, String uuid) {}

    /**
     * 玩家列表里在线的每个人，角色自己不算（它是看的那一方，不是被看的）。
     * 服务端角色直接读同服在线玩家列表；客户端从连接同步列表读取。
     */
    public static List<Online> online(PlayerContext context) {
        if (context == null) return List.of();
        if (context.player() instanceof ServerPlayer serverPlayer) {
            return onlineOnServer(serverPlayer);
        }
        return ClientOnly.online(context);
    }

    /**
     * 这个编号的玩家此刻在玩家列表里叫什么：被别人的方块封住、挖开后写明是谁放的时用。
     * 不在线或还没同步时为空，由调用方改写编号，不猜名字。
     */
    public static Optional<String> nameById(PlayerContext context, UUID id) {
        if (context == null || id == null) return Optional.empty();
        if (context.player() instanceof ServerPlayer serverPlayer) {
            return nameByIdOnServer(serverPlayer.getServer(), id);
        }
        return ClientOnly.nameById(context, id);
    }

    /**
     * 回报里写一个玩家（会被直播念出来）：在线写名字，不在线、编号读不出来、没有当刻的角色上下文都写"一位不在线的玩家"，
     * 不吐编号。动了别人放在角色家里的东西、被别人的方块挡住时说是谁放的用它。
     */
    public static String nameOrSomeoneOffline(PlayerContext context, String playerId) {
        try {
            return context == null ? SOMEONE_OFFLINE
                    : nameById(context, UUID.fromString(playerId)).orElse(SOMEONE_OFFLINE);
        } catch (IllegalArgumentException notUuid) {
            return SOMEONE_OFFLINE;
        }
    }

    /** 不在线的玩家在回报里的说法。 */
    public static final String SOMEONE_OFFLINE = "一位不在线的玩家";

    /**
     * 从看的那个玩家（角色）这边写一个玩家：玩家列表里同步了的写名字，不在线、还没同步的写编号（UUID），不猜名字。
     * 观察里写别人驯服的生物是谁驯服的时用。
     */
    public static String nameOrId(Player viewer, UUID id) {
        if (id == null) return "";
        if (viewer instanceof ServerPlayer serverPlayer) {
            return nameByIdOnServer(serverPlayer.getServer(), id).orElse(id.toString());
        }
        return ClientOnly.nameOrId(viewer, id);
    }

    /**
     * 说明里写一个玩家：在线写名字，不在线写编号；编号读不出来、没有当刻的角色上下文，都照原样写。
     * 被别人的方块封住挖开时写是谁放的、跳过别人的箱子时写记在谁名下，都用它。
     */
    public static String nameOrId(PlayerContext context, String playerId) {
        try {
            return context == null ? playerId : nameById(context, UUID.fromString(playerId)).orElse(playerId);
        } catch (IllegalArgumentException notUuid) {
            return playerId;
        }
    }

    /**
     * 这个编号的玩家此刻在不在玩家列表里：看不见他不等于他下线了，走出能看见的范围时他照样在列表里。
     * 还没连上服务器时答不在。
     */
    public static boolean online(PlayerContext context, UUID id) {
        if (context == null || id == null) return false;
        if (context.player() instanceof ServerPlayer serverPlayer) {
            MinecraftServer server = serverPlayer.getServer();
            return server != null && server.getPlayerList().getPlayer(id) != null;
        }
        return ClientOnly.online(context, id);
    }

    private static List<Online> onlineOnServer(ServerPlayer self) {
        MinecraftServer server = self.getServer();
        if (server == null) return List.of();
        List<Online> online = new ArrayList<>();
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (player.getUUID().equals(self.getUUID())) continue;
            online.add(new Online(player.getGameProfile().getName(), player.getUUID().toString()));
        }
        return List.copyOf(online);
    }

    private static Optional<String> nameByIdOnServer(MinecraftServer server, UUID id) {
        if (server == null) return Optional.empty();
        ServerPlayer player = server.getPlayerList().getPlayer(id);
        return player == null ? Optional.empty() : Optional.of(player.getGameProfile().getName());
    }

    /** 惰性隔离客户端玩家列表读取，防止专用服路径触发仅客户端类加载。 */
    private static final class ClientOnly {
        private static Optional<String> idByName(Minecraft minecraft, String name) {
            ClientPacketListener connection = minecraft.getConnection();
            PlayerInfo info = connection == null ? null : connection.getPlayerInfo(name);
            return info == null ? Optional.empty() : Optional.of(info.getProfile().getId().toString());
        }

        private static List<Online> online(PlayerContext context) {
            ClientPacketListener connection = context.connection();
            LocalPlayer self = context.localPlayer();
            if (connection == null || self == null) {
                return List.of();
            }
            List<Online> online = new ArrayList<>();
            for (PlayerInfo info : connection.getOnlinePlayers()) {
                if (info.getProfile().getId().equals(self.getUUID())) {
                    continue;
                }
                online.add(new Online(info.getProfile().getName(), info.getProfile().getId().toString()));
            }
            return List.copyOf(online);
        }

        private static Optional<String> nameById(PlayerContext context, UUID id) {
            ClientPacketListener connection = context.connection();
            PlayerInfo info = connection == null ? null : connection.getPlayerInfo(id);
            return info == null ? Optional.empty() : Optional.of(info.getProfile().getName());
        }

        private static String nameOrId(Player viewer, UUID id) {
            ClientPacketListener connection = viewer instanceof LocalPlayer local ? local.connection : null;
            PlayerInfo info = connection == null ? null : connection.getPlayerInfo(id);
            return info == null ? id.toString() : info.getProfile().getName();
        }

        private static boolean online(PlayerContext context, UUID id) {
            ClientPacketListener connection = context.connection();
            return connection != null && connection.getPlayerInfo(id) != null;
        }
    }
}
