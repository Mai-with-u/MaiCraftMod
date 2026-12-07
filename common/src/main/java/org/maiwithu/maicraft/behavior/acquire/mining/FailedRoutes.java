// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.mining;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.LongSupplier;

/**
 * 刚试过走不通的采掘路线：整条路线级的失败（例如"人在营地里，周边找不到家外能站的天然地面"）
 * 不挂在哪一格上，按 32 格见方的粗格记一阵。这一阵里采掘不再选同一条路线，改报原因让引擎换别的路；
 * 过了这一阵（或人挪到了别的粗格）再算回候选。只在客户端线程读写。
 */
public final class FailedRoutes {

    /** 记多久：五分钟里不再选它，过后重新算。玩家常识：刚走不通的路不会马上原样再走一遍。 */
    public static final long REMEMBER_MILLIS = 5 * 60_000L;

    /** 粗格边长（格）：失败的是"这一片"而不是哪一格，粗格把同一片营地归成一条路线。 */
    private static final int AREA_BLOCKS = 32;

    private record Area(String dimension, int x, int z) {}

    private final LongSupplier clock;
    /** 每片记下的时刻（毫秒）。 */
    private final Map<Area, Long> noted = new HashMap<>();

    /** @param clock 当前时刻（毫秒）；生产用系统时钟，测试给可拨的钟 */
    public FailedRoutes(LongSupplier clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /** 记下这一片刚试过路线走不通。 */
    public void note(String dimension, int x, int z) {
        noted.put(new Area(dimension, cell(x), cell(z)), clock.getAsLong());
    }

    /** 这一片是不是这一阵里刚试过路线走不通；过了这一阵顺手忘掉。 */
    public boolean recent(String dimension, int x, int z) {
        Area area = new Area(dimension, cell(x), cell(z));
        Long when = noted.get(area);
        if (when == null) return false;
        if (clock.getAsLong() - when < REMEMBER_MILLIS) return true;
        noted.remove(area);
        return false;
    }

    private static int cell(int value) {
        return Math.floorDiv(value, AREA_BLOCKS);
    }
}
