// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap.serverbot;

import java.nio.file.Path;
import java.time.Clock;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Supplier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.Nullable;
import org.maiwithu.maicraft.compat.CompatModule;
import org.maiwithu.maicraft.compat.SupportedMod;
import org.maiwithu.maicraft.game.loader.LoaderEnvironment;
import org.maiwithu.maicraft.server.ServerOperationRegistry;
import org.maiwithu.maicraft.server.bot.ServerBotRoster;
import org.maiwithu.maicraft.server.bot.ServerBotServices;
import org.maiwithu.maicraft.server.control.ListeningSocketSwitchResult;
import org.maiwithu.maicraft.server.control.ServerBotControlHost;
import org.maiwithu.maicraft.server.control.ServerBotGuardrail;

/**
 * 按 {@link MinecraftServer} 实例绑定并管理服务端角色运行现场的会话级登记表。
 *
 * <p>加载器仅在模组初始化时调用一次服务端启动入口，单人客户端可能重开多个存档、测试也可能先后启动多个服务端；
 * 本类以实例字段（无静态全局状态）隔离不同服务端，并向提前注册的 {@code /mai bot} 命令提供延迟解析代理宿主，
 * 避免命令登记早于首个服务端刻导致读到空宿主。
 */
public final class ServerBotHosts {
    private final Map<MinecraftServer, ServerBotRuntime> runtimes = new IdentityHashMap<>();
    private final ServerBotControlHost proxy = new ActiveServerProxy();
    private volatile @Nullable ServerBotRuntime latestActive;

    /** 尚未为该服务端建立运行现场时按需创建并绑定（传入真实加载器环境以读取模组列表）。 */
    public synchronized ServerBotRuntime attachIfAbsent(MinecraftServer server, LoaderEnvironment loader,
                                                 Supplier<String> worldIdSupplier) {
        return attachIfAbsent(server, loader, worldIdSupplier, null, ignored -> List.of());
    }

    /** 尚未为该服务端建立运行现场时按需创建并绑定，同时透传本服操作注册表与纯服务端安全联动清单工厂。 */
    public synchronized ServerBotRuntime attachIfAbsent(MinecraftServer server, LoaderEnvironment loader,
                                                 Supplier<String> worldIdSupplier,
                                                 @Nullable ServerOperationRegistry operations,
                                                 Function<Supplier<ServerPlayer>, List<SupportedMod<CompatModule>>> botCompatFactory) {
        Objects.requireNonNull(server, "server");
        Objects.requireNonNull(loader, "loader");
        ServerBotRuntime existing = runtimes.get(server);
        if (existing != null) {
            latestActive = existing;
            return existing;
        }
        ServerBotRuntime created = ServerBotRuntime.create(
                server, loader, worldIdSupplier.get(), Clock.systemUTC(), operations, botCompatFactory);
        runtimes.put(server, created);
        latestActive = created;
        return created;
    }

    /** 尚未为该服务端建立运行现场时按需创建并绑定；同一服务端重复调用保持既有现场。 */
    public synchronized ServerBotRuntime attachIfAbsent(MinecraftServer server, Path configDirectory,
                                                 Supplier<String> worldIdSupplier) {
        Objects.requireNonNull(server, "server");
        ServerBotRuntime existing = runtimes.get(server);
        if (existing != null) {
            latestActive = existing;
            return existing;
        }
        ServerBotRuntime created = ServerBotRuntime.create(server, configDirectory, worldIdSupplier.get());
        runtimes.put(server, created);
        latestActive = created;
        return created;
    }

    /** 推进该服务端本刻的服务端角色物理与自动休眠巡检。 */
    public void tickEnd(MinecraftServer server) {
        ServerBotRuntime runtime = runtimeOf(server);
        if (runtime != null) {
            runtime.tickEnd(server);
        }
    }

    /** 玩家断连时同步通知所在服务端的角色名册。 */
    public void playerDisconnected(ServerPlayer player) {
        if (player == null || player.serverLevel() == null) return;
        MinecraftServer server = player.serverLevel().getServer();
        ServerBotRuntime runtime = runtimeOf(server);
        if (runtime != null) {
            runtime.onPlayerDisconnected(player);
            return;
        }
        ServerBotRoster roster = ServerBotServices.roster(server);
        if (roster != null) {
            roster.onPlayerRemoved(player);
        }
    }

    /** 停服时彻底释放该服务端的角色名册、钩子与内嵌 HTTP 服务，并移除绑定。 */
    public void stopped(MinecraftServer server) {
        ServerBotRuntime removed;
        synchronized (this) {
            removed = runtimes.remove(server);
            if (latestActive == removed) {
                latestActive = runtimes.isEmpty() ? null : runtimes.values().iterator().next();
            }
        }
        if (removed != null) {
            removed.shutdown(true);
            return;
        }
        ServerBotRoster detached = ServerBotServices.detach(server);
        if (detached != null) {
            detached.shutdownAll();
        }
    }

    /** 返回供 {@code /mai bot} 命令长期持有的延迟解析代理宿主。 */
    public ServerBotControlHost commandProxy() {
        return proxy;
    }

    synchronized @Nullable ServerBotRuntime runtimeOf(MinecraftServer server) {
        return runtimes.get(server);
    }

    // 优先匹配当前线程所属的 MinecraftServer，其次回退到最近活跃的服务端实例，避免多服并存或时序提前导致空指针。
    private @Nullable ServerBotControlHost resolveActiveHost() {
        synchronized (this) {
            for (Map.Entry<MinecraftServer, ServerBotRuntime> entry : runtimes.entrySet()) {
                if (entry.getKey().isSameThread()) {
                    return entry.getValue().host();
                }
            }
            return latestActive == null ? null : latestActive.host();
        }
    }

    /** 供命令树持有的延迟代理宿主：每次执行命令时动态路由到当前活动服务端的真实控制宿主。 */
    private final class ActiveServerProxy implements ServerBotControlHost {
        @Override public boolean isEnabled() {
            ServerBotControlHost target = resolveActiveHost();
            return target != null && target.isEnabled();
        }

        @Override public StatusSnapshot status() {
            ServerBotControlHost target = resolveActiveHost();
            if (target == null) {
                return new StatusSnapshot(OnlineState.OFFLINE, null, null, null, null,
                        20.0, null, null, null, null, ServerBotGuardrail.defaults());
            }
            return target.status();
        }

        @Override public WakeResult wake(WakeRequest request) {
            ServerBotControlHost target = resolveActiveHost();
            if (target == null) {
                return new WakeResult(WakeStatus.DISABLED, "服务端角色未启用", status(), null, null);
            }
            return target.wake(request);
        }

        @Override public SleepResult sleep(SleepRequest request) {
            ServerBotControlHost target = resolveActiveHost();
            if (target == null) {
                return new SleepResult(SleepStatus.DISABLED, "服务端角色未启用", null);
            }
            return target.sleep(request);
        }

        @Override public ServerBotGuardrail guardrail() {
            ServerBotControlHost target = resolveActiveHost();
            return target == null ? ServerBotGuardrail.defaults() : target.guardrail();
        }

        @Override public ServerBotGuardrail updateGuardrail(ServerBotGuardrail guardrail) {
            ServerBotControlHost target = resolveActiveHost();
            if (target == null) {
                throw new IllegalStateException("当前没有活动的服务端运行现场");
            }
            return target.updateGuardrail(guardrail);
        }

        @Override public ListeningSocketSwitchResult switchListeningSocket(int socketNumber, boolean persist) {
            ServerBotControlHost target = resolveActiveHost();
            if (target == null) {
                return ListeningSocketSwitchResult.failed(socketNumber, -1, -1, "服务端角色未启用");
            }
            return target.switchListeningSocket(socketNumber, persist);
        }
    }
}
