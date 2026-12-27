// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.experience;

import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import java.util.Objects;

/**
 * 一段真实动作尝试的计时助手：第一次实际推进才通过收集入口开表，暂停不调用；
 * 每刻向同一身体推进栈认领一次，包含与独占由收集入口按嵌套深度结算，终态只结算一次；
 * 各领域只提供情境键与原价，完成时刻取世界运行刻。
 */
public final class AttemptRun {
    private final AttemptCollector collector;
    private AttemptTracker tracker;
    private int ticks;
    private long lastTick = -1;
    private long countedTick = Long.MIN_VALUE;

    public AttemptRun(AttemptCollector collector) {
        this.collector = Objects.requireNonNull(collector, "collector");
    }

    public boolean active() {
        return tracker != null && tracker.active();
    }

    public void begin(AttemptKey key, double rawTicks, long gameTick) {
        if (tracker != null) finish(gameTick, AttemptEnd.UNKNOWN, "superseded");
        ticks = 0;
        lastTick = gameTick;
        countedTick = Long.MIN_VALUE;
        tracker = collector.begin("", "", key, rawTicks, gameTick);
    }

    public void advance(long gameTick) {
        lastTick = gameTick;
        if (tracker == null || !tracker.active()) return;
        // 同一推进刻里重复调用只算一次实际推进，不按调用次数累加代价。
        if (gameTick != countedTick) {
            countedTick = gameTick;
            ticks++;
        }
        tracker.advance(gameTick, true);
    }

    /** 等机器时手上可以做别的事。只累计实际经过的任务刻，另记确实与其他动作重叠的部分。 */
    public void waitForOutput(long gameTick, boolean overlapping) {
        if (!active() || countedTick == gameTick) return;
        countedTick = gameTick;
        lastTick = gameTick;
        ticks++;
        if (overlapping) tracker.parallel(1);
    }

    public void finish(long gameTick, AttemptEnd end, String why) {
        finish(gameTick, CostAmount.time(Math.max(0, ticks)), end, why);
    }

    /** 按调用方确认的联合代价收尾：战斗等没有替代选择的动作只记录已观察损耗，不拿针数冒充整笔代价。 */
    public void finish(long gameTick, CostAmount cost, AttemptEnd end, String why) {
        if (tracker == null) return;
        tracker.finish(Math.max(gameTick, lastTick), cost == null ? CostAmount.zero() : cost, end,
                why == null ? "" : why);
        tracker = null;
    }

    /** 没有当前刻可传时按最后一次推进时刻结算，例如暂停与关闭回调。 */
    public void finishNow(AttemptEnd end, String why) {
        finish(Math.max(lastTick, 0), end, why);
    }

    /** 留下实际恢复行动的位置，下一趟可据此估算还要走的路。 */
    public void anchor(WorldPosition spot) {
        if (active()) tracker.anchor(spot);
    }

    public long lastTick() {
        return lastTick;
    }

    public void markUnobserved(CostPart... parts) {
        if (tracker == null || !tracker.active() || parts == null) return;
        tracker.unknown(parts);
    }

    /** 记一段机器无人值守或与身体无关的并行窗口，不混进角色独占刻。 */
    public void parallel(long ticks) {
        if (tracker == null || !tracker.active()) return;
        tracker.parallel(ticks);
    }
}
