// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.server.bot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.authlib.GameProfile;
import com.mojang.authlib.properties.Property;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/** 服务端角色签名皮肤异步预取与缓存测试：覆盖缓存命中合并、失败短冷却、超时放行与防改写原档案。 */
class ServerBotSkinsTest {

    @Test
    void prefetchesSignedTexturesCachesHitAndMergesWithoutMutatingBase() throws Exception {
        UUID uuid = UUID.fromString("8f679d09-b566-420f-9347-4df6514d0352");
        Property signedTexture = new Property("textures", "eyJ0ZXh0dXJlcyI6e319", "sig-123");
        AtomicInteger fetchCount = new AtomicInteger();
        AtomicLong clock = new AtomicLong(1_000L);

        try (ServerBotSkins skins = new ServerBotSkins(id -> {
            fetchCount.incrementAndGet();
            GameProfile remote = new GameProfile(id, "Maikana");
            remote.getProperties().put("textures", signedTexture);
            return Optional.of(remote);
        }, clock::get, 60_000L, 10_000L)) {
            GameProfile bare = new GameProfile(uuid, "Maikana");
            assertTrue(skins.applyCachedTextures(bare).getProperties().isEmpty(), "预取前不应阻塞拉网");

            skins.awaitPrefetch(uuid, 2_000L);
            assertEquals(1, fetchCount.get());

            GameProfile merged = skins.applyCachedTextures(bare);
            assertEquals(List.of(signedTexture), List.copyOf(merged.getProperties().get("textures")));
            assertTrue(bare.getProperties().isEmpty(), "合并纹理不能改写原档案实例");

            // TTL 内再次预取直接走缓存，不重复打会话服务。
            AtomicReference<List<Property>> callbackTextures = new AtomicReference<>();
            skins.prefetch(uuid, callbackTextures::set).get(2, TimeUnit.SECONDS);
            assertEquals(1, fetchCount.get());
            assertEquals(List.of(signedTexture), callbackTextures.get());

            // 过期后再触发一次新的拉取。
            clock.addAndGet(61_000L);
            skins.awaitPrefetch(uuid, 2_000L);
            assertEquals(2, fetchCount.get());
        }
    }

    @Test
    void cachesLookupFailureDuringCooldownAndDoesNotBlockWhenTimedOut() throws Exception {
        UUID uuid = UUID.randomUUID();
        AtomicInteger fetchCount = new AtomicInteger();
        AtomicLong clock = new AtomicLong(1_000L);

        try (ServerBotSkins skins = new ServerBotSkins(id -> {
            fetchCount.incrementAndGet();
            throw new IllegalStateException("mojang unavailable");
        }, clock::get, 60_000L, 10_000L)) {
            skins.awaitPrefetch(uuid, 2_000L);
            assertEquals(1, fetchCount.get());
            // 失败冷却期内直接跳过重复请求。
            skins.awaitPrefetch(uuid, 2_000L);
            assertEquals(1, fetchCount.get());
            assertTrue(skins.applyCachedTextures(new GameProfile(uuid, "OfflineBot")).getProperties().isEmpty());
        }

        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch arrived = new CountDownLatch(1);
        Property lateTexture = new Property("textures", "late-val", "late-sig");
        try (ServerBotSkins slowSkins = new ServerBotSkins(id -> {
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            GameProfile remote = new GameProfile(id, "SlowBot");
            remote.getProperties().put("textures", lateTexture);
            return Optional.of(remote);
        }, clock::get, 60_000L, 10_000L)) {
            // 超时后立即返回不阻塞唤醒，待后台完成后触发补刷回调。
            slowSkins.awaitPrefetch(uuid, 30L);
            slowSkins.prefetch(uuid, textures -> arrived.countDown());
            release.countDown();
            assertTrue(arrived.await(2, TimeUnit.SECONDS), "后台拉取完成后应触发补刷回调");
        }
    }
}
