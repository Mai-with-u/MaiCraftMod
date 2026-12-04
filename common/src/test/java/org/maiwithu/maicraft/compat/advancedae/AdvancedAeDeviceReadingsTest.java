// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.advancedae;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;

import org.maiwithu.maicraft.compat.ServerDeviceReply;
import org.maiwithu.maicraft.compat.advancedae.AdvancedAeReplyFields;
import org.maiwithu.maicraft.game.serverlink.ClientRequest;
import org.maiwithu.maicraft.game.serverlink.ServerReads;

/** 反应仓服务端读数缓存离线测试：失败重问、旧读数的时刻说明与主动失效。 */
class AdvancedAeDeviceReadingsTest {

    private static final BlockPos POS = new BlockPos(3, 64, 7);
    private static final long FRESH_MILLIS = 5_000L;

    @Test
    void 一答没答上时马上重问并写明正在重问_读数不给失败回答冒充() {
        AtomicLong clock = new AtomicLong(1_000L);
        AtomicInteger askCount = new AtomicInteger();
        AtomicReference<UUID> lastRequest = new AtomicReference<>();
        ServerReads failingReads = new ServerReads() {
            @Override public boolean available(String operationId) {
                return AdvancedAeDeviceReadings.DEVICE_OPERATION.equals(operationId);
            }

            @Override public Optional<UUID> ask(String operationId, JsonObject body) {
                UUID id = UUID.randomUUID();
                lastRequest.set(id);
                askCount.incrementAndGet();
                return Optional.of(id);
            }

            @Override public Optional<ClientRequest.Snapshot> answer(UUID request) {
                return Optional.of(new ClientRequest.Snapshot(request, AdvancedAeDeviceReadings.DEVICE_OPERATION, 1,
                        false, ClientRequest.Status.FAILED, ClientRequest.Effect.NOT_APPLIED, true,
                        "session_expired", "会话已经轮换", -1, new JsonObject()));
            }
        };
        AdvancedAeDeviceReadings readings = new AdvancedAeDeviceReadings(failingReads, clock::get);

        // 首次问出去，回答在途：没有读数。
        assertTrue(readings.latest(POS).reply().isEmpty());
        assertEquals(1, askCount.get());
        // 请求失败：马上重问一轮，失败原因不冒充读数，说明里写明正在重问。
        AdvancedAeDeviceReadings.Latest retrying = readings.latest(POS);
        assertTrue(retrying.reply().isEmpty());
        assertEquals(2, askCount.get());
        assertTrue(retrying.staleness().contains("正在重问"));
        // 一直失败就一直交不出读数，不把失败当现状缓存。
        assertTrue(readings.latest(POS).reply().isEmpty());
        assertTrue(askCount.get() >= 3);
    }

    @Test
    void 旧读数在重读期间照交并写明是几秒前的() {
        AtomicLong clock = new AtomicLong(1_000L);
        AtomicReference<JsonObject> reply = new AtomicReference<>(chamberReply(800L));
        AtomicInteger askCount = new AtomicInteger();
        ServerReads reads = new ServerReads() {
            @Override public boolean available(String operationId) {
                return AdvancedAeDeviceReadings.DEVICE_OPERATION.equals(operationId);
            }

            @Override public Optional<UUID> ask(String operationId, JsonObject body) {
                UUID id = UUID.randomUUID();
                askCount.incrementAndGet();
                return Optional.of(id);
            }

            @Override public Optional<ClientRequest.Snapshot> answer(UUID request) {
                return Optional.of(new ClientRequest.Snapshot(request, AdvancedAeDeviceReadings.DEVICE_OPERATION, 1,
                        false, ClientRequest.Status.SUCCEEDED, ClientRequest.Effect.APPLIED, false, "", "", 1L,
                        reply.get()));
            }
        };
        AdvancedAeDeviceReadings readings = new AdvancedAeDeviceReadings(reads, clock::get);

        assertTrue(readings.latest(POS).reply().isEmpty());
        assertEquals(800L, ServerDeviceReply.integer(readings.latest(POS).reply().orElseThrow(),
                AdvancedAeReplyFields.INPUT_FLUID_MB).orElse(0L));
        // 过了保质期：先交手里这份旧读数，并写明它是几秒前的、正在重读。
        clock.addAndGet(FRESH_MILLIS + 1_000L);
        AdvancedAeDeviceReadings.Latest stale = readings.latest(POS);
        assertEquals(800L, ServerDeviceReply.integer(stale.reply().orElseThrow(), AdvancedAeReplyFields.INPUT_FLUID_MB).orElse(0L));
        assertTrue(stale.staleness().contains("秒前"));
        assertTrue(stale.staleness().contains("正在重读"));
        assertTrue(askCount.get() >= 2);
    }

    @Test
    void 主动失效后保质期内也重新问() {
        AtomicLong clock = new AtomicLong(1_000L);
        AtomicInteger askCount = new AtomicInteger();
        AtomicReference<UUID> lastRequest = new AtomicReference<>();
        ServerReads reads = new ServerReads() {
            @Override public boolean available(String operationId) {
                return AdvancedAeDeviceReadings.DEVICE_OPERATION.equals(operationId);
            }

            @Override public Optional<UUID> ask(String operationId, JsonObject body) {
                UUID id = UUID.randomUUID();
                lastRequest.set(id);
                askCount.incrementAndGet();
                return Optional.of(id);
            }

            @Override public Optional<ClientRequest.Snapshot> answer(UUID request) {
                if (!request.equals(lastRequest.get())) return Optional.empty();
                return Optional.of(new ClientRequest.Snapshot(request, AdvancedAeDeviceReadings.DEVICE_OPERATION, 1,
                        false, ClientRequest.Status.SUCCEEDED, ClientRequest.Effect.APPLIED, false, "", "", 1L,
                        chamberReply(500L)));
            }
        };
        AdvancedAeDeviceReadings readings = new AdvancedAeDeviceReadings(reads, clock::get);

        assertTrue(readings.latest(POS).reply().isEmpty());
        assertEquals(1, askCount.get());
        readings.invalidate(POS);
        // 清罐这类状态变更后旧读数不再可信：保质期内也重问。
        readings.latest(POS);
        assertEquals(2, askCount.get());
    }

    /** 一份答上的反应仓读数：输入槽存着 800 mB 水（或按 amount 给的量）。 */
    private static JsonObject chamberReply(long amountMb) {
        JsonObject reply = new JsonObject();
        reply.addProperty("found", true);
        JsonObject readings = new JsonObject();
        readings.addProperty("input_fluid", "minecraft:water");
        readings.addProperty("input_fluid_mb", amountMb);
        reply.add("readings", readings);
        return reply;
    }
}
