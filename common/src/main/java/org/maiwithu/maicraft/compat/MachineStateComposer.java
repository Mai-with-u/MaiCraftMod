// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat;

import java.util.List;
import java.util.Map;

import org.maiwithu.maicraft.ability.machine.spi.MachineState;

/**
 * 各联动模组组装一格机器运行状态的共通两步（纯函数）：供电与运行两个布尔判据换成
 * 离线/在干活/空转，读数与说明收成一份状态并把数据时刻接在说明最后。
 * 各机器只留自己特有的键、判据与说明：基础读数怎么打底、开窗缓存与服务端回答谁盖谁，
 * 按各模组自己的先后与来源说明写，不在这一处统一。
 */
public final class MachineStateComposer {

    private MachineStateComposer() {
    }

    /** 没电停机（OFFLINE），在干活的判据成立就在干活（RUNNING），有电没事干是空转待命（IDLE）。 */
    public static MachineState.Activity activity(boolean powered, boolean running) {
        return !powered ? MachineState.Activity.OFFLINE
                : running ? MachineState.Activity.RUNNING : MachineState.Activity.IDLE;
    }

    /**
     * 读数、运行状态、进度、台面上的东西与说明收成一份机器状态；数据时刻不是当拍时
     * （几秒前的读数、正在重读）接在说明最后，当拍为空串时原样收。
     */
    public static MachineState compose(MachineState.Activity activity, Double progress,
            List<MachineState.Shown> shown, Map<String, Object> readings, String note, String staleness) {
        return new MachineState(activity, null, progress, shown, readings, note).withTiming(staleness);
    }
}
