// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.server.mixin;

import com.mojang.authlib.GameProfile;
import net.minecraft.network.Connection;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.server.players.PlayerList;
import org.maiwithu.maicraft.server.bot.ServerBotPacketListener;
import org.maiwithu.maicraft.server.bot.ServerBotPlayer;
import org.maiwithu.maicraft.server.bot.ServerBotRoster;
import org.maiwithu.maicraft.server.bot.ServerBotServices;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 服务端玩家入服与退服的原子交接钩子：
 * 1) 同 UUID 真人客户端登录时，在重复登录检查与 placeNewPlayer 读取存档前同步完成服务端角色交接（回调 -> 落盘 -> 移出）；
 * 2) 服务端角色自身入服时，将原版协议监听端替换为拦截聊天与动作栏的 {@link ServerBotPacketListener}；
 * 3) 真人入服与退服时实时同步在线态，确保真人在线期间禁止再次唤醒，退服后回到离线态。
 */
@Mixin(PlayerList.class)
public abstract class PlayerListBotHandoverMixin {
    @Shadow
    @Final
    private MinecraftServer server;

    /** 真人在登录阶段触发重复登录检查时，若同 UUID 服务端角色在线，立刻同步落盘交接，避免真人卡在等待重复断线。 */
    @Inject(method = "disconnectAllPlayersWithProfile", at = @At("HEAD"))
    private void maicraft$handoverBeforeDuplicateCheck(GameProfile profile, CallbackInfoReturnable<Boolean> cir) {
        if (profile == null || profile.getId() == null) {
            return;
        }
        ServerBotRoster roster = ServerBotServices.roster(this.server);
        if (roster != null) {
            roster.handoverToRealPlayer(profile.getId());
        }
    }

    /** 真人进入 placeNewPlayer 读取 playerdata 之前再次兜底执行原子交接，保证读到最新落盘进度。 */
    @Inject(method = "placeNewPlayer", at = @At("HEAD"))
    private void maicraft$handoverBeforeRealLogin(Connection connection, ServerPlayer player,
                                                  CommonListenerCookie cookie, CallbackInfo ci) {
        if (player instanceof ServerBotPlayer) {
            return;
        }
        ServerBotRoster roster = ServerBotServices.roster(this.server);
        if (roster != null) {
            roster.handoverToRealPlayer(player.getUUID());
        }
    }

    /** 服务端角色入服时安装专用环回监听端，拦截系统聊天、玩家聊天与动作栏提示并吞掉渲染同步包。 */
    @Redirect(
            method = "placeNewPlayer",
            at = @At(
                    value = "NEW",
                    target = "net/minecraft/server/network/ServerGamePacketListenerImpl"
            )
    )
    private ServerGamePacketListenerImpl maicraft$createBotPacketListener(MinecraftServer server,
                                                                          Connection connection,
                                                                          ServerPlayer player,
                                                                          CommonListenerCookie cookie) {
        if (player instanceof ServerBotPlayer bot) {
            return new ServerBotPacketListener(server, connection, bot, cookie);
        }
        return new ServerGamePacketListenerImpl(server, connection, player, cookie);
    }

    /** 真人完成入服后将在线态切换为 CLIENT_ONLINE，防止期间再次唤醒服务端角色。 */
    @Inject(method = "placeNewPlayer", at = @At("RETURN"))
    private void maicraft$markRealPlayerJoined(Connection connection, ServerPlayer player,
                                               CommonListenerCookie cookie, CallbackInfo ci) {
        if (player instanceof ServerBotPlayer) {
            return;
        }
        ServerBotRoster roster = ServerBotServices.roster(this.server);
        if (roster != null) {
            roster.onRealPlayerJoined(player.getUUID(), player.getGameProfile().getName());
        }
    }

    /** 真人退服或服务端角色被外部移出玩家列表后，同步将状态恢复为 OFFLINE。 */
    @Inject(method = "remove", at = @At("RETURN"))
    private void maicraft$syncPlayerRemoved(ServerPlayer player, CallbackInfo ci) {
        ServerBotRoster roster = ServerBotServices.roster(this.server);
        if (roster != null) {
            roster.onPlayerRemoved(player);
        }
    }
}
