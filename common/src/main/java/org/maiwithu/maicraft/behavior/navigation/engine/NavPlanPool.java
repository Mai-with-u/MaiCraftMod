// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation.engine;

import java.util.Objects;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * 寻路后台算路池：以有界守护线程池异步执行只读快照算路，隔离游戏主线程并支持单并发代次取消；
 * 同时提供同步直跑调度实现，供离线单测以确定性方式逐刻验证驱动状态机。
 */
public final class NavPlanPool implements AutoCloseable {

    /** 默认最大后台算路线程数：常规仅占 1 线程，第 2 线程用于吸收取消瞬间的新旧重叠。 */
    public static final int DEFAULT_THREADS = 2;
    /** 默认有界排队容量：队列满直接拒绝，绝不在游戏主线程回退同步硬跑。 */
    public static final int DEFAULT_QUEUE_CAPACITY = 16;

    /** 单次后台算路凭证：供驱动层轮询完成状态、取回结果或取消过时算路。 */
    public interface PlanTicket {
        /** 本次算路是否已结束（完成、失败或已取消）。 */
        boolean isDone();

        /** 本次算路是否已被主动取消。 */
        boolean isCancelled();

        /** 取回完成的算路结果；未完成、已取消或发生异常时返回 null。 */
        NavPlan pollResult();

        /** 取回算路异常；正常完成或未完成时返回 null。 */
        Throwable pollFailure();

        /** 取消尚未消费的算路，并尝试中断正在后台运行的旧搜索。 */
        void cancel();
    }

    /** 算路提交口：生产使用有界守护线程池，离线单测可注入同步直跑调度。 */
    public interface PlanScheduler extends AutoCloseable {
        /** 提交一次纯快照算路并返回可轮询凭证。 */
        PlanTicket submit(Supplier<NavPlan> task);

        @Override
        default void close() {}
    }

    private final ThreadPoolExecutor planPool;
    private final AtomicInteger threadSequence = new AtomicInteger();
    private volatile boolean closed;

    /** 使用默认有界守护线程数与队列容量创建算路池。 */
    public NavPlanPool() {
        this(DEFAULT_THREADS, DEFAULT_QUEUE_CAPACITY);
    }

    /** 按指定线程上限与队列容量创建有界守护算路池。 */
    public NavPlanPool(int maxThreads, int queueCapacity) {
        int threads = Math.max(1, maxThreads);
        int capacity = Math.max(1, queueCapacity);
        this.planPool = new ThreadPoolExecutor(
                threads,
                threads,
                60L,
                TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(capacity),
                this::newDaemonThread);
        this.planPool.allowCoreThreadTimeOut(true);
    }

    /** 暴露本算路池对应的调度入口，供寻路驱动注入。 */
    public PlanScheduler scheduler() {
        return new PlanScheduler() {
            @Override public PlanTicket submit(Supplier<NavPlan> task) {
                return NavPlanPool.this.submit(task);
            }

            @Override public void close() {
                NavPlanPool.this.close();
            }
        };
    }

    /** 创建同步直跑调度口：提交即在当刻算出结果，供离线单测消除线程竞态。 */
    public static PlanScheduler inlineScheduler() {
        return task -> {
            Objects.requireNonNull(task, "task");
            InlineTicket ticket = new InlineTicket();
            try {
                ticket.result = task.get();
            } catch (Throwable failure) {
                ticket.failure = failure;
            }
            return ticket;
        };
    }

    /** 向后台有界守护线程池提交一次只读快照算路。 */
    public PlanTicket submit(Supplier<NavPlan> task) {
        Objects.requireNonNull(task, "task");
        QueuedPlanTicket ticket = new QueuedPlanTicket(planPool, task);
        if (closed) {
            ticket.failRejected(new RejectedExecutionException("寻路算路池已关闭"));
            return ticket;
        }
        try {
            planPool.execute(ticket);
        } catch (RejectedExecutionException rejected) {
            // 队列满或已关闭时直接将失败记入凭证，绝不阻塞游戏主线程。
            ticket.failRejected(rejected);
        }
        return ticket;
    }

    @Override
    public void close() {
        closed = true;
        planPool.shutdownNow();
    }

    private Thread newDaemonThread(Runnable runnable) {
        Thread thread = new Thread(runnable, "maicraft-nav-plan-" + threadSequence.incrementAndGet());
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        return thread;
    }

    /** 后台线程池承载的异步算路凭证，支持安全取消并丢弃迟到的旧结果。 */
    private static final class QueuedPlanTicket implements Runnable, PlanTicket {
        private final ThreadPoolExecutor ownerPool;
        private final Supplier<NavPlan> task;
        private volatile Thread activeThread;
        private volatile boolean done;
        private volatile boolean cancelled;
        private volatile NavPlan result;
        private volatile Throwable failure;

        QueuedPlanTicket(ThreadPoolExecutor ownerPool, Supplier<NavPlan> task) {
            this.ownerPool = ownerPool;
            this.task = task;
        }

        void failRejected(Throwable error) {
            this.failure = error;
            this.done = true;
        }

        @Override
        public void run() {
            synchronized (this) {
                if (cancelled || done) return;
                activeThread = Thread.currentThread();
            }
            try {
                NavPlan computed = task.get();
                if (!cancelled) {
                    result = computed;
                }
            } catch (Throwable error) {
                if (!cancelled) {
                    failure = error;
                }
            } finally {
                synchronized (this) {
                    activeThread = null;
                    done = true;
                }
                // 清理线程中断位，防止旧搜索的取消中断污染池内复用的下一个算路任务。
                Thread.interrupted();
            }
        }

        @Override public boolean isDone() { return done; }
        @Override public boolean isCancelled() { return cancelled; }
        @Override public NavPlan pollResult() { return cancelled || !done ? null : result; }
        @Override public Throwable pollFailure() { return cancelled || !done ? null : failure; }

        @Override
        public void cancel() {
            Thread toInterrupt;
            synchronized (this) {
                if (cancelled) return;
                cancelled = true;
                done = true;
                result = null;
                toInterrupt = activeThread;
            }
            // 先尝试从队列移除尚未开跑的旧算路，已在跑的则发中断信号尽快收手。
            ownerPool.remove(this);
            if (toInterrupt != null) {
                toInterrupt.interrupt();
            }
        }
    }

    /** 同步直跑凭证：离线单测中提交当刻即可取得算路结果。 */
    private static final class InlineTicket implements PlanTicket {
        private NavPlan result;
        private Throwable failure;
        private boolean cancelled;

        @Override public boolean isDone() { return true; }
        @Override public boolean isCancelled() { return cancelled; }
        @Override public NavPlan pollResult() { return cancelled ? null : result; }
        @Override public Throwable pollFailure() { return cancelled ? null : failure; }
        @Override public void cancel() { cancelled = true; }
    }
}
