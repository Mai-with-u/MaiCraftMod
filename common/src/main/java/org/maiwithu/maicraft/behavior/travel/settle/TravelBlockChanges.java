// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.travel.settle;

import java.util.List;
import java.util.function.Consumer;

import net.minecraft.core.BlockPos;
import org.maiwithu.maicraft.behavior.navigation.WalkRun;
import org.maiwithu.maicraft.kernel.result.Change;

/** 每段路只登记新挖和新垫的格子，换了一段走到运行就从这段的第一格开始。 */
final class TravelBlockChanges {
    /** 垫块记账的光标：跟着当前走到运行走，换段重新记。 */
    private WalkRun placementsRecordedFor;
    private int recordedPlacements;
    /** 这段走到里已经记进变化的挖掉方块数。 */
    private int recordedBreaks;

    /** 路上垫的临时方块逐刻记进变化：取消或空转收场时也已经记下，不用等到结算那一刻。 */
    void observe(WalkRun walk, ReadsPlacedBlocks placedBlocks, DetourProgress detour, Consumer<Change> record) {
        if (placementsRecordedFor != walk) {
            placementsRecordedFor = walk;
            recordedPlacements = 0;
            recordedBreaks = 0;
        }
        List<BlockPos> placed = placedBlocks.placedDuringCurrentWalk();
        for (int i = recordedPlacements; i < placed.size(); i++) {
            BlockPos cell = placed.get(i);
            detour.placed(cell);
            // 垫路用的临时方块先不自动收回；要不要拆由玩家看了结果再决定。
            record.accept(new Change(Change.Kind.BLOCK_PLACED, cell.toShortString(), 1,
                    "垫路用的临时方块，没有自动收回"));
        }
        recordedPlacements = placed.size();
        // 开路挖掉的方块也进变化：挖了哪几格要说清，none 许可下根本不该有这一路。
        List<String> dug = placedBlocks.brokenDuringCurrentWalk();
        for (int i = recordedBreaks; i < dug.size(); i++) {
            detour.dug(dug.get(i));
            record.accept(new Change(Change.Kind.BLOCK_BROKEN, dug.get(i), 1, placedBlocks.breakNote(dug.get(i))));
        }
        recordedBreaks = dug.size();
    }
}
