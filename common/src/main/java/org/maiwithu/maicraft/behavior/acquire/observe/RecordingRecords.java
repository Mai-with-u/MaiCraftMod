// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.observe;

import org.maiwithu.maicraft.kernel.result.Change;
import org.maiwithu.maicraft.kernel.task.TaskRecords;

/**
 * 边记账边旁路记录的记账口：动作记下的变化原样交给发起任务的记账口，
 * 其中已经用掉与丢掉的（备料用掉的材料、用坏的工具、腾背包丢掉的）另抄一份进决策记录；
 * 入包、摆放这类不是消耗的不抄。
 */
public final class RecordingRecords implements TaskRecords {

    /** 不进任何结果的记账口：动作记了什么都到不了任何任务，旁路记录也没有。 */
    public static final TaskRecords NONE = new RecordingRecords(null, DecisionTrace.NONE);

    /** 发起任务的记账口；null 是 {@link #NONE}，动作记了什么都不进结果。 */
    private final TaskRecords delegate;
    private final DecisionTrace trace;

    public RecordingRecords(TaskRecords delegate, DecisionTrace trace) {
        this.delegate = delegate;
        this.trace = trace;
    }

    @Override public void change(Change change) {
        // 没接发起任务的记账口（delegate 为 null）时只进决策记录：决策记录恰恰在这种不进结果的情形最该记。
        if (delegate != null) delegate.change(change);
        // 只抄确认过的消耗：材料与工具是 consumed，腾背包丢掉的是 dropped；预留件数照抄，回放数误花预留用。
        switch (change.kind()) {
            case ITEM_CONSUMED -> trace.consumed(new Consumption("consumed", change.what(), change.count(),
                    change.fromReserved()));
            case ITEM_DROPPED -> trace.consumed(new Consumption("dropped", change.what(), change.count(),
                    change.fromReserved()));
            default -> { }
        }
    }

    @Override public void unconfirmed(Change change) {
        if (delegate == null) return;
        delegate.unconfirmed(change);
    }

    @Override public void attempt(String tried, String whatHappened) {
        if (delegate == null) return;
        delegate.attempt(tried, whatHappened);
    }
}
