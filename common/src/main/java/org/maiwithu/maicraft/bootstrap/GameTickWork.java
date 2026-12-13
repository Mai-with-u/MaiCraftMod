// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap;

import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.mcp.tool.GameThread;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * 游戏刻里的工作队列：MCP 请求线程把要读写游戏状态的工作排进来，游戏主线程（客户端刻或服务端刻）
 * 在每刻结束时按排队顺序做完，结果交回等着的请求线程。这样下达目标、暂停、回答都和控制循环推进
 * 同一个目标的代码在同一个线程上，不会互相踩到。角色不在世界里时，排着的工作都以"不在世界里"结束。
 */
public final class GameTickWork implements GameThread {
    /** 请求线程最多等几秒；正常情况下一刻（50 毫秒）之内就轮到。 */
    static final long WAIT_SECONDS = 5;

    private final String threadLabel;
    private final long waitMillis;
    private final ConcurrentLinkedQueue<Job<?>> queue = new ConcurrentLinkedQueue<>();

    /** 客户端默认工作队列：沿用客户端提示文案与 5 秒等待上限。 */
    public GameTickWork() {
        this("客户端", TimeUnit.SECONDS.toMillis(WAIT_SECONDS));
    }

    /** 按运行端标签创建工作队列，供客户端与纯服务端模式共用同一套排队排空逻辑。 */
    public GameTickWork(String threadLabel) {
        this(threadLabel, TimeUnit.SECONDS.toMillis(WAIT_SECONDS));
    }

    public GameTickWork(String threadLabel, long waitMillis) {
        this.threadLabel = Objects.requireNonNull(threadLabel, "threadLabel");
        if (waitMillis <= 0L) throw new IllegalArgumentException("waitMillis 必须大于 0");
        this.waitMillis = waitMillis;
    }

    @Override public <T> T call(Function<TickContext, T> work) {
        Job<T> job = new Job<>(work, new CompletableFuture<>());
        queue.add(job);
        try {
            return job.result().get(waitMillis, TimeUnit.MILLISECONDS);
        } catch (TimeoutException timeout) {
            // 超时后不再做这件工作：请求方已经得到"忙"的答复，晚到的执行只会造成没人知道的变化。
            job.result().cancel(false);
            throw new Busy(threadLabel + " " + waitDescription() + "内没有轮到这次请求，稍后再试");
        } catch (ExecutionException failed) {
            if (failed.getCause() instanceof RuntimeException runtime) throw runtime;
            throw new IllegalStateException(failed.getCause());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            job.result().cancel(false);
            throw new Busy("等" + threadLabel + "时被中断");
        }
    }

    // 整秒等待写成"N 秒"，保持与原有错误文案一致；毫秒级测试超时直接写毫秒。
    private String waitDescription() {
        return waitMillis % 1000L == 0L ? (waitMillis / 1000L) + " 秒" : waitMillis + " 毫秒";
    }

    /**
     * 每个游戏刻调用一次，做完此刻排着的全部工作。
     *
     * @param context 本刻的上下文；角色不在世界里时为 null
     */
    public void drain(TickContext context) {
        drain(context, NotInWorld::new);
    }

    /**
     * 每个游戏刻调用一次，做完此刻排着的全部工作；角色不在世界里时按给定的异常工厂说明当前状态。
     */
    public void drain(TickContext context, Supplier<NotInWorld> absentException) {
        Objects.requireNonNull(absentException, "absentException");
        Job<?> job;
        while ((job = queue.poll()) != null) {
            if (context == null) {
                job.result().completeExceptionally(absentException.get());
            } else {
                job.run(context);
            }
        }
    }

    /** 一件排着的工作和等它结果的人。 */
    private record Job<T>(Function<TickContext, T> work, CompletableFuture<T> result) {
        void run(TickContext context) {
            if (result.isDone()) return;
            try {
                result.complete(work.apply(context));
            } catch (RuntimeException exception) {
                result.completeExceptionally(exception);
            }
        }
    }
}
