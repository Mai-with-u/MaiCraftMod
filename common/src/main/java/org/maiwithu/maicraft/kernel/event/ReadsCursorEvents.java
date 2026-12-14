// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.kernel.event;

import java.util.function.Predicate;

/**
 * 按游标读事件的读取口：内存事件流（{@link CursorLog}）与持久化事件日志（{@link StoredEventJournal}）
 * 都立在这一份语义上——带着上次的流编号与游标续读、没有新事件时可以等一会儿、等待期间来了事件或被叫醒
 * 就立即带着眼下一页返回、落后太多时如实报告丢历史（HISTORY_LOST）。
 * 读的一方（例如 events 工具）经它读两种存储，不按存储各写一套读法。
 *
 * @param <E> 一条事件；游标由各流在写入时给出
 */
public interface ReadsCursorEvents<E> {

    /** 读一页，不等：没有可读的事件时立即返回，其余语义与带等待的读一致。 */
    CursorLog.Page<E> read(String expectedStream, long afterCursor, Predicate<E> filter, int limit);

    /**
     * 读一页；没有可读的事件时最多等 {@code waitMillis} 毫秒，期间来了事件、流换了或被叫醒就立即返回。
     *
     * @param expectedStream 读的一方上次拿到的流编号；第一次读时为 null
     * @param afterCursor    上次读到的游标；第一次读时为 0
     * @param filter         只要符合的事件；游标照样跳过不符合的
     * @param limit          这次最多返回几条，至少 1
     * @param waitMillis     没有新事件时最多等多久；0 表示不等
     */
    CursorLog.Page<E> read(String expectedStream, long afterCursor, Predicate<E> filter, int limit, long waitMillis)
            throws InterruptedException;
}
