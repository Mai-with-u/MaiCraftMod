// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap.serverbot;

import com.mojang.authlib.GameProfile;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import net.minecraft.core.UUIDUtil;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.GameProfileCache;
import org.jetbrains.annotations.Nullable;
import org.maiwithu.maicraft.server.bot.ServerBotPacketListener;
import org.maiwithu.maicraft.server.bot.ServerBotPlayer;
import org.maiwithu.maicraft.server.bot.ServerBotRoster;
import org.maiwithu.maicraft.server.bot.ServerBotState;
import org.maiwithu.maicraft.server.control.ServerBotConfig;
import org.maiwithu.maicraft.server.control.ServerBotControlHost;

/** 生产环境的服务端访问实现：对接真实 {@link MinecraftServer} 与 {@link ServerBotRoster}。 */
final class MinecraftServerAccess implements ServerAccess {
    /** 配置里只有名字、解析不出账号时，服务端角色用的默认玩家名。 */
    private static final String DEFAULT_BOT_NAME = "MaiCraftBot";

    private final MinecraftServer server;
    private final ServerBotRoster roster;
    private final Path configDirectory;

    MinecraftServerAccess(MinecraftServer server, ServerBotRoster roster, Path configDirectory) {
        this.server = server;
        this.roster = roster;
        this.configDirectory = configDirectory;
    }

    @Override public boolean isSameThread() {
        return server.isSameThread();
    }

    @Override public <T> T submitToServerThread(Supplier<T> work, long timeoutMillis) {
        try {
            return server.submit(work::get).get(timeoutMillis, TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("等待服务端主线程执行时被中断", interrupted);
        } catch (TimeoutException timeout) {
            throw new IllegalStateException("等待服务端主线程执行超时（" + timeoutMillis + "ms）", timeout);
        } catch (ExecutionException failed) {
            if (failed.getCause() instanceof RuntimeException runtime) throw runtime;
            throw new IllegalStateException("服务端主线程执行失败", failed.getCause());
        }
    }

    @Override public double currentTps() {
        return ServerBotHost.computeTps(server.getAverageTickTimeNanos());
    }

    @Override public Optional<GameProfile> resolveProfile(@Nullable UUID configuredUuid, String configuredName) {
        String trimmedName = configuredName == null ? "" : configuredName.trim();
        if (configuredUuid == null && trimmedName.isEmpty()) {
            return Optional.empty();
        }
        GameProfileCache cache = server.getProfileCache();
        if (configuredUuid != null) {
            if (cache != null) {
                Optional<GameProfile> cached = cache.get(configuredUuid);
                if (cached.isPresent()) {
                    GameProfile found = cached.get();
                    if (!found.getProperties().isEmpty() || trimmedName.isEmpty()) {
                        return Optional.of(found);
                    }
                }
            }
            return Optional.of(new GameProfile(
                    configuredUuid, trimmedName.isEmpty() ? DEFAULT_BOT_NAME : trimmedName));
        }
        if (cache != null) {
            Optional<GameProfile> cached = cache.get(trimmedName);
            if (cached.isPresent()) return cached;
        }
        return Optional.of(new GameProfile(UUIDUtil.createOfflinePlayerUUID(trimmedName), trimmedName));
    }

    @Override public ServerBotState stateOf(UUID uuid) {
        return roster.stateOf(uuid);
    }

    @Override public Optional<ServerBotHost.PlayerLocation> onlinePlayerLocation(UUID uuid, ServerBotState state) {
        if (state == ServerBotState.SERVER_BOT_ONLINE) {
            return roster.activeBot(uuid).map(MinecraftServerAccess::snapshotOf);
        }
        if (state == ServerBotState.CLIENT_ONLINE) {
            ServerPlayer player = server.getPlayerList().getPlayer(uuid);
            if (player != null && !(player instanceof ServerBotPlayer)) {
                return Optional.of(snapshotOf(player));
            }
        }
        return Optional.empty();
    }

    @Override public ServerBotRoster.WakeResult wakeBot(GameProfile profile, int viewDistance,
                                                        ServerBotPacketListener.FeedbackSink feedbackSink) {
        return roster.wake(profile, new ServerBotRoster.WakeOptions(viewDistance, feedbackSink));
    }

    @Override public ServerBotRoster.SleepResult sleepBot(UUID uuid, ServerBotRoster.SleepMode mode,
                                                          String reason) {
        return roster.sleep(uuid, mode, reason);
    }

    @Override public void addSleepHook(ServerBotRoster.SleepHook hook) {
        roster.addSleepHook(hook);
    }

    @Override public void removeSleepHook(ServerBotRoster.SleepHook hook) {
        roster.removeSleepHook(hook);
    }

    @Override public void addHandoverHook(ServerBotRoster.HandoverHook hook) {
        roster.addHandoverHook(hook);
    }

    @Override public void removeHandoverHook(ServerBotRoster.HandoverHook hook) {
        roster.removeHandoverHook(hook);
    }

    @Override public void addPresenceHook(ServerBotRoster.PresenceHook hook) {
        roster.addPresenceHook(hook);
    }

    @Override public void removePresenceHook(ServerBotRoster.PresenceHook hook) {
        roster.removePresenceHook(hook);
    }

    @Override public void saveConfig(ServerBotConfig updatedConfig) throws IOException {
        updatedConfig.save(configDirectory);
    }

    @Override public void prepareSkin(UUID uuid, long waitMillis) {
        roster.prepareSkin(uuid, waitMillis);
    }

    private static ServerBotHost.PlayerLocation snapshotOf(ServerPlayer player) {
        String dimension = player.serverLevel().dimension().location().toString();
        ServerBotControlHost.Coordinates position =
                new ServerBotControlHost.Coordinates(player.getX(), player.getY(), player.getZ());
        return new ServerBotHost.PlayerLocation(dimension, position, player.getGameProfile().getName());
    }
}
