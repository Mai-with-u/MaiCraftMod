// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.sources;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.Interruptibility;
import org.maiwithu.maicraft.kernel.task.ReportsUnconfirmed;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 来源共用的两份骨架：动作包装一律照包着的说（暂停、收尾、安全停、打断程度、说明、没能确认的交互）；
 * 逐只换着拿卡住记一句、都试完并成一句失败说明。
 */
class AcquireSourceSkeletonTest {

    /** 只会答应的替身动作：每次转发记一笔，好断言包装层真的问的是它。 */
    private static final class StubAction implements Action, ReportsUnconfirmed {
        final AtomicInteger paused = new AtomicInteger();
        final AtomicInteger closed = new AtomicInteger();
        boolean needsSafeStop;
        boolean stoppedSafely = true;
        final List<String> unconfirmed;

        StubAction(List<String> unconfirmed) { this.unconfirmed = unconfirmed; }

        @Override public ActionStatus tick(TickContext context) { return ActionStatus.running(); }
        @Override public void pause() { paused.incrementAndGet(); }
        @Override public void close() { closed.incrementAndGet(); }
        @Override public boolean stopSafely() { needsSafeStop = true; return true; }
        @Override public boolean stoppedSafely() { return stoppedSafely; }
        @Override public Interruptibility interruptibility() { return Interruptibility.UNSAFE_TO_STOP; }
        @Override public String describe() { return "替身动作"; }
        @Override public List<String> unconfirmedFacts() { return unconfirmed; }
    }

    /** 测试用的最小包装：只转发，不加自己的账。 */
    private static final class PlainWrap extends ForwardingAction {
        private final Action inner;
        PlainWrap(Action inner) { this.inner = inner; }
        @Override protected Action wrapped() { return inner; }
        @Override public ActionStatus tick(TickContext context) { return inner.tick(context); }
    }

    @Test
    void 包装层转发一律问包着的那只() {
        StubAction inner = new StubAction(List.of("一次没确认的点选"));
        PlainWrap wrap = new PlainWrap(inner);

        wrap.pause();
        wrap.close();
        assertEquals(1, inner.paused.get());
        assertEquals(1, inner.closed.get());
        assertTrue(wrap.stopSafely());
        assertTrue(inner.needsSafeStop);
        assertTrue(wrap.stoppedSafely());
        assertEquals(Interruptibility.UNSAFE_TO_STOP, wrap.interruptibility());
        assertEquals("替身动作", wrap.describe());
        assertEquals(List.of("一次没确认的点选"), wrap.unconfirmedFacts());
    }

    @Test
    void 包着的没交回没能确认的交互时给空() {
        StubAction inner = new StubAction(List.of());
        assertEquals(List.of(), new PlainWrap(inner).unconfirmedFacts());
    }

    @Test
    void 逐只换着拿手上永远是下一只试完了才换() {
        OneByOne<String> queue = new OneByOne<>("第一只", List.of("第二只", "第三只"));
        assertSame("第一只", queue.current());
        assertTrue(queue.hasWaiting());
        assertEquals(2, queue.waitingCount());

        queue.deadEnd("第一只打不开");
        assertTrue(queue.advance());
        assertSame("第二只", queue.current());

        queue.deadEnd("第二只没电");
        assertTrue(queue.advance());
        assertSame("第三只", queue.current());
        assertFalse(queue.hasWaiting());

        queue.deadEnd("第三只读不出");
        assertFalse(queue.advance());
        assertNull(queue.current());
        assertEquals(List.of("第一只打不开", "第二只没电", "第三只读不出"), queue.deadEnds());
        assertEquals("第一只打不开；第二只没电；第三只读不出", queue.joinedDeadEnds());
    }

    @Test
    void 只有一只时换不动() {
        OneByOne<String> queue = new OneByOne<>("独一只", List.of());
        queue.deadEnd("打不开");
        assertFalse(queue.advance());
        assertEquals(List.of("打不开"), queue.deadEnds());
    }

}
