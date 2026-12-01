// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.serverlink;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import java.util.UUID;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import org.maiwithu.maicraft.network.ServerOperationException;

/** 进程内直通只读入口的离线测试：核对同步结算、拒绝与异常折算及有界淘汰。 */
class DirectServerReadsTest {

    @Test
    void 开放操作当场结算并可重复读回结果() {
        DirectServerReads reads = new DirectServerReads(
                "mekanism.network"::equals,
                (op, args) -> {
                    JsonObject reply = new JsonObject();
                    reply.addProperty("found", true);
                    reply.addProperty("x", args.get("x").getAsInt());
                    return reply;
                },
                () -> 1234L);

        assertTrue(reads.available("mekanism.network"));
        assertFalse(reads.available("ae2.network"));
        assertFalse(reads.available(""));
        assertFalse(reads.available(null));

        JsonObject request = new JsonObject();
        request.addProperty("x", 42);
        Optional<UUID> id = reads.ask("mekanism.network", request);
        // 发起后修改外部请求对象不应影响已结算的读数。
        request.addProperty("x", 99);

        assertTrue(id.isPresent());
        ClientRequest.Snapshot snapshot = reads.answer(id.get()).orElseThrow();
        assertTrue(snapshot.settled());
        assertEquals(ClientRequest.Status.SUCCEEDED, snapshot.status());
        assertEquals(ClientRequest.Effect.APPLIED, snapshot.effect());
        assertEquals(1234L, snapshot.serverTick());
        assertEquals(42, snapshot.result().get("x").getAsInt());
        assertEquals(snapshot, reads.answer(id.get()).orElseThrow());
    }

    @Test
    void 未开放操作直接返回空且不触发执行() {
        boolean[] called = {false};
        DirectServerReads reads = new DirectServerReads(
                op -> false,
                (op, args) -> {
                    called[0] = true;
                    return new JsonObject();
                });

        assertTrue(reads.ask("mekanism.network", new JsonObject()).isEmpty());
        assertFalse(called[0]);
        assertTrue(reads.answer(null).isEmpty());
    }

    @Test
    void 服务端拒绝与异常折算为已结算的失败快照() {
        DirectServerReads reads = new DirectServerReads(
                op -> true,
                (op, args) -> {
                    if ("reject".equals(op)) {
                        throw ServerOperationException.notApplied("authorization_denied", "策略关闭");
                    }
                    if ("empty".equals(op)) {
                        return null;
                    }
                    throw new IllegalStateException("方块未加载");
                },
                () -> 77L);

        UUID rejectedId = reads.ask("reject", null).orElseThrow();
        ClientRequest.Snapshot rejected = reads.answer(rejectedId).orElseThrow();
        assertEquals(ClientRequest.Status.REJECTED, rejected.status());
        assertEquals("authorization_denied", rejected.code());
        assertEquals("策略关闭", rejected.message());

        UUID emptyId = reads.ask("empty", new JsonObject()).orElseThrow();
        ClientRequest.Snapshot empty = reads.answer(emptyId).orElseThrow();
        assertEquals(ClientRequest.Status.FAILED, empty.status());
        assertEquals("empty_result", empty.code());

        UUID crashedId = reads.ask("crash", new JsonObject()).orElseThrow();
        ClientRequest.Snapshot crashed = reads.answer(crashedId).orElseThrow();
        assertEquals(ClientRequest.Status.FAILED, crashed.status());
        assertEquals("execution_failed", crashed.code());
        assertEquals("方块未加载", crashed.message());
    }

    @Test
    void 超出容量上限后按写入先后淘汰最早的快照() {
        assertThrows(IllegalArgumentException.class,
                () -> new DirectServerReads(op -> true, (op, args) -> new JsonObject(), () -> 0L, 0));

        DirectServerReads reads = new DirectServerReads(
                op -> true,
                (op, args) -> new JsonObject(),
                () -> 10L,
                2);

        UUID first = reads.ask("op", new JsonObject()).orElseThrow();
        UUID second = reads.ask("op", new JsonObject()).orElseThrow();
        UUID third = reads.ask("op", new JsonObject()).orElseThrow();

        assertTrue(reads.answer(first).isEmpty());
        assertTrue(reads.answer(second).isPresent());
        assertTrue(reads.answer(third).isPresent());
    }
}
