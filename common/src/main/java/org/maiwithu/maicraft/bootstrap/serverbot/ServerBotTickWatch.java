// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap.serverbot;

import java.util.function.Supplier;
import org.maiwithu.maicraft.bootstrap.TickGuard;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 服务端角色每刻推进的故障隔离与慢刻诊断观察器：各子系统独立套用 {@link TickGuard}，
 * 单刻总耗时达到阈值时按冷却间隔输出各段毫秒分布，便于实机定位服务端主线程卡顿来源。
 */
final class ServerBotTickWatch {
    private static final Logger LOG = LoggerFactory.getLogger(ServerBotTickWatch.class);
    private static final long SLOW_TICK_NANOS = 30_000_000L;
    private static final long SLOW_LOG_GAP_NANOS = 15_000_000_000L;

    private final TickGuard tickGuard = new TickGuard();
    private long lastSlowTickLogNanos = Long.MIN_VALUE;

    /** 按固定顺序隔离推进本刻各子系统，并在总耗时偏高时节流输出分段耗时。 */
    void runTick(Runnable interactions, Runnable blockScans, Runnable protection, Runnable scene,
                 Supplier<String> sceneBreakdown, Runnable mcpDrain, Runnable controlLoop, Runnable journal) {
        long tickStart = System.nanoTime();
        tickGuard.run("交互与界面推进", interactions);
        long t0 = System.nanoTime();
        tickGuard.run("方块扫描", blockScans);
        long t1 = System.nanoTime();
        tickGuard.run("保护快照", protection);
        long t2 = System.nanoTime();
        tickGuard.run("场景感知", scene);
        long t3 = System.nanoTime();
        tickGuard.run("MCP 主线程排空", mcpDrain);
        long t4 = System.nanoTime();
        tickGuard.run("任务与控制循环", controlLoop);
        long t5 = System.nanoTime();
        tickGuard.run("事件镜像", journal);
        long tickEnd = System.nanoTime();

        long elapsedNanos = tickEnd - tickStart;
        if (elapsedNanos >= SLOW_TICK_NANOS
                && (lastSlowTickLogNanos == Long.MIN_VALUE || tickStart - lastSlowTickLogNanos >= SLOW_LOG_GAP_NANOS)) {
            lastSlowTickLogNanos = tickStart;
            LOG.warn("服务端角色单刻耗时偏高：总计 {}ms（方块扫={}ms，保护={}ms，感知={}ms [{}]，MCP排空={}ms，控制循环={}ms，事件镜像={}ms）",
                    elapsedNanos / 1_000_000L, (t1 - t0) / 1_000_000L, (t2 - t1) / 1_000_000L,
                    (t3 - t2) / 1_000_000L, sceneBreakdown.get(),
                    (t4 - t3) / 1_000_000L, (t5 - t4) / 1_000_000L, (tickEnd - t5) / 1_000_000L);
        }
    }
}
