// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.survival.beds;

import java.util.List;
import java.util.Set;

import net.minecraft.core.BlockPos;

import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 找床的只读接口：扫一片已加载的世界，给出候选床与"扫完没有"。测试给固定值。
 *
 * <p>扫描分几刻走，{@code complete=false} 时找到的部分只是已扫到的，不能当成"附近没有床"。
 */
public interface BedScanner {

    /**
     * 扫到的候选床与是否扫完。
     *
     * @param excluded           试过不行的床，不再报
     * @param protectedLandmarks 这次任务额外不许碰的地标名；落进这些地标的床按受保护筛掉
     */
    BedScan scan(TickContext context, Set<BlockPos> excluded, Set<String> protectedLandmarks);

    /** 点名睡觉地点时允许特意回访，夜休与没给地点的睡觉只看日常候选。 */
    default BedScan inArea(TickContext context, Set<BlockPos> excluded, Set<String> protectedLandmarks) {
        return scan(context, excluded, protectedLandmarks);
    }

    /** 在这张床上躺下了：记下来，下次夜里离它不远就回来睡。 */
    default void sleptIn(BlockPos bed) {}

    /** 自己放下的床收回背包了：那张床不再在世界里，从"睡过的床"里忘掉，免得下次按记忆走个空。 */
    default void forgotBed(BlockPos bed) {}

    /** 一次扫描的结果。 */
    record BedScan(List<BedCandidate> candidates, boolean complete) {
    }
}
