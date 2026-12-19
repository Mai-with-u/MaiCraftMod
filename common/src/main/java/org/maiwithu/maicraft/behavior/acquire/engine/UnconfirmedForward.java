// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.engine;

import java.util.List;

import org.maiwithu.maicraft.kernel.result.Change;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ReportsUnconfirmed;
import org.maiwithu.maicraft.kernel.task.TaskRecords;

/**
 * 来源动作里没能确认的交互一句一条转给发起任务的记账口：只转新交回的，收尾时再问一次也不重复。
 * 没接记账口时不转，交互的事实不进任何结果。
 */
final class UnconfirmedForward {

    /** 已经转过几句：来源动作同一句只记一次。 */
    private int forwarded;

    /**
     * 把手上这一步刚交回的没能确认的交互转过去。记账口推进到此刻才读：备料的里层第一次推进时才接住
     * 外层那一份，建动作时它还没接上。
     */
    void forwardFrom(Action step, TaskRecords records) {
        if (records == null || !(step instanceof ReportsUnconfirmed reporting)) return;
        List<String> facts = reporting.unconfirmedFacts();
        while (forwarded < facts.size()) {
            records.unconfirmed(new Change(Change.Kind.OTHER, "取货", 1, facts.get(forwarded++)));
        }
    }
}
