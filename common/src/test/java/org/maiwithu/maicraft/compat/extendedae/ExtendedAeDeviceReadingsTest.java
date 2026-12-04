// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.extendedae;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;

import org.maiwithu.maicraft.compat.ServerDeviceReply;
import org.maiwithu.maicraft.compat.ServerReplyField;
import org.maiwithu.maicraft.game.serverlink.ClientRequest;
import org.maiwithu.maicraft.game.serverlink.ServerReads;

/** 扩展组装器设备读数缓存离线测试：失败重问、旧读数的时刻说明。 */
class ExtendedAeDeviceReadingsTest {

    private static final BlockPos POS = new BlockPos(9, 64, 2);
    private static final long FRESH_MILLIS = 5_000L;

    @Test
    void 一答没答上时马上重问并写明正在重问_失败回答不冒充读数() {
        AtomicLong clock = new AtomicLong(1_000L);
        AtomicInteger askCount = new AtomicInteger();
        ServerReads failingReads = new ServerReads() {
            @Override public boolean available(String operationId) {
                return ExtendedAeDeviceReadings.DEVICE_OPERATION.equals(operationId);
            }

            @Override public Optional<UUID> ask(String operationId, JsonObject body) {
                askCount.incrementAndGet();
                return Optional.of(UUID.randomUUID());
            }

            @Override public Optional<ClientRequest.Snapshot> answer(UUID request) {
                return Optional.of(new ClientRequest.Snapshot(request, ExtendedAeDeviceReadings.DEVICE_OPERATION, 1,
                        false, ClientRequest.Status.FAILED, ClientRequest.Effect.NOT_APPLIED, true,
                        "session_expired", "会话已经轮换", -1, new JsonObject()));
            }
        };
        ExtendedAeDeviceReadings readings = new ExtendedAeDeviceReadings(failingReads, clock::get);

        assertTrue(readings.latest(POS).reply().isEmpty());
        assertEquals(1, askCount.get());
        // 请求失败：马上重问一轮，说明里写明正在重问。
        ExtendedAeDeviceReadings.Latest retrying = readings.latest(POS);
        assertTrue(retrying.reply().isEmpty());
        assertEquals(2, askCount.get());
        assertTrue(retrying.staleness().contains("正在重问"));
    }

    @Test
    void 旧读数在重读期间照交并写明是几秒前的() {
        AtomicLong clock = new AtomicLong(1_000L);
        AtomicInteger askCount = new AtomicInteger();
        JsonObject reply = assemblerReply(120L);
        ServerReads reads = new ServerReads() {
            @Override public boolean available(String operationId) {
                return ExtendedAeDeviceReadings.DEVICE_OPERATION.equals(operationId);
            }

            @Override public Optional<UUID> ask(String operationId, JsonObject body) {
                askCount.incrementAndGet();
                return Optional.of(UUID.randomUUID());
            }

            @Override public Optional<ClientRequest.Snapshot> answer(UUID request) {
                return Optional.of(new ClientRequest.Snapshot(request, ExtendedAeDeviceReadings.DEVICE_OPERATION, 1,
                        false, ClientRequest.Status.SUCCEEDED, ClientRequest.Effect.APPLIED, false, "", "", 1L,
                        reply));
            }
        };
        ExtendedAeDeviceReadings readings = new ExtendedAeDeviceReadings(reads, clock::get);

        assertTrue(readings.latest(POS).reply().isEmpty());
        assertEquals(120L, ServerDeviceReply.integer(readings.latest(POS).reply().orElseThrow(),
                ServerReplyField.integer("crafting_time_mb")).orElse(0L));
        // 过了保质期：先交手里这份旧读数，并写明它是几秒前的、正在重读。
        clock.addAndGet(FRESH_MILLIS + 1_000L);
        ExtendedAeDeviceReadings.Latest stale = readings.latest(POS);
        assertEquals(120L, ServerDeviceReply.integer(stale.reply().orElseThrow(), ServerReplyField.integer("crafting_time_mb")).orElse(0L));
        assertTrue(stale.staleness().contains("秒前"));
        assertTrue(stale.staleness().contains("正在重读"));
        assertTrue(askCount.get() >= 2);
    }

    /** 一份答上的水晶组装器读数。 */
    private static JsonObject assemblerReply(long craftingTime) {
        JsonObject reply = new JsonObject();
        reply.addProperty("found", true);
        JsonObject readings = new JsonObject();
        readings.addProperty("crafting_time_mb", craftingTime);
        reply.add("readings", readings);
        return reply;
    }
}
