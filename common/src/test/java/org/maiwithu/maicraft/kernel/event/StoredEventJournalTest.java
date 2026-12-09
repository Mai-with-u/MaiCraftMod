// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.kernel.event;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.maiwithu.maicraft.kernel.event.CursorLog.CursorStatus;
import org.maiwithu.maicraft.kernel.event.CursorLog.Page;
import org.maiwithu.maicraft.kernel.event.StoredEventJournal.Entry;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.storage.DocumentStore;

/** 滚动持久化事件日志测试：跨休眠重启按游标续读、滚动淘汰感知、任务事件与归档锚点持久化。 */
class StoredEventJournalTest {

    private static final String WORLD_KEY = "a".repeat(64);
    private static final Clock FIXED_CLOCK = Clock.fixed(Instant.parse("2026-11-29T12:00:00Z"), ZoneOffset.UTC);

    @TempDir
    Path tempDir;

    @Test
    void resumesMonotonicCursorAcrossSleepAndRestart() {
        DocumentStore store = new DocumentStore(tempDir.resolve(DocumentStore.FILE_NAME));
        StoredEventJournal beforeSleep = new StoredEventJournal(store, WORLD_KEY, "self", 16, FIXED_CLOCK);
        String streamId = beforeSleep.streamId();

        Entry first = beforeSleep.appendTaskEvent(new TaskEvent(
                1, TaskEvent.Kind.SESSION_STARTED, TaskEventLog.NO_GOAL, "服务端角色上线", null, null, List.of(),
                new SessionStartedFacts(WORLD_KEY, "minecraft:overworld", RuntimeMode.SERVER_BOT,
                        "0f1e2d3c-4b5a-6978-8796-a5b4c3d2e1f0", "定时巡逻", "服务端角色按计划上线")));
        Entry second = beforeSleep.appendTaskEvent(new TaskEvent(
                2, TaskEvent.Kind.SESSION_HANDOVER, TaskEventLog.NO_GOAL, "真人客户端上线接管", null, null, List.of(),
                new SessionHandoverFacts(WORLD_KEY, "minecraft:overworld", RuntimeMode.SERVER_BOT,
                        "0f1e2d3c-4b5a-6978-8796-a5b4c3d2e1f0", "client_login", "已完成仓库整理并交接",
                        List.of("整理仓库"), List.of("仓库"), List.of("木屋"), 3)));
        assertEquals(1L, first.cursor());
        assertEquals(2L, second.cursor());

        // Agent 休眠前已读到游标 1，漏掉了离线前最后一条交接事件 2。
        Page<Entry> beforeRestartPage = beforeSleep.read(streamId, 0, 1);
        assertEquals(1L, beforeRestartPage.cursor());
        assertTrue(beforeRestartPage.hasMore());

        // 模拟休眠重启：基于同一个 DocumentStore 重新打开 StoredEventJournal。
        StoredEventJournal afterRestart = new StoredEventJournal(store, WORLD_KEY, "self", 16, FIXED_CLOCK);
        assertEquals(streamId, afterRestart.streamId(), "跨休眠重启应沿用同一个流编号");
        assertEquals(2L, afterRestart.latestCursor(), "游标必须单调延续");

        Entry third = afterRestart.appendTaskEvent(new TaskEvent(
                3, TaskEvent.Kind.WORLD_MEMORY_CHANGED, TaskEventLog.NO_GOAL, "新增地标 仓库", null, null, List.of(),
                new WorldMemoryChangedFacts(WORLD_KEY, "minecraft:overworld", RuntimeMode.SERVER_BOT,
                        "0f1e2d3c-4b5a-6978-8796-a5b4c3d2e1f0", "landmark", "仓库", "记录主基地仓库位置")));
        assertEquals(3L, third.cursor());

        // Agent 带着休眠前的 (streamId, cursor=1) 续读，能连续读到事件 2 与事件 3。
        Page<Entry> resumed = afterRestart.read(streamId, beforeRestartPage.cursor(), 10);
        assertEquals(CursorStatus.VALID, resumed.cursorStatus());
        assertEquals(2, resumed.events().size());
        assertEquals(2L, resumed.events().get(0).cursor());
        assertEquals("session_handover", resumed.events().get(0).payload().get("kind").getAsString());
        assertEquals("server_bot", resumed.events().get(0).payload()
                .getAsJsonObject("session_handover").get("runtime_mode").getAsString());
        assertEquals(3L, resumed.events().get(1).cursor());
        assertEquals("world_memory_changed", resumed.events().get(1).payload().get("kind").getAsString());
        assertFalse(resumed.hasMore());
    }

    @Test
    void rollingCapacityEvictsOldestAndReportsHistoryLost() {
        DocumentStore store = new DocumentStore(tempDir.resolve(DocumentStore.FILE_NAME));
        StoredEventJournal journal = new StoredEventJournal(store, WORLD_KEY, "chat", 3, FIXED_CLOCK);
        String streamId = journal.streamId();

        for (int i = 1; i <= 5; i++) {
            JsonObject payload = new JsonObject();
            payload.addProperty("text", "msg-" + i);
            assertEquals(i, journal.append(payload).cursor());
        }

        // 重开实例确认磁盘上也只保留最近 3 条（游标 3、4、5）。
        StoredEventJournal reopened = new StoredEventJournal(store, WORLD_KEY, "chat", 3, FIXED_CLOCK);
        Page<Entry> lagging = reopened.read(streamId, 1, 10);
        assertEquals(CursorStatus.HISTORY_LOST, lagging.cursorStatus());
        assertEquals(3, lagging.events().size());
        assertEquals(3L, lagging.events().get(0).cursor());
        assertEquals(5L, lagging.cursor());
    }

    @Test
    void resetStartsNewStreamAndInvalidatesOldCursor() throws Exception {
        DocumentStore store = new DocumentStore(tempDir.resolve(DocumentStore.FILE_NAME));
        // 写入其他 scope 验证事件日志独立 scope 不会互相覆盖。
        store.write("world-memory", WORLD_KEY, "self", "{\"keep\":true}", false);

        StoredEventJournal journal = new StoredEventJournal(store, WORLD_KEY, "self", 8, FIXED_CLOCK);
        String oldStream = journal.streamId();
        JsonObject event = new JsonObject();
        event.addProperty("kind", "started");
        journal.append(event);

        journal.reset();
        assertNotEquals(oldStream, journal.streamId());
        assertEquals(0L, journal.latestCursor());
        journal.append(event);

        Page<Entry> page = journal.read(oldStream, 1, 10);
        assertEquals(CursorStatus.STREAM_CHANGED, page.cursorStatus());
        assertEquals(1, page.events().size());
        assertEquals("{\"keep\":true}", store.read("world-memory", WORLD_KEY, "self", 1024));
    }

    @Test
    void failedOverBudgetAppendDoesNotPolluteInMemoryCursorOrEntries() {
        DocumentStore store = new DocumentStore(tempDir.resolve(DocumentStore.FILE_NAME));
        StoredEventJournal journal = new StoredEventJournal(store, WORLD_KEY, "self", 8, FIXED_CLOCK);
        String streamId = journal.streamId();

        JsonObject normal = new JsonObject();
        normal.addProperty("kind", "started");
        assertEquals(1L, journal.append(normal).cursor());

        // 单条事件超过 1 MB 文档预算导致事务回滚：内存中的游标与事件缓存不得被提前污染。
        JsonObject oversized = new JsonObject();
        oversized.addProperty("padding", "x".repeat(1_200_000));
        assertThrows(UncheckedIOException.class, () -> journal.append(oversized));

        assertEquals(1L, journal.latestCursor(), "回滚后内存游标必须保持 1");
        Page<Entry> page = journal.read(streamId, 0, 10);
        assertEquals(1, page.events().size());
        assertEquals(1L, page.cursor());
        assertEquals("started", page.events().getFirst().payload().get("kind").getAsString());
    }

    @Test
    void waitingReadReturnsWhenNewEventArrivesOrReadersAreWoken() throws Exception {
        DocumentStore store = new DocumentStore(tempDir.resolve(DocumentStore.FILE_NAME));
        StoredEventJournal journal = new StoredEventJournal(store, WORLD_KEY, "self", 8, FIXED_CLOCK);
        String streamId = journal.streamId();

        // 没有新事件时空手等满一小段就返回，状态仍算游标有效。
        long startedAt = System.nanoTime();
        Page<Entry> idle = journal.read(streamId, 0, 10, 60);
        assertTrue(idle.events().isEmpty());
        assertEquals(CursorStatus.VALID, idle.cursorStatus());
        assertTrue(System.nanoTime() - startedAt < 5_000_000_000L, "空等不该超过远超等待时限的时间");

        // 等待期间来了新事件立即返回；被 wakeReaders 叫醒时也立即带着眼下这一页返回。
        Thread appender = new Thread(() -> {
            try {
                Thread.sleep(50);
                JsonObject payload = new JsonObject();
                payload.addProperty("kind", "started");
                journal.append(payload);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        });
        appender.start();
        Page<Entry> woken = journal.read(streamId, 0, 10, 5_000);
        appender.join();
        assertEquals(1, woken.events().size());

        journal.wakeReaders();
        Page<Entry> wideAwake = journal.read(streamId, 1, 10, 5_000);
        assertTrue(wideAwake.events().isEmpty());
        assertEquals(CursorStatus.VALID, wideAwake.cursorStatus());
    }

    @Test
    void persistsReadyNowStepsForStepFinishedTaskEvent() {
        DocumentStore store = new DocumentStore(tempDir.resolve(DocumentStore.FILE_NAME));
        StoredEventJournal journal = new StoredEventJournal(store, WORLD_KEY, "self", 8, FIXED_CLOCK);
        String streamId = journal.streamId();

        TaskEvent stepFinished = new TaskEvent(
                1, TaskEvent.Kind.STEP_FINISHED, 12L, "第 1 步做完", TaskResult.Status.DONE,
                "在主世界", List.of(new TaskEvent.ReadyStep(3, "maicraft:obtain", "做木剑", "背包合成"),
                        new TaskEvent.ReadyStep(4, "maicraft:chat", "", "直接说话")),
                null, "maicraft:obtain");
        journal.appendTaskEvent(stepFinished);

        StoredEventJournal reopened = new StoredEventJournal(store, WORLD_KEY, "self", 8, FIXED_CLOCK);
        Page<Entry> page = reopened.read(streamId, 0, 10);
        assertEquals(1, page.events().size());
        JsonArray readyNow = page.events().getFirst().payload().getAsJsonArray("ready_now");
        assertEquals(2, readyNow.size());
        JsonObject first = readyNow.get(0).getAsJsonObject();
        assertEquals(3, first.get("step").getAsInt());
        assertEquals("maicraft:obtain", first.get("ability").getAsString());
        assertEquals("做木剑", first.get("purpose").getAsString());
        assertEquals("背包合成", first.get("how").getAsString());
        JsonObject second = readyNow.get(1).getAsJsonObject();
        assertFalse(second.has("purpose"));
        assertEquals("直接说话", second.get("how").getAsString());
    }

    @Test
    void asyncFlushAdvancesCursorImmediatelyAndPersistsOnClose() {
        DocumentStore store = new DocumentStore(tempDir.resolve(DocumentStore.FILE_NAME));
        String streamId;
        try (StoredEventJournal asyncJournal = StoredEventJournal.withAsyncFlush(
                store, WORLD_KEY, "self", 8, FIXED_CLOCK)) {
            streamId = asyncJournal.streamId();
            for (int i = 1; i <= 5; i++) {
                JsonObject event = new JsonObject();
                event.addProperty("seq", i);
                Entry entry = asyncJournal.append(event);
                assertEquals(i, entry.cursor());
            }
            // 写入后内存立即对等待/轮询读者可见，不等待后台写盘完成。
            Page<Entry> livePage = asyncJournal.read(streamId, 0, 10);
            assertEquals(5, livePage.events().size());
            assertEquals(5L, livePage.cursor());
        }

        // close 冲刷结束后，重新打开同一文档库可以按旧游标完整续读。
        StoredEventJournal reopened = new StoredEventJournal(store, WORLD_KEY, "self", 8, FIXED_CLOCK);
        assertEquals(streamId, reopened.streamId());
        assertEquals(5L, reopened.latestCursor());
        Page<Entry> resumed = reopened.read(streamId, 2, 10);
        assertEquals(CursorStatus.VALID, resumed.cursorStatus());
        assertEquals(3, resumed.events().size());
        assertEquals(3L, resumed.events().getFirst().cursor());
        assertEquals(5, resumed.events().getLast().payload().get("seq").getAsInt());
    }

    @Test
    void asyncFlushTrimsRollingCapacityOverPersistentConnection() {
        Path dbFile = tempDir.resolve("persistent-events.sqlite");
        String streamId;
        try (DocumentStore persistent = DocumentStore.persistent(dbFile);
             StoredEventJournal asyncJournal = StoredEventJournal.withAsyncFlush(
                     persistent, WORLD_KEY, "self", 4, FIXED_CLOCK)) {
            streamId = asyncJournal.streamId();
            // 连续追加超出容量上限的事件，验证后台编码与滚动裁剪在长连接下保持游标连续且只保留最新 4 条。
            for (int i = 1; i <= 12; i++) {
                JsonObject event = new JsonObject();
                event.addProperty("seq", i);
                asyncJournal.append(event);
            }
            asyncJournal.flush();
            assertEquals(12L, asyncJournal.latestCursor());
            assertEquals(4, asyncJournal.read(streamId, 0, 10).events().size());
        }

        try (DocumentStore verify = DocumentStore.persistent(dbFile)) {
            StoredEventJournal reopened = new StoredEventJournal(verify, WORLD_KEY, "self", 4, FIXED_CLOCK);
            assertEquals(streamId, reopened.streamId());
            assertEquals(12L, reopened.latestCursor());
            Page<Entry> page = reopened.read(streamId, 8, 10);
            assertEquals(CursorStatus.VALID, page.cursorStatus());
            assertEquals(4, page.events().size());
            assertEquals(9L, page.events().getFirst().cursor());
            assertEquals(12, page.events().getLast().payload().get("seq").getAsInt());
        }
    }
}
