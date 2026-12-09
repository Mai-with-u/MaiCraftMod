// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.kernel.event;

import com.google.gson.FieldNamingPolicy;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.google.gson.JsonSerializer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import org.maiwithu.maicraft.kernel.event.CursorLog.CursorStatus;
import org.maiwithu.maicraft.kernel.event.CursorLog.Page;
import org.maiwithu.maicraft.kernel.storage.DocumentStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 基于 {@link DocumentStore} 的滚动持久化事件日志：使用独立存储范围保存每个世界的最近 N 条事件与单调递增游标。
 *
 * <p>服务端角色休眠、被真人顶下线或服务器重启后，重新打开同一世界与主题的日志会沿用同一个 {@code streamId}
 * 并接着上一次的游标递增，保证外部 Agent 重连后可以按上次游标无缝续读离线前最后一批事件，不丢交接与里程碑记录。
 */
public final class StoredEventJournal implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(StoredEventJournal.class);
    /** 文档库里专供事件日志使用的独立范围，与目标运行、世界记忆互不覆盖。 */
    public static final String SCOPE = "event-journal";
    /** 默认保留最近多少条事件。 */
    public static final int DEFAULT_CAPACITY = 256;
    /** 单个主题事件日志文档的字节上限（1 MB），超限时优先挤掉最早条目保证新事件可落盘。 */
    private static final int DOCUMENT_LIMIT = 1024 * 1024;

    private static final Gson FACTS_GSON = new GsonBuilder()
            .setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES)
            .registerTypeHierarchyAdapter(Enum.class,
                    (JsonSerializer<Enum<?>>) (value, type, context) ->
                            new JsonPrimitive(value.name().toLowerCase(Locale.ROOT)))
            .disableHtmlEscaping()
            .create();

    private final DocumentStore documents;
    private final String worldKey;
    private final String topic;
    private final int capacity;
    private final Clock clock;

    private final Deque<Entry> entries = new ArrayDeque<>();
    private String streamId;
    private long latestCursor;
    /** 被叫醒过几次：等着的读者看到它变了就带着眼下这一页返回。 */
    private long wakeups;
    /** 异步合并落盘互斥、最新待写快照与后台写盘单线程；仅经 withAsyncFlush 开启。 */
    private final Object writeLock = new Object();
    private final AtomicReference<JournalSnapshot> pendingSnapshot = new AtomicReference<>();
    private final AtomicBoolean flushScheduled = new AtomicBoolean();
    private final ExecutorService flusher;

    /** 供后台写盘线程编码与预算裁剪的轻量不可变快照。 */
    private record JournalSnapshot(String streamId, long latestCursor, List<Entry> entries) {}

    /** 一条持久化落盘的事件记录。 */
    public record Entry(long cursor, Instant recordedAt, JsonObject payload) {
        public Entry {
            if (cursor < 1) throw new IllegalArgumentException("事件游标必须从 1 开始：" + cursor);
            Objects.requireNonNull(recordedAt, "recordedAt");
            Objects.requireNonNull(payload, "payload");
            payload = payload.deepCopy();
        }
    }

    /** 使用默认保留条数与 UTC 时钟打开指定世界与主题的持久化事件日志。 */
    public StoredEventJournal(DocumentStore documents, String worldKey, String topic) {
        this(documents, worldKey, topic, DEFAULT_CAPACITY, Clock.systemUTC());
    }

    /** 指定保留条数与时钟打开持久化事件日志（同步写盘）；若库里已有记录则直接恢复原有流编号、游标与历史条目。 */
    public StoredEventJournal(DocumentStore documents, String worldKey, String topic, int capacity, Clock clock) {
        this(documents, worldKey, topic, capacity, clock, false);
    }

    /**
     * 启用后台合并去重落盘的持久化事件日志：追加事件只在内存立即推进游标并叫醒等待读者，
     * 实际 SQLite 写盘交由后台单线程合并执行，避免服务端主刻线程因落盘阻塞；
     * 休眠、交接或停服前须调用 {@link #flush()} 或 {@link #close()} 确保待写条目落盘。
     */
    public static StoredEventJournal withAsyncFlush(
            DocumentStore documents, String worldKey, String topic, int capacity, Clock clock) {
        return new StoredEventJournal(documents, worldKey, topic, capacity, clock, true);
    }

    private StoredEventJournal(DocumentStore documents, String worldKey, String topic,
                               int capacity, Clock clock, boolean asyncFlush) {
        this.documents = Objects.requireNonNull(documents, "documents");
        this.worldKey = requireNonBlank(worldKey, "worldKey");
        this.topic = requireNonBlank(topic, "topic");
        if (capacity < 1) throw new IllegalArgumentException("至少保留一条事件：" + capacity);
        this.capacity = capacity;
        this.clock = Objects.requireNonNull(clock, "clock");
        this.flusher = asyncFlush ? Executors.newSingleThreadExecutor(task -> {
            Thread worker = new Thread(task, "maicraft-event-journal-flush-" + this.topic);
            worker.setDaemon(true);
            return worker;
        }) : null;
        loadFromStore();
    }

    /** 当前流编号；跨休眠与重启保持不变，仅在显式重置时更换。 */
    public synchronized String streamId() {
        return streamId;
    }

    /** 当前最新事件游标；尚未写入任何事件时为 0。 */
    public synchronized long latestCursor() {
        return latestCursor;
    }

    /** 追加一条 JSON 事件并落盘（同步或后台合并异步）；超容量时滚动挤掉最早条目，返回分配到单调游标的记录。 */
    public synchronized Entry append(JsonObject payload) {
        Objects.requireNonNull(payload, "payload");
        Instant now = clock.instant();
        if (flusher != null) {
            // 异步模式仅在内存推进游标、按容量滚动并投递轻量快照，JSON 编码与字节预算裁剪全部交给后台单线程合并执行。
            long nextCursor = latestCursor + 1;
            Entry entry = new Entry(nextCursor, now, payload);
            entries.addLast(entry);
            while (entries.size() > capacity) {
                entries.removeFirst();
            }
            latestCursor = nextCursor;
            pendingSnapshot.set(new JournalSnapshot(streamId, latestCursor, List.copyOf(entries)));
            notifyAll();
            scheduleAsyncFlush();
            return entry;
        }
        Entry[] appended = new Entry[1];
        JournalState[] committed = new JournalState[1];
        try {
            // 在文档库写事务里完成读改写；只有事务提交成功后才刷新内存状态，避免回滚或超预算污染游标与缓存。
            documents.update(SCOPE, worldKey, topic, DOCUMENT_LIMIT, existing -> {
                JournalState state = parseState(existing);
                long nextCursor = state.latestCursor + 1;
                Entry entry = new Entry(nextCursor, now, payload);
                state.latestCursor = nextCursor;
                state.entries.addLast(entry);
                String encoded = trimAndEncode(state);
                appended[0] = entry;
                committed[0] = state;
                return encoded;
            });
        } catch (IOException failure) {
            throw new UncheckedIOException("event_journal_write_failed", failure);
        }
        applyState(committed[0]);
        notifyAll();
        return appended[0];
    }

    /** 将一条任务事件（含结构化事实）序列化为 JSON 并追加到滚动持久化日志。 */
    public synchronized Entry appendTaskEvent(TaskEvent event) {
        Objects.requireNonNull(event, "event");
        return append(encodeTaskEventPayload(event));
    }

    /**
     * 按游标读取事件：语义与内存 {@link CursorLog} 一致。
     * <ul>
     *   <li>首次读取（{@code expectedStream == null && afterCursor == 0}）返回最新的 {@code limit} 条；</li>
     *   <li>带着上次的流编号与游标读取，从 {@code afterCursor} 之后连续返回，支持休眠重启后无缝续读；</li>
     *   <li>流编号不匹配或游标超前返回 {@link CursorStatus#STREAM_CHANGED}；</li>
     *   <li>落后太多导致中间条目已被滚动淘汰时返回 {@link CursorStatus#HISTORY_LOST}。</li>
     * </ul>
     */
    public synchronized Page<Entry> read(String expectedStream, long afterCursor, int limit) {
        return read(expectedStream, afterCursor, payload -> true, limit);
    }

    /** 按游标读事件，只要符合条件的事件；游标照样跳过不符合的，语义与不带过滤的读一致。 */
    public synchronized Page<Entry> read(String expectedStream, long afterCursor, Predicate<JsonObject> filter,
                                         int limit) {
        if (afterCursor < 0 || limit < 1) {
            throw new IllegalArgumentException("游标或读取条数不合法：" + afterCursor + "、" + limit);
        }
        boolean changed = (expectedStream != null && !streamId.equals(expectedStream)) || afterCursor > latestCursor;
        boolean first = expectedStream == null && afterCursor == 0;
        long from = changed ? 0 : afterCursor;
        long oldest = entries.isEmpty() ? latestCursor + 1 : entries.peekFirst().cursor();
        boolean lost = !first && !changed && from < oldest - 1;
        List<Entry> matching = new ArrayList<>();
        for (Entry entry : entries) {
            if (entry.cursor() > from && filter.test(entry.payload())) matching.add(entry);
        }
        int start = first ? Math.max(0, matching.size() - limit) : 0;
        int end = Math.min(matching.size(), start + limit);
        List<Entry> slice = matching.subList(start, end);
        boolean hasMore = end < matching.size();
        long nextCursor = hasMore ? slice.get(slice.size() - 1).cursor() : latestCursor;
        CursorStatus status = changed ? CursorStatus.STREAM_CHANGED
                : lost ? CursorStatus.HISTORY_LOST
                : CursorStatus.VALID;
        return new Page<>(streamId, nextCursor, slice, hasMore, status);
    }

    /** 同带过滤条件的等待读，只要全部事件。 */
    public synchronized Page<Entry> read(String expectedStream, long afterCursor, int limit, long waitMillis)
            throws InterruptedException {
        return read(expectedStream, afterCursor, payload -> true, limit, waitMillis);
    }

    /**
     * 按游标读事件；没有可读的事件时最多等 {@code waitMillis} 毫秒，期间来了事件、流换了或被叫醒就立即返回。
     * 等待与重新同步的语义与内存 {@link CursorLog#read} 一致，游标跨重启不失效。
     *
     * @param filter 只要符合的事件；游标照样跳过不符合的
     */
    public synchronized Page<Entry> read(String expectedStream, long afterCursor, Predicate<JsonObject> filter,
                                         int limit, long waitMillis) throws InterruptedException {
        if (afterCursor < 0 || limit < 1 || waitMillis < 0) {
            throw new IllegalArgumentException("游标、条数或等待时间不合法：" + afterCursor + "、" + limit + "、" + waitMillis);
        }
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(waitMillis);
        long woken = wakeups;
        Page<Entry> page = read(expectedStream, afterCursor, filter, limit);
        // 只有"游标有效、确实没有新事件"才值得等；流换了或历史丢了要马上告诉读的一方。
        while (page.events().isEmpty() && page.cursorStatus() == CursorStatus.VALID) {
            long left = deadline - System.nanoTime();
            if (left <= 0) break;
            TimeUnit.NANOSECONDS.timedWait(this, left);
            page = read(expectedStream, afterCursor, filter, limit);
            // 等的时候被叫醒（例如角色换了世界）：不再接着等，带着这一页回去，读的一方当场看到变化。
            if (wakeups != woken) break;
        }
        return page;
    }

    /** 显式开启全新事件流（换新流编号、清空旧条目并把游标归零），用于世界重置。 */
    public synchronized void reset() {
        JournalState fresh = new JournalState(UUID.randomUUID().toString(), 0L, new ArrayDeque<>());
        String encoded = encodeState(fresh).toString();
        synchronized (writeLock) {
            pendingSnapshot.set(null);
            try {
                documents.write(SCOPE, worldKey, topic, encoded, false);
            } catch (IOException failure) {
                throw new UncheckedIOException("event_journal_reset_failed", failure);
            }
        }
        applyState(fresh);
        notifyAll();
    }

    /** 同步冲刷后台待写快照到磁盘，用于休眠、真人交接或停服收尾，保证重连续读零丢事件。 */
    public void flush() {
        if (flusher == null) {
            return;
        }
        synchronized (writeLock) {
            JournalSnapshot latest = pendingSnapshot.getAndSet(null);
            if (latest == null) {
                return;
            }
            writeSnapshotLocked(latest);
        }
    }

    /** 冲刷尚未落盘的事件快照并停止后台写盘线程。 */
    @Override
    public void close() {
        flush();
        if (flusher == null) {
            return;
        }
        flusher.shutdown();
        try {
            if (!flusher.awaitTermination(2, TimeUnit.SECONDS)) {
                flusher.shutdownNow();
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            flusher.shutdownNow();
        }
    }

    private void scheduleAsyncFlush() {
        if (flusher == null || flusher.isShutdown()) {
            return;
        }
        if (flushScheduled.compareAndSet(false, true)) {
            try {
                flusher.execute(this::drainAsyncFlush);
            } catch (RuntimeException rejected) {
                flushScheduled.set(false);
            }
        }
    }

    private void drainAsyncFlush() {
        while (true) {
            flushScheduled.set(false);
            // 先持写锁再取最新快照，保证后台线程与显式 flush 不会乱序用旧快照覆写新快照。
            synchronized (writeLock) {
                JournalSnapshot latest = pendingSnapshot.getAndSet(null);
                if (latest != null) {
                    writeSnapshotLocked(latest);
                }
            }
            if (pendingSnapshot.get() == null || !flushScheduled.compareAndSet(false, true)) {
                return;
            }
        }
    }

    private void writeSnapshotLocked(JournalSnapshot snapshot) {
        try {
            JournalState state = new JournalState(snapshot.streamId(), snapshot.latestCursor(),
                    new ArrayDeque<>(snapshot.entries()));
            String encoded = trimAndEncode(state);
            documents.write(SCOPE, worldKey, topic, encoded, false);
        } catch (IOException | RuntimeException failure) {
            // 写盘失败时若期间没有更新快照则放回待写引用，等下一次写入或 flush 重试。
            pendingSnapshot.compareAndSet(null, snapshot);
            LOG.warn("异步落盘事件日志失败（topic={}），将在下次同步重试", topic, failure);
        }
    }

    /**
     * 叫醒正在等的读者，让它们马上带着眼下这一页返回（没有新事件就是空页）。
     * 用在读的一方要当场知道、却不是一条新事件的变化上（例如角色换了世界，每页都带着角色在哪个世界）。
     */
    public synchronized void wakeReaders() {
        wakeups++;
        notifyAll();
    }

    private void loadFromStore() {
        try {
            String raw = documents.read(SCOPE, worldKey, topic, DOCUMENT_LIMIT);
            if (raw == null || raw.isBlank()) {
                JournalState fresh = new JournalState(UUID.randomUUID().toString(), 0L, new ArrayDeque<>());
                documents.write(SCOPE, worldKey, topic, encodeState(fresh).toString(), true);
                String reloaded = documents.read(SCOPE, worldKey, topic, DOCUMENT_LIMIT);
                applyState(reloaded == null ? fresh : parseState(reloaded));
                return;
            }
            applyState(parseState(raw));
        } catch (IOException failure) {
            throw new UncheckedIOException("event_journal_read_failed", failure);
        }
    }

    private void applyState(JournalState state) {
        this.streamId = state.streamId;
        this.latestCursor = state.latestCursor;
        this.entries.clear();
        this.entries.addAll(state.entries);
    }

    // 超出条数上限或超过文档字节预算时滚动丢弃最早条目，并在绝大多数未超限时仅编码一次直接返回。
    private String trimAndEncode(JournalState state) {
        while (state.entries.size() > capacity) {
            state.entries.removeFirst();
        }
        String encoded = encodeState(state).toString();
        while (state.entries.size() > 1
                && encoded.getBytes(StandardCharsets.UTF_8).length > DOCUMENT_LIMIT) {
            state.entries.removeFirst();
            encoded = encodeState(state).toString();
        }
        return encoded;
    }

    private JournalState parseState(String raw) {
        if (raw == null || raw.isBlank()) {
            String id = streamId != null ? streamId : UUID.randomUUID().toString();
            return new JournalState(id, 0L, new ArrayDeque<>());
        }
        JsonObject root = JsonParser.parseString(raw).getAsJsonObject();
        String id = root.has("stream_id") && !root.get("stream_id").isJsonNull()
                ? root.get("stream_id").getAsString()
                : UUID.randomUUID().toString();
        long latest = root.has("latest_cursor") ? root.get("latest_cursor").getAsLong() : 0L;
        Deque<Entry> restored = new ArrayDeque<>();
        if (root.has("entries") && root.get("entries").isJsonArray()) {
            for (JsonElement element : root.getAsJsonArray("entries")) {
                JsonObject item = element.getAsJsonObject();
                long cursor = item.get("cursor").getAsLong();
                Instant recordedAt = Instant.parse(item.get("recorded_at").getAsString());
                JsonObject payload = item.getAsJsonObject("payload");
                restored.addLast(new Entry(cursor, recordedAt, payload));
                if (cursor > latest) latest = cursor;
            }
        }
        while (restored.size() > capacity) restored.removeFirst();
        return new JournalState(id, latest, restored);
    }

    private static JsonObject encodeState(JournalState state) {
        JsonObject root = new JsonObject();
        root.addProperty("stream_id", state.streamId);
        root.addProperty("latest_cursor", state.latestCursor);
        JsonArray list = new JsonArray();
        for (Entry entry : state.entries) {
            JsonObject item = new JsonObject();
            item.addProperty("cursor", entry.cursor());
            item.addProperty("recorded_at", entry.recordedAt().toString());
            item.add("payload", entry.payload());
            list.add(item);
        }
        root.add("entries", list);
        return root;
    }

    private static JsonObject encodeTaskEventPayload(TaskEvent event) {
        JsonObject json = new JsonObject();
        json.addProperty("kind", event.kind().name().toLowerCase(Locale.ROOT));
        if (event.goalRunId() != TaskEventLog.NO_GOAL) {
            json.addProperty("goal_id", event.goalRunId());
        }
        if (event.ability() != null) {
            json.addProperty("ability", event.ability());
        }
        json.addProperty("message", event.message());
        if (event.status() != null) {
            json.addProperty("status", event.status().name().toLowerCase(Locale.ROOT));
        }
        if (event.selfBrief() != null) {
            json.addProperty("self_brief", event.selfBrief());
        }
        // sequence 一步结束时一并保留后续此刻不用走路就能做的步骤列表，与对外 events 序列化字段保持一致。
        if (!event.readyNow().isEmpty()) {
            JsonArray ready = new JsonArray();
            for (TaskEvent.ReadyStep step : event.readyNow()) {
                JsonObject entry = new JsonObject();
                entry.addProperty("step", step.step());
                entry.addProperty("ability", step.ability());
                if (step.purpose() != null && !step.purpose().isBlank()) {
                    entry.addProperty("purpose", step.purpose());
                }
                entry.addProperty("how", step.how());
                ready.add(entry);
            }
            json.add("ready_now", ready);
        }
        if (event.facts() != null) {
            JsonElement facts = FACTS_GSON.toJsonTree(event.facts());
            if (event.facts().field() != null) {
                json.add(event.facts().field(), facts);
            } else {
                facts.getAsJsonObject().entrySet().forEach(entry -> {
                    if (!json.has(entry.getKey())) json.add(entry.getKey(), entry.getValue());
                });
            }
        }
        return json;
    }

    private static String requireNonBlank(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " 不能为空");
        }
        return value.trim();
    }

    private static final class JournalState {
        final String streamId;
        long latestCursor;
        final Deque<Entry> entries;

        private JournalState(String streamId, long latestCursor, Deque<Entry> entries) {
            this.streamId = streamId;
            this.latestCursor = latestCursor;
            this.entries = entries;
        }
    }
}
