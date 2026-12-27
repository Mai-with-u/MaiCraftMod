// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.kernel.goal;

/** 调用方看到的主目标。换活只能放弃当时那一件，不能放弃后来接手的事。 */
public record MainGoalReplacement(long goalId, int revision) {
    /** 开始安全收尾后即使编号没变也要等停稳，再根据新的现场决定。 */
    boolean matches(GoalRun current) {
        return current != null && current.id() == goalId && current.revision() == revision;
    }
}
