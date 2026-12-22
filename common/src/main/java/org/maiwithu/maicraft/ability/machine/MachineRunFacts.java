// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.machine;

import net.minecraft.world.level.block.state.BlockState;

/** 机器运行阶段共用的现场事实：出口观测时点与开关前冻结的方块状态。 */
final class MachineRunFacts {
    private MachineRunFacts() {}

    /** 等产物的账：出口基线与时间点。 */
    static final class Watch {
        int baseline;
        int produced;
        int collected;
        long startTick = -1;
        long lastTick;
        long lastGrowthTick;
        long nextPollTick;
    }

    /** 开关那两步的进度：before 为 null 是走近那一步装好了，不为 null 是右键装好了。 */
    record Switching(BlockState before) {}
}
