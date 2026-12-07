// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.cook;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.LongSupplier;

import org.maiwithu.maicraft.kernel.goal.WorldPosition;

/**
 * 刚用过但没用上的炉子：点开发现里面在烧别人的东西（不动它），或往里投料被游戏拒绝——按位置记一阵。
 * 这一阵里排熔炼路线时先把这些炉子划掉（都划掉了就整条路不选，交引擎换路）；过了这一阵现场可能变了
 * （别人的东西烧完了），再算回候选。只在客户端线程读写。
 */
final class BusyStoves {

    /** 记多久：五分钟里不再排它，过后重新算。玩家常识：正忙的炉子不会一直忙，但几分钟内也烧不完别人的东西。 */
    static final long REMEMBER_MILLIS = 5 * 60_000L;

    private final LongSupplier clock;
    /** 每台记下的时刻（毫秒）。 */
    private final Map<WorldPosition, Long> noted = new HashMap<>();

    /** @param clock 当前时刻（毫秒）；生产用系统时钟，测试给可拨的钟 */
    BusyStoves(LongSupplier clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /** 记下这一台刚用过但没用上。 */
    void note(WorldPosition station) {
        noted.put(station, clock.getAsLong());
    }

    /** 这一台是不是这一阵里刚没用上过；过了这一阵顺手忘掉。 */
    boolean recent(WorldPosition station) {
        Long when = noted.get(station);
        if (when == null) return false;
        if (clock.getAsLong() - when < REMEMBER_MILLIS) return true;
        noted.remove(station);
        return false;
    }
}
