// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.kernel.event;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.maiwithu.maicraft.kernel.event.CursorLog.CursorStatus;
import org.maiwithu.maicraft.kernel.storage.DocumentStore;

/**
 * 内存 {@link CursorLog} 与持久化 {@link StoredEventJournal} 的读侧语义必须一致：
 * 同一组续读、分页、过滤、重新对齐、等待与叫醒场景对两种存储各跑一遍，
 * 收拢两份读侧实现前后这一组断言都不得变。
 */
class CursorReadSemanticsTest {

    private static final String WORLD_KEY = "a".repeat(64);
    private static final Clock FIXED_CLOCK = Clock.fixed(Instant.parse("2026-11-29T12:00:00Z"), ZoneOffset.UTC);
    private static final Predicate<JsonObject> ALL = event -> true;
    private static final Predicate<JsonObject> ONLY_A = event -> "a".equals(event.get("marker").getAsString());

    @TempDir
    Path tempDir;

    /** 一页的读回视图：两种存储的页都转成这一种样子，断言才能逐字段对比。 */
    record TestPage(String streamId, long cursor, List<JsonObject> events, boolean hasMore, CursorStatus status) {}

    /** 被测流：读、记一条、换流、叫醒读者，两种存储各包一份。 */
    private interface TestStream extends AutoCloseable {
        String streamId();

        TestPage read(String expectedStream, long afterCursor, Predicate<JsonObject> filter, int limit,
                      long waitMillis) throws InterruptedException;

        /** 记一条带标记的事件，游标由流分配；返回分配到的游标。 */
        long append(String marker);

        void restart();

        void wakeReaders();

        @Override default void close() { }
    }

    /** 内存版被测流：事件带上游标字段供读取器提取。 */
    private static TestStream inMemory(int capacity) {
        CursorLog<JsonObject> log = new CursorLog<>(capacity, event -> event.get("cursor").getAsLong());
        return new TestStream() {
            @Override public String streamId() { return log.streamId(); }

            @Override public TestPage read(String expectedStream, long afterCursor, Predicate<JsonObject> filter,
                    int limit, long waitMillis) throws InterruptedException {
                return memoryPage(log.read(expectedStream, afterCursor, filter, limit, waitMillis));
            }

            @Override public long append(String marker) {
                JsonObject event = log.append(cursor -> event(cursor, marker));
                return event.get("cursor").getAsLong();
            }

            @Override public void restart() { log.restart(); }

            @Override public void wakeReaders() { log.wakeReaders(); }
        };
    }

    /** 持久化版被测流：同步落盘（不经延迟刷盘器），读回的页带每条事件落库时的载荷。 */
    private TestStream stored(int capacity, String name) {
        DocumentStore documents = new DocumentStore(tempDir.resolve(name + "-" + DocumentStore.FILE_NAME));
        StoredEventJournal journal = new StoredEventJournal(documents, WORLD_KEY, "self", capacity, FIXED_CLOCK);
        return new TestStream() {
            @Override public String streamId() { return journal.streamId(); }

            @Override public TestPage read(String expectedStream, long afterCursor, Predicate<JsonObject> filter,
                    int limit, long waitMillis) throws InterruptedException {
                // 持久化流按落库载荷过滤：把统一的 payload 过滤适配成 Entry 过滤。
                return journalPage(journal.read(expectedStream, afterCursor,
                        entry -> filter.test(entry.payload()), limit, waitMillis));
            }

            @Override public long append(String marker) {
                JsonObject payload = new JsonObject();
                payload.addProperty("marker", marker);
                return journal.append(payload).cursor();
            }

            @Override public void restart() { journal.reset(); }

            @Override public void wakeReaders() { journal.wakeReaders(); }
        };
    }

    private static TestPage memoryPage(CursorLog.Page<JsonObject> page) {
        return new TestPage(page.streamId(), page.cursor(), page.events(), page.hasMore(), page.cursorStatus());
    }

    private static TestPage journalPage(CursorLog.Page<StoredEventJournal.Entry> page) {
        List<JsonObject> events = page.events().stream().map(StoredEventJournal.Entry::payload).toList();
        return new TestPage(page.streamId(), page.cursor(), events, page.hasMore(), page.cursorStatus());
    }

    /** 一条测试事件：内存版游标写在事件里，持久化版游标由日志分配。 */
    private static JsonObject event(long cursor, String marker) {
        JsonObject event = new JsonObject();
        event.addProperty("cursor", cursor);
        event.addProperty("marker", marker);
        return event;
    }

    /** 同一组场景对两种存储各跑一遍。 */
    private List<TestStream> both(int capacity, String storedName) {
        return List.of(inMemory(capacity), stored(capacity, storedName));
    }

    @Test
    void 首读给最近几页_带进度分页不跳不重_过滤跳过但游标照推进() throws Exception {
        for (TestStream stream : both(8, "paging")) {
            for (String marker : List.of("a", "b", "c", "d", "e")) {
                stream.append(marker);
            }
            String streamId = stream.streamId();

            // 第一次读手上没有进度：只给最近的 limit 条，游标落在最新一条。
            TestPage first = stream.read(null, 0, ALL, 3, 0);
            assertEquals(CursorStatus.VALID, first.status(), "读到意外的一页");
            assertEquals(3, first.events().size());
            assertEquals("c", first.events().get(0).get("marker").getAsString());
            assertEquals("e", first.events().get(2).get("marker").getAsString());
            assertEquals(5L, first.cursor());
            assertFalse(first.hasMore());

            // 带着进度读：从进度之后连续给，一页没给完时说明还有更多。
            TestPage second = stream.read(streamId, 1L, ALL, 2, 0);
            assertEquals(2, second.events().size());
            assertEquals("b", second.events().get(0).get("marker").getAsString());
            assertEquals(3L, second.cursor());
            assertTrue(second.hasMore());

            TestPage third = stream.read(second.streamId(), second.cursor(), ALL, 2, 0);
            assertEquals(2, third.events().size());
            assertEquals("e", third.events().get(1).get("marker").getAsString());
            assertFalse(third.hasMore());
            assertEquals(5L, third.cursor());

            // 过滤读：不符合的跳过，但游标照样停在最新一条上。
            TestPage filtered = stream.read(streamId, 0L, ONLY_A, 10, 0);
            assertEquals(CursorStatus.VALID, filtered.status());
            assertEquals(List.of("a"), markers(filtered));
            assertEquals(5L, filtered.cursor());
            assertFalse(filtered.hasMore());
            stream.close();
        }
    }

    @Test
    void 流换了与游标超前按换流对齐_落后太多如实报告丢历史() throws Exception {
        for (TestStream stream : both(3, "lost")) {
            for (int i = 0; i < 5; i++) {
                stream.append("m" + i);
            }
            String streamId = stream.streamId();

            // 落后太多：中间的已经被挤掉，如实报告丢历史，从还留着的最早一条接着给。
            TestPage lost = stream.read(streamId, 1L, ALL, 10, 0);
            assertEquals(CursorStatus.HISTORY_LOST, lost.status());
            assertEquals(List.of("m2", "m3", "m4"), markers(lost));
            assertEquals(5L, lost.cursor());

            // 拿着旧流的进度来读：进度作废，从这一轮的开头重新给。
            stream.restart();
            stream.append("fresh");
            TestPage changed = stream.read(streamId, 2L, ALL, 10, 0);
            assertEquals(CursorStatus.STREAM_CHANGED, changed.status());
            assertEquals(stream.streamId(), changed.streamId());
            assertEquals(1, changed.events().size());
            assertEquals("fresh", changed.events().get(0).get("marker").getAsString());

            // 游标比最新的还大：同样按换流处理，从头给。
            TestPage ahead = stream.read(stream.streamId(), 99L, ALL, 10, 0);
            assertEquals(CursorStatus.STREAM_CHANGED, ahead.status());
            assertEquals(1, ahead.events().size());
            stream.close();
        }
    }

    @Test
    void 没有新事件等满时限空页返回_来了事件立即带着返回() throws Exception {
        for (TestStream stream : both(8, "waiting")) {
            long latest = stream.append("first");
            String streamId = stream.streamId();

            long startedAt = System.nanoTime();
            TestPage idle = stream.read(streamId, latest, ALL, 5, 80);
            long idleMillis = (System.nanoTime() - startedAt) / 1_000_000;
            assertTrue(idle.events().isEmpty(), "读到意外的一页");
            assertEquals(CursorStatus.VALID, idle.status());
            assertEquals(latest, idle.cursor());
            assertTrue(idleMillis < 2_000, "空等不该远超等待时限，实际 " + idleMillis + " 毫秒");

            CompletableFuture<TestPage> waiting = waitingRead(stream, streamId, latest);
            Thread.sleep(50);
            long appended = stream.append("later");
            TestPage woken = waiting.get(5, TimeUnit.SECONDS);
            assertEquals(1, woken.events().size());
            assertEquals("later", woken.events().get(0).get("marker").getAsString());
            assertEquals(appended, woken.cursor());
            stream.close();
        }
    }

    @Test
    void 等待中被叫醒或流换了都立即带着眼下一页返回() throws Exception {
        for (TestStream stream : both(8, "wake-or-restart")) {
            long latest = stream.append("first");
            String streamId = stream.streamId();

            // 等待中被 wakeReaders 叫醒：不再接着等，当场带着空页返回（没有新事件就是空页）。
            CompletableFuture<TestPage> sleeping = waitingRead(stream, streamId, latest);
            Thread.sleep(50);
            long startedAt = System.nanoTime();
            stream.wakeReaders();
            TestPage woken = sleeping.get(5, TimeUnit.SECONDS);
            long wakeMillis = (System.nanoTime() - startedAt) / 1_000_000;
            assertTrue(woken.events().isEmpty(), "读到意外的一页");
            assertEquals(CursorStatus.VALID, woken.status());
            assertTrue(wakeMillis < 2_000, "被叫醒后不该等满时限，实际 " + wakeMillis + " 毫秒");

            // 等待中流换了：同样当场返回，并告诉读的一方进度作废。
            CompletableFuture<TestPage> waitingRestart = waitingRead(stream, streamId, latest);
            Thread.sleep(50);
            startedAt = System.nanoTime();
            stream.restart();
            TestPage restarted = waitingRestart.get(5, TimeUnit.SECONDS);
            long restartMillis = (System.nanoTime() - startedAt) / 1_000_000;
            assertEquals(CursorStatus.STREAM_CHANGED, restarted.status());
            assertEquals(stream.streamId(), restarted.streamId());
            assertTrue(restartMillis < 2_000, "流换后不该等满时限，实际 " + restartMillis + " 毫秒");
            stream.close();
        }
    }

    @Test
    void 游标条数或等待时间不合法时两种存储都当场拒绝() {
        for (TestStream stream : both(8, "invalid")) {
            String streamId = stream.streamId();
            assertThrows(IllegalArgumentException.class, () -> stream.read(streamId, -1L, ALL, 1, 0));
            assertThrows(IllegalArgumentException.class, () -> stream.read(streamId, 0L, ALL, 0, 0));
            assertThrows(IllegalArgumentException.class, () -> stream.read(streamId, 0L, ALL, 1, -1L));
            stream.close();
        }
    }

    /** 在另一条线程上发起一次等待读；主线程稍后再动流。 */
    private static CompletableFuture<TestPage> waitingRead(TestStream stream, String streamId, long afterCursor) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                return stream.read(streamId, afterCursor, ALL, 5, 5_000);
            } catch (InterruptedException interrupted) {
                throw new IllegalStateException(interrupted);
            }
        });
    }

    /** 一页里的事件标记，按发生顺序。 */
    private static List<String> markers(TestPage page) {
        return page.events().stream().map(event -> event.get("marker").getAsString()).toList();
    }
}
