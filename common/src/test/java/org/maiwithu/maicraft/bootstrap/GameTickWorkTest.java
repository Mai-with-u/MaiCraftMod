// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap;

import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.mcp.tool.GameThread;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 游戏刻工作队列测试：验证排空执行、不在世界拒绝、超时取消、中断文案与异常透传。 */
class GameTickWorkTest {

    private record FixedTick(long gameTick) implements TickContext {
        @Override public PlayerContext player() {
            return null;
        }
    }

    @Test
    void executesQueuedWorkOnDrainAndReturnsResult() throws Exception {
        GameTickWork work = new GameTickWork();
        CountDownLatch started = new CountDownLatch(1);
        AtomicReference<String> answer = new AtomicReference<>();

        Thread requester = new Thread(() -> {
            started.countDown();
            answer.set(work.call(context -> "刻 " + context.gameTick()));
        });
        requester.start();
        assertTrue(started.await(2, TimeUnit.SECONDS));

        // 模拟游戏主线程反复排空直到该工作入队并被执行完毕。
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (requester.isAlive() && System.nanoTime() < deadline) {
            work.drain(new FixedTick(99L));
            Thread.yield();
        }
        requester.join(2_000);

        assertFalse(requester.isAlive());
        assertEquals("刻 99", answer.get());
    }

    @Test
    void rejectsQueuedWorkWithNotInWorldWhenDrainedWithNullContext() throws Exception {
        GameTickWork work = new GameTickWork();
        CountDownLatch started = new CountDownLatch(1);
        AtomicReference<Throwable> thrown = new AtomicReference<>();

        Thread requester = new Thread(() -> {
            started.countDown();
            try {
                work.call(context -> "不应执行");
            } catch (Throwable caught) {
                thrown.set(caught);
            }
        });
        requester.start();
        assertTrue(started.await(2, TimeUnit.SECONDS));

        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (requester.isAlive() && System.nanoTime() < deadline) {
            // 角色离线或未进世界时，每刻用 null 排空队列并统一报 NotInWorld。
            work.drain(null);
            Thread.yield();
        }
        requester.join(2_000);

        assertInstanceOf(GameThread.NotInWorld.class, thrown.get());
        assertEquals("角色不在世界里", thrown.get().getMessage());
    }

    @Test
    void cancelsTimedOutWorkSoLateDrainDoesNotRunIt() {
        GameTickWork work = new GameTickWork("服务端主线程", 40L);
        AtomicBoolean executed = new AtomicBoolean(false);

        GameThread.Busy busy = assertThrows(GameThread.Busy.class, () -> work.call(context -> {
            executed.set(true);
            return "晚到结果";
        }));
        assertTrue(busy.getMessage().contains("服务端主线程"));
        assertTrue(busy.getMessage().contains("没有轮到这次请求"));

        // 超时后即便游戏主线程再次排空，也绝不能再执行已经宣告失败的旧工作。
        work.drain(new FixedTick(10L));
        assertFalse(executed.get(), "已超时的工作不能在迟到的 drain 中产生副作用");
    }

    @Test
    void preservesClientBusyWordingWhenInterrupted() throws Exception {
        GameTickWork work = new GameTickWork();
        CountDownLatch started = new CountDownLatch(1);
        AtomicReference<Throwable> thrown = new AtomicReference<>();
        AtomicBoolean interruptedAfter = new AtomicBoolean();

        Thread requester = new Thread(() -> {
            started.countDown();
            try {
                work.call(context -> "等待中被中断");
            } catch (Throwable caught) {
                thrown.set(caught);
                interruptedAfter.set(Thread.currentThread().isInterrupted());
            }
        });
        requester.start();
        assertTrue(started.await(2, TimeUnit.SECONDS));
        // 先让请求线程进入阻塞等待，再发送中断，验证默认客户端文案和中断位恢复。
        Thread.sleep(30L);
        requester.interrupt();
        requester.join(2_000);

        assertInstanceOf(GameThread.Busy.class, thrown.get());
        assertEquals("等客户端时被中断", thrown.get().getMessage());
        assertTrue(interruptedAfter.get(), "捕获中断后必须恢复线程中断标记");
    }

    @Test
    void propagatesRuntimeExceptionsThrownInsideWork() throws Exception {
        GameTickWork work = new GameTickWork("服务端主线程");
        CountDownLatch started = new CountDownLatch(1);
        AtomicReference<Throwable> thrown = new AtomicReference<>();

        Thread requester = new Thread(() -> {
            started.countDown();
            try {
                work.call(context -> {
                    throw new IllegalArgumentException("参数不合法");
                });
            } catch (Throwable caught) {
                thrown.set(caught);
            }
        });
        requester.start();
        assertTrue(started.await(2, TimeUnit.SECONDS));

        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (requester.isAlive() && System.nanoTime() < deadline) {
            work.drain(new FixedTick(1L));
            Thread.yield();
        }
        requester.join(2_000);

        assertInstanceOf(IllegalArgumentException.class, thrown.get());
        assertEquals("参数不合法", thrown.get().getMessage());
    }
}
