// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.kernel.goal;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.maiwithu.maicraft.kernel.ability.AbilityRegistry;
import org.maiwithu.maicraft.kernel.storage.DocumentStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.UnaryOperator;

/**
 * 存在 SQLite 文档库里的目标运行存储：按世界身份分开，退出游戏、换世界、崩溃之后都读得回来。
 *
 * <p>只存还没结束的记录（进行中、等回答、暂停）和编号计数：重启后要恢复的只有它们，结束了的记录一结束就从存盘里拿掉，
 * 结果已经经任务事件交给了宿主。一个世界的记录放在同一个文档里，每次修改在一个事务里读改写，编号只增不减。
 *
 * <p>读回时能力已经不在、参数规格对不上的记录不拿去推进：记一条警告说明是哪个目标、为什么读不回，
 * 并从存盘里拿掉，免得每次进世界都卡在同一条坏记录上。
 */
public final class DocumentGoalRunStore implements GoalRunStore, AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(DocumentGoalRunStore.class);

    /** 文档库里的范围名：目标运行都存这个范围下，与世界记忆等别的用途互不覆盖。 */
    public static final String SCOPE = "goal-runs";

    private static final String DOCUMENT_KEY = "unfinished";
    // 还没结束的目标同时只有寥寥几条（主任务、暂停的、sequence 正在跑的那一步），超出按坏了处理，不做截断。
    private static final int DOCUMENT_LIMIT = 262144;

    /**
     * 每个控制角色的目标存盘最多占多少字节。目标要存盘才能暂停、提问、重启后恢复；几条没结束的目标共用一份
     * {@link #DOCUMENT_LIMIT}，sequence 的每一步还要各存一份，单个目标占到四分之一就不收，免得一个大图纸把后面的下达顶掉。
     */
    public static final int GOAL_LIMIT = DOCUMENT_LIMIT / 4;

    private final DocumentStore documents;
    private final String worldKey;
    private final GoalRunCodec codec;
    /** 异步合并落盘开关下的内存权威缓存：主线程仅更新内存并投递快照，后台单线程合并写盘避免卡刻。 */
    private final Object stateLock = new Object();
    private final Object writeLock = new Object();
    private final AtomicReference<String> pendingJson = new AtomicReference<>();
    private final AtomicBoolean flushScheduled = new AtomicBoolean();
    private final ExecutorService flusher;
    private boolean cacheLoaded;
    private long cachedNextId;
    private final Map<String, JsonObject> cachedRuns = new LinkedHashMap<>();

    /** @param registry 读回时按能力的参数规格重新整理参数；进世界时能力清单已经登记好 */
    public DocumentGoalRunStore(DocumentStore documents, String worldKey, AbilityRegistry registry) {
        this(documents, worldKey, registry, false);
    }

    /**
     * 启用后台合并去重落盘的目标运行存储（服务端与客户端生产入口专用）：
     * 目标领号、启动、推进与结束立即更新内存并把最新快照交后台单线程合并写盘，不阻塞游戏主线程；
     * 休眠、交接、离开世界或停服前须调用 {@link #flush()} 或 {@link #close()} 确保落盘。
     */
    public static DocumentGoalRunStore withAsyncFlush(
            DocumentStore documents, String worldKey, AbilityRegistry registry) {
        return new DocumentGoalRunStore(documents, worldKey, registry, true);
    }

    private DocumentGoalRunStore(DocumentStore documents, String worldKey, AbilityRegistry registry,
                                 boolean asyncFlush) {
        this.documents = Objects.requireNonNull(documents, "documents");
        this.worldKey = Objects.requireNonNull(worldKey, "worldKey");
        this.codec = new GoalRunCodec(Objects.requireNonNull(registry, "registry"));
        this.flusher = asyncFlush ? Executors.newSingleThreadExecutor(task -> {
            Thread worker = new Thread(task, "maicraft-goal-runs-flush");
            worker.setDaemon(true);
            return worker;
        }) : null;
    }

    /**
     * 下达前核对目标存不存得下：超过 {@link #GOAL_LIMIT} 时给一句说清多大、怎么办的话，存得下为空。
     * 大的几乎都是直接塞进参数的逐格 cells、整张图纸或蓝图，先用 design 存成图纸再按 design_id 下达就小了。
     */
    public static Optional<String> tooLargeToSave(Goal goal) {
        int bytes = GoalRunCodec.savedBytes(goal);
        if (bytes <= GOAL_LIMIT) return Optional.empty();
        return Optional.of("这个目标太大存不下：整份约 " + kilobytes(bytes) + " KB，每个目标存盘最多 "
                + kilobytes(GOAL_LIMIT) + " KB（目标要存盘才能暂停、提问、重启后接着做）。"
                + "参数里的逐格 cells、整张图纸或蓝图先用 design 存成图纸，再按 design_id 下达；或把它拆成几块分几次下达");
    }

    private static long kilobytes(int bytes) {
        return Math.round(bytes / 1024.0);
    }

    @Override public long nextId() {
        if (flusher != null) {
            synchronized (stateLock) {
                ensureCacheLoadedLocked();
                cachedNextId++;
                enqueueAsyncFlush(encodeCacheLocked());
                return cachedNextId;
            }
        }
        long[] next = new long[1];
        modify(book -> {
            next[0] = book.has("next_id") ? book.get("next_id").getAsLong() + 1 : 1;
            book.addProperty("next_id", next[0]);
            return book;
        });
        return next[0];
    }

    @Override public void save(GoalRun run) {
        JsonObject encoded = run.unfinished() ? codec.encode(run) : null;
        if (flusher != null) {
            String key = Long.toString(run.id());
            synchronized (stateLock) {
                ensureCacheLoadedLocked();
                JsonObject previous = encoded != null ? cachedRuns.put(key, encoded) : cachedRuns.remove(key);
                String snapshot = encodeCacheLocked();
                if (snapshot.getBytes(StandardCharsets.UTF_8).length > DOCUMENT_LIMIT) {
                    // 超出整份文档预算时恢复内存缓存，保持与同步事务回滚一致。
                    if (previous != null) cachedRuns.put(key, previous);
                    else cachedRuns.remove(key);
                    throw new UncheckedIOException("goal_runs_write_failed", new IOException("document_exceeds_budget"));
                }
                enqueueAsyncFlush(snapshot);
            }
            return;
        }
        modify(book -> {
            JsonObject runs = runs(book);
            String key = Long.toString(run.id());
            // 结束了就从存盘里拿掉：重启后不再有它的事；没结束的整条覆盖成此刻的样子。
            runs.remove(key);
            if (encoded != null) runs.add(key, encoded);
            return book;
        });
    }

    @Override public List<GoalRun> unfinished() {
        if (flusher != null) {
            synchronized (stateLock) {
                ensureCacheLoadedLocked();
                List<GoalRun> found = new ArrayList<>();
                List<String> unreadable = new ArrayList<>();
                for (Map.Entry<String, JsonObject> entry : cachedRuns.entrySet()) {
                    try {
                        found.add(codec.decode(entry.getValue()));
                    } catch (GoalRunCodec.Unreadable problem) {
                        LOG.warn("目标运行 {} 的存盘读不回，不再恢复它：{}", entry.getKey(), problem.getMessage());
                        unreadable.add(entry.getKey());
                    }
                }
                if (!unreadable.isEmpty()) {
                    unreadable.forEach(cachedRuns::remove);
                    enqueueAsyncFlush(encodeCacheLocked());
                }
                found.sort(Comparator.comparingLong(GoalRun::id));
                return List.copyOf(found);
            }
        }
        JsonObject book = readBook();
        List<GoalRun> found = new ArrayList<>();
        List<String> unreadable = new ArrayList<>();
        for (Map.Entry<String, JsonElement> entry : runs(book).entrySet()) {
            try {
                found.add(codec.decode(entry.getValue().getAsJsonObject()));
            } catch (GoalRunCodec.Unreadable problem) {
                LOG.warn("目标运行 {} 的存盘读不回，不再恢复它：{}", entry.getKey(), problem.getMessage());
                unreadable.add(entry.getKey());
            }
        }
        if (!unreadable.isEmpty()) {
            modify(current -> {
                unreadable.forEach(runs(current)::remove);
                return current;
            });
        }
        // 按编号排就是按下达的先后。
        found.sort(Comparator.comparingLong(GoalRun::id));
        return List.copyOf(found);
    }

    /** 同步冲刷挂起的目标运行快照落盘，供休眠、交接或停服前收尾调用。 */
    public void flush() {
        if (flusher == null) return;
        synchronized (writeLock) {
            String latest = pendingJson.getAndSet(null);
            if (latest == null) return;
            writeEncodedLocked(latest);
        }
    }

    /** 清空内存缓存与未落盘快照，下次访问时从文档库重读，供权威同步合入或角色唤醒交接时调用。 */
    public void reload() {
        if (flusher == null) return;
        pendingJson.set(null);
        // 统一先取写锁再取状态锁，防止在途后台写盘把旧快照覆写回刚同步的新权威库。
        synchronized (writeLock) {
            synchronized (stateLock) {
                pendingJson.set(null);
                cacheLoaded = false;
                cachedNextId = 0L;
                cachedRuns.clear();
            }
        }
    }

    /** 先同步落盘剩余目标快照，再干净停止后台写盘线程。 */
    @Override
    public void close() {
        flush();
        if (flusher == null) return;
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

    private void ensureCacheLoadedLocked() {
        if (cacheLoaded) return;
        JsonObject book = readBook();
        cachedNextId = book.has("next_id") ? book.get("next_id").getAsLong() : 0L;
        cachedRuns.clear();
        for (Map.Entry<String, JsonElement> entry : runs(book).entrySet()) {
            if (entry.getValue().isJsonObject()) {
                cachedRuns.put(entry.getKey(), entry.getValue().getAsJsonObject().deepCopy());
            }
        }
        cacheLoaded = true;
    }

    private String encodeCacheLocked() {
        JsonObject book = new JsonObject();
        book.addProperty("next_id", cachedNextId);
        JsonObject runs = new JsonObject();
        cachedRuns.forEach((key, value) -> runs.add(key, value.deepCopy()));
        book.add("runs", runs);
        return book.toString();
    }

    private void enqueueAsyncFlush(String snapshot) {
        pendingJson.set(snapshot);
        if (flusher.isShutdown()) return;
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
            synchronized (writeLock) {
                String latest = pendingJson.getAndSet(null);
                if (latest != null) {
                    writeEncodedLocked(latest);
                }
            }
            if (pendingJson.get() == null || !flushScheduled.compareAndSet(false, true)) {
                return;
            }
        }
    }

    private void writeEncodedLocked(String encoded) {
        try {
            documents.write(SCOPE, worldKey, DOCUMENT_KEY, encoded, false);
        } catch (IOException | RuntimeException failure) {
            pendingJson.compareAndSet(null, encoded);
            LOG.warn("异步落盘目标运行状态失败，将在下次写入或 flush 重试", failure);
        }
    }

    private static JsonObject runs(JsonObject book) {
        if (!book.has("runs")) book.add("runs", new JsonObject());
        return book.getAsJsonObject("runs");
    }

    // 每次修改都整份读出、改好、在文档库的一个事务里写回。
    private void modify(UnaryOperator<JsonObject> change) {
        try {
            documents.update(SCOPE, worldKey, DOCUMENT_KEY, DOCUMENT_LIMIT,
                    text -> change.apply(parse(text)).toString());
        } catch (IOException failure) {
            throw new UncheckedIOException("goal_runs_write_failed", failure);
        }
    }

    private JsonObject readBook() {
        try {
            return parse(documents.read(SCOPE, worldKey, DOCUMENT_KEY, DOCUMENT_LIMIT));
        } catch (IOException failure) {
            throw new UncheckedIOException("goal_runs_read_failed", failure);
        }
    }

    private static JsonObject parse(String text) {
        return text == null || text.isBlank() ? new JsonObject() : JsonParser.parseString(text).getAsJsonObject();
    }
}
