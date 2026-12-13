// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap.serverbot;

import com.mojang.authlib.GameProfile;
import java.io.IOException;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import net.minecraft.server.MinecraftServer;
import org.jetbrains.annotations.Nullable;
import org.maiwithu.maicraft.server.bot.ServerBotPacketListener;
import org.maiwithu.maicraft.server.bot.ServerBotRoster;
import org.maiwithu.maicraft.server.bot.ServerBotState;
import org.maiwithu.maicraft.server.control.ServerBotConfig;

/** 与真实服务端世界交互的窄接口：生产环境绑定 {@link MinecraftServer}，离线测试使用内存替身。 */
interface ServerAccess {
    boolean isSameThread();

    <T> T submitToServerThread(Supplier<T> work, long timeoutMillis);

    double currentTps();

    Optional<GameProfile> resolveProfile(@Nullable UUID configuredUuid, String configuredName);

    ServerBotState stateOf(UUID uuid);

    Optional<ServerBotHost.PlayerLocation> onlinePlayerLocation(UUID uuid, ServerBotState state);

    ServerBotRoster.WakeResult wakeBot(GameProfile profile, int viewDistance,
                                       ServerBotPacketListener.FeedbackSink feedbackSink);

    ServerBotRoster.SleepResult sleepBot(UUID uuid, ServerBotRoster.SleepMode mode, String reason);

    void addSleepHook(ServerBotRoster.SleepHook hook);

    void removeSleepHook(ServerBotRoster.SleepHook hook);

    void addHandoverHook(ServerBotRoster.HandoverHook hook);

    void removeHandoverHook(ServerBotRoster.HandoverHook hook);

    void addPresenceHook(ServerBotRoster.PresenceHook hook);

    void removePresenceHook(ServerBotRoster.PresenceHook hook);

    void saveConfig(ServerBotConfig updatedConfig) throws IOException;

    /** 在非主线程预取角色签名皮肤；离线测试替身默认空实现。 */
    default void prepareSkin(UUID uuid, long waitMillis) {}
}
