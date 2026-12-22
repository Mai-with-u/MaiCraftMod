// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.kernel.storage;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;

/**
 * 延迟刷盘器：把"改了先记在内存，隔一阵合并写一次盘"的并发骨架收在一处，
 * 供世界记忆、目标运行、事件日志这类逐笔修改、整份覆盖写盘的文档共用。
 *
 * <p>投递的快照必须不可变。同一时刻待写槽里只有一份快照，新快照直接覆盖旧快照（合并去重）；
 * 后台单线程被抢占调度唤醒后，先归还调度标志再持写锁取最新一份排空，投递线程随时能插进来覆盖下一份。
 * 同步刷、清槽后的同步动作与后台排空走同一把写锁，保证重置或收尾清掉待写快照之后，
 * 在途排空不会拿旧快照覆写刚写进库的新内容。写盘失败由写回调自己记日志、不抛出，
 * 没写成的快照放回待写槽等下次投递或同步刷重试。
 *
 * @param <S> 不可变的待写快照类型
 */
public final class DeferredFlusher<S> implements AutoCloseable {

    /**
     * 把一份快照编码后写进文档库的回调。写失败由实现自己记日志、不抛出；
     * 返回 false 表示这份快照没写成、要放回待写槽等下次重试；写失败但库自己会留着最新状态
     * 等下次同步刷重写的（例如整册记忆仍在内存里），返回 true 表示不必放回。
     */
    @FunctionalInterface
    public interface SnapshotWriter<S> {
        boolean write(S snapshot);
    }

    private final AtomicReference<S> pending = new AtomicReference<>();
    private final AtomicBoolean drainScheduled = new AtomicBoolean();
    private final Object writeLock = new Object();
    private final ExecutorService writePool;
    private final SnapshotWriter<S> writer;
    private final Predicate<S> alreadySaved;

    /** 后台排空不需要去重（每次投递的快照都值得写）时用这个构造。 */
    public DeferredFlusher(String threadName, SnapshotWriter<S> writer) {
        this(threadName, writer, snapshot -> false);
    }

    /**
     * @param threadName   后台写盘单线程的名字，日志里靠它分清是哪个库在刷盘
     * @param alreadySaved 这份快照与上次存盘的相同、不必再写时返回真（如世界记忆按恒等比较跳过同一册）
     */
    public DeferredFlusher(String threadName, SnapshotWriter<S> writer, Predicate<S> alreadySaved) {
        this.writer = writer;
        this.alreadySaved = alreadySaved;
        this.writePool = Executors.newSingleThreadExecutor(task -> {
            Thread worker = new Thread(task, threadName);
            worker.setDaemon(true);
            return worker;
        });
    }

    /** 投递最新不可变快照：覆盖待写槽里的旧快照并抢占调度后台排空；已关停后只留在槽里，不再排空。 */
    public void submit(S snapshot) {
        pending.set(snapshot);
        if (writePool.isShutdown()) {
            return;
        }
        if (drainScheduled.compareAndSet(false, true)) {
            try {
                writePool.execute(this::drain);
            } catch (RuntimeException rejected) {
                // 排空任务没能排上队时归还调度标志，下一次投递还能重新调度，不会从此再也不排空。
                drainScheduled.set(false);
            }
        }
    }

    /** 同步刷：持写锁取出待写槽里的最新快照交给写回调，槽里没有就直接返回。供收尾（休眠、交接、关停）前调用。 */
    public void flush() {
        synchronized (writeLock) {
            S latest = pending.getAndSet(null);
            if (latest == null) {
                return;
            }
            writeOrRequeue(latest);
        }
    }

    /**
     * 清掉待写槽里的快照并持写锁执行一段动作：与后台排空互斥，动作做完后在途排空
     * 不会再拿清掉的旧快照覆写刚写进库的内容。库要在锁内写"比待写快照新的全量状态"（同步收尾写整册）
     * 或重置状态（权威同步合入、事件流重置）时用它。
     */
    public void clearPendingAndRun(Runnable action) {
        synchronized (writeLock) {
            pending.set(null);
            action.run();
        }
    }

    /** 同步排空待写快照后干净停掉后台线程：两秒等不到退出就中断，不再等待。 */
    @Override
    public void close() {
        flush();
        writePool.shutdown();
        try {
            if (!writePool.awaitTermination(2, TimeUnit.SECONDS)) {
                writePool.shutdownNow();
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            writePool.shutdownNow();
        }
    }

    // 后台单线程的排空循环：先归还调度标志再持锁取最新快照，投递线程随时能插进来覆盖下一份；
    // 槽里还有没排完的就接着排，已有别的排空任务在排队（抢不到调度标志）就让给它。
    private void drain() {
        while (true) {
            drainScheduled.set(false);
            synchronized (writeLock) {
                S latest = pending.getAndSet(null);
                if (latest != null && !alreadySaved.test(latest)) {
                    // 磁盘暂不可写时把快照留给下一次投递或离场刷盘，避免后台不停重试同一份。
                    if (!writeOrRequeue(latest)) return;
                }
            }
            if (pending.get() == null || !drainScheduled.compareAndSet(false, true)) {
                return;
            }
        }
    }

    // 写回调说这份快照没写成（失败由它自己记日志）就放回待写槽：槽还空着才放，更新的快照优先。
    private boolean writeOrRequeue(S snapshot) {
        if (writer.write(snapshot)) return true;
        pending.compareAndSet(null, snapshot);
        return false;
    }
}
