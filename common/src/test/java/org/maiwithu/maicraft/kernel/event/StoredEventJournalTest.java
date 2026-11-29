// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.kernel.event;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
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
}
