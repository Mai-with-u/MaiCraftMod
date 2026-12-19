// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.kernel.ability;

import org.maiwithu.maicraft.kernel.goal.Goal;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 估算口：能力模块可以选着实现，回答"这个目标此刻要花多大功夫"。没实现的能力估出来是"这项能力还不估"。
 *
 * <p>只问价不动手：不启动任何动作，不记事实，不改世界记忆。在客户端线程上调。
 * 附近还没扫完时不在这里等，如实回"还没看完"，要不要再等由调用方定。
 */
public interface EstimatesGoal {

    /** 按这个目标的写法（参数、许可）估一份；目标本身写错了也照实估成弄不到或估不了，不抛异常。 */
    GoalEstimate estimate(Goal goal, TickContext tick);

    /**
     * 按前面步骤推演下来的变化估这一步：默认不读取变化，直接估；
     * 会受前面拿到的物资影响的 capabilities 覆写它，让多步估算不把已经备好的东西当成还要再弄。
     * 只读推演，不得改真实背包或世界记忆。
     */
    default GoalEstimate estimate(Goal goal, TickContext tick, EstimationState before) {
        return estimate(goal, tick);
    }

    /**
     * 这一步做完以后推演中的变化：默认不变。能力自己按估算结论补上会多出的东西，
     * 只给后面的步骤估算用；估算失败或没把握的不写进来。
     */
    default EstimationState project(Goal goal, GoalEstimate estimate, EstimationState before) {
        return before;
    }
}
