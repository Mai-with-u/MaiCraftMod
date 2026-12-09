// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.server.bot;

import com.mojang.authlib.GameProfile;
import com.mojang.authlib.minecraft.MinecraftSessionService;
import com.mojang.authlib.properties.Property;
import com.mojang.authlib.yggdrasil.ProfileResult;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import net.minecraft.server.MinecraftServer;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 服务端角色的签名皮肤异步拉取与缓存：通过正版会话服务拉取带签名的 {@code textures} 属性并按 TTL 缓存，
 * 避免仅从只存名与编号的 {@code usercache.json} 解析档案时服务端角色丢失皮肤；
 * 所有网络查询都在独立守护线程执行，绝不阻塞服务端主刻线程。
 */
final class ServerBotSkins implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(ServerBotSkins.class);

    static final String TEXTURES_PROPERTY = "textures";
    /** 拉到有效签名皮肤后的缓存时长（6 小时）。 */
    static final long DEFAULT_HIT_TTL_NANOS = TimeUnit.HOURS.toNanos(6);
    /** 未查到皮肤或网络异常后的短冷却时长（5 分钟），避免离线账号或断网时反复请求。 */
    static final long DEFAULT_MISS_TTL_NANOS = TimeUnit.MINUTES.toNanos(5);

    /** 拉取带签名皮肤档案的窄接口：生产环境对接 {@link MinecraftSessionService}，单测注入可控替身。 */
    @FunctionalInterface
    interface SkinLookup {
        Optional<GameProfile> fetchSigned(UUID uuid);
    }

    private record CachedSkin(List<Property> textures, long expiresAtNanos) {
        boolean expired(long nowNanos) {
            return nowNanos >= expiresAtNanos;
        }
    }

    private final SkinLookup lookup;
    private final LongSupplier clockNanos;
    private final long hitTtlNanos;
    private final long missTtlNanos;
    private final ConcurrentHashMap<UUID, CachedSkin> cache = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, CompletableFuture<List<Property>>> inFlight = new ConcurrentHashMap<>();
    private final ExecutorService fetcher;
    private volatile boolean closed;

    /** 为真实服务端构建皮肤拉取缓存：后台调用会话服务拉取带签名的纹理属性。 */
    static ServerBotSkins forServer(MinecraftServer server) {
        Objects.requireNonNull(server, "server");
        return new ServerBotSkins(uuid -> {
            MinecraftSessionService service = server.getSessionService();
            if (service == null) {
                return Optional.empty();
            }
            ProfileResult result = service.fetchProfile(uuid, true);
            return result == null ? Optional.empty() : Optional.ofNullable(result.profile());
        }, System::nanoTime, DEFAULT_HIT_TTL_NANOS, DEFAULT_MISS_TTL_NANOS);
    }

    ServerBotSkins(SkinLookup lookup, LongSupplier clockNanos, long hitTtlNanos, long missTtlNanos) {
        this.lookup = Objects.requireNonNull(lookup, "lookup");
        this.clockNanos = Objects.requireNonNull(clockNanos, "clockNanos");
        this.hitTtlNanos = Math.max(1L, hitTtlNanos);
        this.missTtlNanos = Math.max(1L, missTtlNanos);
        this.fetcher = Executors.newSingleThreadExecutor(task -> {
            Thread worker = new Thread(task, "maicraft-bot-skin-fetch");
            worker.setDaemon(true);
            return worker;
        });
    }

    /**
     * 只读合并当前内存缓存里的签名皮肤到目标档案，零网络阻塞；
     * 若目标档案已自带纹理属性或尚无缓存，直接返回带原属性的档案。
     */
    GameProfile applyCachedTextures(GameProfile base) {
        Objects.requireNonNull(base, "base");
        if (!base.getProperties().get(TEXTURES_PROPERTY).isEmpty()) {
            return base;
        }
        CachedSkin cached = cache.get(base.getId());
        if (cached == null || cached.expired(clockNanos.getAsLong()) || cached.textures().isEmpty()) {
            return base;
        }
        return mergeTextures(base, cached.textures());
    }

    /** 触发后台预取签名皮肤；若命中未过期缓存且有回调则直接交付，已在进行中的同 UUID 查询自动复用。 */
    CompletableFuture<List<Property>> prefetch(UUID uuid, @Nullable Consumer<List<Property>> onLoaded) {
        Objects.requireNonNull(uuid, "uuid");
        CachedSkin cached = cache.get(uuid);
        if (cached != null && !cached.expired(clockNanos.getAsLong())) {
            List<Property> textures = cached.textures();
            if (onLoaded != null && !textures.isEmpty()) {
                onLoaded.accept(textures);
            }
            return CompletableFuture.completedFuture(textures);
        }
        if (closed) {
            return CompletableFuture.completedFuture(List.of());
        }
        CompletableFuture<List<Property>> future = inFlight.computeIfAbsent(uuid, this::startFetch);
        if (onLoaded != null) {
            future.thenAccept(textures -> {
                if (!textures.isEmpty()) {
                    onLoaded.accept(textures);
                }
            });
        }
        return future;
    }

    /** 在非主线程（例如 HTTP 唤醒线程）上最多等待指定毫秒，让首次唤醒尽量直接带着真实皮肤入服。 */
    void awaitPrefetch(UUID uuid, long timeoutMillis) {
        CompletableFuture<List<Property>> future = prefetch(uuid, null);
        if (timeoutMillis <= 0L || future.isDone()) {
            return;
        }
        try {
            future.get(timeoutMillis, TimeUnit.MILLISECONDS);
        } catch (TimeoutException ignored) {
            // 超时则放行角色立即入服，后台拉取完成后再补发外观刷新，避免唤醒接口卡顿。
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (Exception failure) {
            LOG.debug("等待服务端角色皮肤预取结束失败（uuid={}）", uuid, failure);
        }
    }

    /** 复制原档案并附带签名纹理属性，避免直接改写原版缓存里共享的 GameProfile 实例。 */
    static GameProfile mergeTextures(GameProfile base, Collection<Property> textures) {
        GameProfile merged = new GameProfile(base.getId(), base.getName());
        merged.getProperties().putAll(base.getProperties());
        if (merged.getProperties().get(TEXTURES_PROPERTY).isEmpty() && !textures.isEmpty()) {
            merged.getProperties().putAll(TEXTURES_PROPERTY, textures);
        }
        return merged;
    }

    @Override
    public void close() {
        closed = true;
        fetcher.shutdownNow();
    }

    private CompletableFuture<List<Property>> startFetch(UUID uuid) {
        return CompletableFuture.supplyAsync(() -> fetchAndCache(uuid), fetcher)
                .whenComplete((ignored, failure) -> inFlight.remove(uuid));
    }

    private List<Property> fetchAndCache(UUID uuid) {
        try {
            Optional<GameProfile> fetched = lookup.fetchSigned(uuid);
            List<Property> textures = fetched
                    .map(profile -> List.copyOf(profile.getProperties().get(TEXTURES_PROPERTY)))
                    .orElse(List.of());
            long ttl = textures.isEmpty() ? missTtlNanos : hitTtlNanos;
            cache.put(uuid, new CachedSkin(textures, clockNanos.getAsLong() + ttl));
            if (!textures.isEmpty()) {
                LOG.debug("已缓存服务端角色签名皮肤（uuid={}，纹理条数={}）", uuid, textures.size());
            }
            return textures;
        } catch (RuntimeException failure) {
            cache.put(uuid, new CachedSkin(List.of(), clockNanos.getAsLong() + missTtlNanos));
            LOG.warn("拉取服务端角色签名皮肤失败，本次将沿用默认外观并在冷却后重试（uuid={}）", uuid, failure);
            return List.of();
        }
    }
}
