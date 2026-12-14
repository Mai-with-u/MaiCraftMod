// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.kernel.event;

import java.util.Collection;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.ToLongFunction;
import org.maiwithu.maicraft.kernel.event.CursorLog.CursorStatus;
import org.maiwithu.maicraft.kernel.event.CursorLog.Page;

/**
 * 按游标读的一页怎么算、没有新事件时怎么等：内存 {@link CursorLog} 与持久化 {@link StoredEventJournal}
 * 的读侧共用这一份，两种存储对同一进度给出同样的页。
 * 页只反映调用方锁内看到的事件，等待在调用方传进来的锁对象上定时等待（先放锁再醒来重读）。
 */
final class CursorPages {

    private CursorPages() { }

    /** 读取参数不合法就当场拒绝：负游标、不足一页、负等待时间都不给读。 */
    static void checkReadArguments(long afterCursor, int limit, long waitMillis) {
        if (afterCursor < 0 || limit < 1 || waitMillis < 0) {
            throw new IllegalArgumentException(
                    "游标、条数或等待时间不合法：" + afterCursor + "、" + limit + "、" + waitMillis);
        }
    }

    /**
     * 算出读的一方该拿的这一页：流编号对不上或游标超前按换流从头给；落后太多如实报告丢历史；
     * 第一次读手上没有进度时只给最近的 limit 条，带着进度读从进度之后连续给。
     * 调用方要持有流自己的锁再进来，保证这一页是锁内一致的样子。
     */
    static <E> Page<E> page(String streamId, long latestCursor, Collection<E> retained, ToLongFunction<E> cursorOf,
                            String expectedStream, long afterCursor, Predicate<E> filter, int limit) {
        if (afterCursor < 0 || limit < 1) {
            throw new IllegalArgumentException("游标或读取条数不合法：" + afterCursor + "、" + limit);
        }
        // 流编号对不上，或游标比最新的还大：读的一方拿着另一轮的进度，从头读这一轮。
        boolean changed = expectedStream != null && !streamId.equals(expectedStream) || afterCursor > latestCursor;
        boolean first = expectedStream == null && afterCursor == 0;
        long from = changed ? 0 : afterCursor;
        long oldest = retained.isEmpty() ? latestCursor + 1 : cursorOf.applyAsLong(retained.iterator().next());
        boolean lost = !first && !changed && from < oldest - 1;
        List<E> matching = retained.stream()
                .filter(event -> cursorOf.applyAsLong(event) > from)
                .filter(filter)
                .toList();
        // 第一次读、手上没有进度时，只给最近的几条；带着进度读时从进度往后，不跳过中间没读的。
        int start = first ? Math.max(0, matching.size() - limit) : 0;
        int end = Math.min(matching.size(), start + limit);
        List<E> page = matching.subList(start, end);
        boolean hasMore = end < matching.size();
        long next = hasMore ? cursorOf.applyAsLong(page.get(page.size() - 1)) : latestCursor;
        CursorStatus status = changed ? CursorStatus.STREAM_CHANGED
                : lost ? CursorStatus.HISTORY_LOST
                : CursorStatus.VALID;
        return new Page<>(streamId, next, page, hasMore, status);
    }

    /**
     * 带等待的读：只有"游标有效、确实没有新事件"才值得等，流换了或历史丢了要马上告诉读的一方。
     * {@code monitor} 是读侧正在持有的那把锁，定时等待会暂时放掉它；等待期间来了事件、流换了或被叫醒，
     * 都立即带着眼下一页返回。
     */
    static <E> Page<E> awaited(Object monitor, LongSupplier wakeups, Supplier<Page<E>> pageNow, long waitMillis)
            throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(waitMillis);
        long woken = wakeups.getAsLong();
        Page<E> page = pageNow.get();
        // 只有"游标有效、确实没有新事件"才值得等；流换了或历史丢了要马上告诉读的一方。
        while (page.events().isEmpty() && page.cursorStatus() == CursorStatus.VALID) {
            long left = deadline - System.nanoTime();
            if (left <= 0) break;
            TimeUnit.NANOSECONDS.timedWait(monitor, left);
            page = pageNow.get();
            // 等的时候被叫醒（例如角色换了世界）：不再接着等，带着这一页回去，读的一方当场看到变化。
            if (wakeups.getAsLong() != woken) break;
        }
        return page;
    }
}
