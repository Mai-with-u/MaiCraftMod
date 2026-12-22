// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.kernel.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

/**
 * 延迟刷盘器的行为锁定：投递合并后只写最新一份、已存过盘的快照跳过、写盘失败放回待写槽不抛出、
 * 关停前排空且关停后不再排空、清槽动作与在途排空互斥。全部在真实后台线程上跑，用门闩编排先后。
 */
class DeferredFlusherTest {

    private static final String THREAD_NAME = "maicraft-deferred-flush-test";

    @Test
    void 排空只写最新一份_中间被覆盖的快照不落盘() throws Exception {
        GatedWriter writer = new GatedWriter(null);
        DeferredFlusher<String> flusher = new DeferredFlusher<>(THREAD_NAME, writer);

        // 第一份被排空线程取走（已离开待写槽）并停在写盘半路时，再连投两份：中间那份应被最新一份覆盖掉。
        flusher.submit("第一份");
        assertTrue(writer.awaitEntered(), "排空线程应开始写第一份");
        flusher.submit("中间份");
        flusher.submit("最新份");
        writer.release();
        assertTrue(writer.awaitEntered(), "排完第一份后应接着排最新份");
        assertEquals("最新份", writer.lastEntered(), "中间份不落盘，只写覆盖后的最新一份");
        writer.release();
        flusher.close();

        assertEquals(List.of("第一份", "最新份"), writer.snapshots());
        // 后台写盘线程的名字用构造时给的名字，日志里分得清是哪个库在刷盘。
        assertEquals(List.of(THREAD_NAME, THREAD_NAME), writer.writtenThreads());
    }

    @Test
    void 与上次存盘相同的快照跳过不写_新快照照常落盘() throws Exception {
        GatedWriter writer = new GatedWriter(null);
        DeferredFlusher<String> flusher = new DeferredFlusher<>(THREAD_NAME, writer, "已存"::equals);

        flusher.submit("已存");
        flusher.submit("新的");
        assertTrue(writer.awaitEntered(), "新快照应照常排空落盘");
        assertEquals("新的", writer.lastEntered());
        writer.release();
        flusher.close();

        assertEquals(List.of("新的"), writer.snapshots(), "已存过盘的同一份快照不重复写");
    }

    @Test
    void 关停先排空待写快照_关停后的投递不再写盘() {
        GatedWriter writer = GatedWriter.ungated();
        DeferredFlusher<String> flusher = new DeferredFlusher<>(THREAD_NAME, writer);

        flusher.submit("赶在关停前");
        flusher.close();
        assertEquals(List.of("赶在关停前"), writer.snapshots(), "关停前先同步排空待写快照");

        flusher.submit("迟到的");
        assertEquals(List.of("赶在关停前"), writer.snapshots(), "关停后的投递不再排空写盘");
    }

    @Test
    void 写盘失败等下一次刷盘再试_后台不反复抢写同一份() throws Exception {
        Semaphore attempted = new Semaphore(0);
        AtomicBoolean recovered = new AtomicBoolean();
        try (var flusher = new DeferredFlusher<String>(THREAD_NAME, snapshot -> {
            attempted.release();
            return recovered.getAndSet(true);
        })) {
            // 第一次模拟磁盘暂不可写。没有新读数时，等离场的同步刷盘才重试原件。
            flusher.submit("最后一趟");
            assertTrue(attempted.tryAcquire(5, TimeUnit.SECONDS));
            assertFalse(attempted.tryAcquire(150, TimeUnit.MILLISECONDS));
            flusher.flush();
            assertTrue(attempted.tryAcquire());
        }
    }

    @Test
    void 写盘失败不抛出_放回后重试成功且后续投递照常写() throws Exception {
        // 写 "坏快照" 一直失败（放回待写槽），写别的成功；期间不得有任何异常冒出来打断调用方。
        GatedWriter writer = new GatedWriter("坏快照");
        DeferredFlusher<String> flusher = new DeferredFlusher<>(THREAD_NAME, writer);

        flusher.submit("坏快照");
        assertTrue(writer.awaitAttempted(), "失败的写盘应发生至少一次");
        flusher.submit("好快照");
        assertTrue(writer.awaitEntered(), "放回的快照被新投递覆盖后，新快照应照常写盘");
        writer.release();
        flusher.close();

        List<String> snapshots = writer.snapshots();
        assertTrue(snapshots.contains("坏快照"), "失败的那份至少试写过一次");
        assertEquals("好快照", snapshots.getLast(), "后续投递照常落盘");
    }

    @Test
    void 清槽动作与在途排空互斥_排空完成后持锁执行() throws Exception {
        GatedWriter writer = new GatedWriter(null);
        DeferredFlusher<String> flusher = new DeferredFlusher<>(THREAD_NAME, writer);
        AtomicBoolean actionRan = new AtomicBoolean(false);

        // 第一份停在写盘半路（排空线程持着写锁）时，清槽动作在另一个线程等锁；
        // 放行后排空完成，动作才在锁内执行。
        flusher.submit("在途的");
        assertTrue(writer.awaitEntered(), "排空线程应开始写在途的快照");
        Thread clearer = new Thread(() -> flusher.clearPendingAndRun(() -> actionRan.set(true)));
        clearer.start();
        writer.release();
        clearer.join(5_000);
        flusher.submit("清槽之后投的");
        assertTrue(writer.awaitEntered(), "清槽之后投递的快照照常排空");
        writer.release();
        flusher.close();

        assertTrue(actionRan.get(), "清槽动作应在排空完成后持写锁执行");
        assertEquals(List.of("在途的", "清槽之后投的"), writer.snapshots());
    }

    @Test
    void 槽里没有快照时同步刷不写盘也不报错() {
        GatedWriter writer = GatedWriter.ungated();
        DeferredFlusher<String> flusher = new DeferredFlusher<>(THREAD_NAME, writer);

        flusher.flush();
        flusher.close();

        assertEquals(List.of(), writer.snapshots());
    }

    /** 记下每次写盘收到的快照与线程；设门时写盘停在门闩上等放行，用于编排投递与排空的先后。指定名字的快照恒写失败。 */
    private static final class GatedWriter implements DeferredFlusher.SnapshotWriter<String> {
        private final List<String> snapshots = Collections.synchronizedList(new ArrayList<>());
        private final List<String> threads = Collections.synchronizedList(new ArrayList<>());
        private final Semaphore attempted = new Semaphore(0);
        private final Semaphore entered = new Semaphore(0);
        private final Semaphore release = new Semaphore(0);
        private final String failingSnapshot;
        private final boolean gated;
        private volatile String lastEntered;

        /** 不设门：写盘直接放行，供同步刷（在调用线程上写）的测试用。 */
        static GatedWriter ungated() {
            return new GatedWriter(null, false);
        }

        GatedWriter(String failingSnapshot) {
            this(failingSnapshot, true);
        }

        private GatedWriter(String failingSnapshot, boolean gated) {
            this.failingSnapshot = failingSnapshot;
            this.gated = gated;
        }

        @Override public boolean write(String snapshot) {
            snapshots.add(snapshot);
            threads.add(Thread.currentThread().getName());
            attempted.release();
            if (snapshot.equals(failingSnapshot)) {
                // 写失败不抛出，只报告没写成，让延迟刷盘器把这份快照放回待写槽。
                return false;
            }
            lastEntered = snapshot;
            entered.release();
            if (gated) {
                awaitRelease();
            }
            return true;
        }

        List<String> snapshots() {
            synchronized (snapshots) {
                return List.copyOf(snapshots);
            }
        }

        List<String> writtenThreads() {
            synchronized (threads) {
                return List.copyOf(threads);
            }
        }

        String lastEntered() {
            return lastEntered;
        }

        boolean awaitAttempted() throws InterruptedException {
            return attempted.tryAcquire(5, TimeUnit.SECONDS);
        }

        boolean awaitEntered() throws InterruptedException {
            return entered.tryAcquire(5, TimeUnit.SECONDS);
        }

        void release() {
            release.release();
        }

        private void awaitRelease() {
            try {
                if (!release.tryAcquire(5, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("写盘门闩五秒内没有被放行");
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("等待写盘放行时被中断");
            }
        }
    }
}
