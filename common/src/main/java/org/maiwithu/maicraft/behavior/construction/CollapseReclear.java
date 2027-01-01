// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.construction;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Blocks;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TaskRecords;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 塌落重清：放砖前发现原格被上方塌落的重力方块（黑沙、沙子、沙砾）重新填实时，退回把这一格清干净再放。
 * 委托清障动作清那一格（不把原格放进许可豁免里自己开路），清净了放回队头立刻重砌，仍被占就再清，
 * 同一格最多重清几次，防住上方砂塔连环塌落的死循环。
 */
final class CollapseReclear {

    private static final Logger LOG = LoggerFactory.getLogger(CollapseReclear.class);
    /** 正常单格放砖前发现被非目标实心方块重占（如上方黑沙塌落）时，同一格最多退回重清几次。 */
    private static final int MAX_RECLEAR_PER_CELL = 4;

    private final ConstructionServices services;
    private final ConstructionSite site;
    private final TaskRecords records;
    private final Permissions permissions;
    /** 砌筑主线：重清的小动作挂在它名下推进，放回队头、认进展与挑下一格都回到它。 */
    private final PlacingWork placing;
    /** 放砖前发现被重占而退回重清的格及已重清次数：防止连续塌落死循环。 */
    private final Map<BlockPos, Integer> reclearCounts = new HashMap<>();
    /** 正在退回重清的格：清障子动作由砌筑主线逐刻推进，清完回到重清收尾。 */
    private PlannedCell reclearing;

    CollapseReclear(ConstructionServices services, ConstructionSite site, TaskRecords records, Permissions permissions,
                    PlacingWork placing) {
        this.services = services;
        this.site = site;
        this.records = records;
        this.permissions = permissions;
        this.placing = placing;
    }

    /** 重清进行中吗：重清子动作被外来失败打断时，砌筑主线靠它决定怎么收。 */
    boolean inProgress() {
        return reclearing != null;
    }

    // 正常单格放砖前判断原格是不是又被非目标实心方块重占（例如清障后上方黑沙塌落填实）：
    // 双层半砖、雪层这类正在叠加完成的同种进度态不算重占。
    boolean reoccupied(PlannedCell cell, BlockPos placeAt) {
        if (!placeAt.equals(cell.pos()) || !placing.occupied(placeAt)) return false;
        return !PlacementPrediction.isProgress(cell, Blocks.AIR.defaultBlockState(), services.site().state(placeAt));
    }

    // 原格被塌落方块重占：先委托清障动作把该格清干净（不把原格放进 guarded 自锁），再排回队头继续砌筑。
    ActionStatus start(PlannedCell cell) {
        BlockPos pos = cell.pos().immutable();
        int tried = reclearCounts.getOrDefault(pos, 0);
        if (tried >= MAX_RECLEAR_PER_CELL) {
            site.giveUp(pos, Problem.Kind.STUCK, "清完后一再被塌落方块重占，放不上去");
            return placing.nextCell();
        }
        if (services.digs() == null) {
            site.giveUp(pos, Problem.Kind.UNSUPPORTED, "那一格又被别的方块占住，且挖掘没接上，清不了");
            return placing.nextCell();
        }
        reclearCounts.put(pos, tried + 1);
        reclearing = cell;
        LOG.info("[施工] 放 {}：原格又被 {} 占住，先退回重清再放", pos.toShortString(),
                BuiltInRegistries.BLOCK.getKey(services.site().state(pos).getBlock()));
        placing.begin(new ClearingWork(services, site, records, permissions, List.of(cell), null),
                "重清被占住的 " + pos.toShortString());
        return ActionStatus.progressed();
    }

    // 重清收尾：清净了就放回队头立刻重砌，同时作废周边因被实心黑沙挡住而记下的坏走近；仍被占就再清直到上限。
    ActionStatus settle() {
        PlannedCell target = reclearing;
        reclearing = null;
        if (!site.needsWork(target.pos())) return placing.nextCell();
        if (reoccupied(target, target.pos())) return start(target);
        placing.blockPlaced(target.pos());
        placing.requeueFirst(target);
        return placing.nextCell();
    }

    // 重清子动作失败：清理动作内部已按真实原因记账或放弃，这里只清掉重清态后继续其余格子。
    ActionStatus fail(ActionStatus.Failed failure) {
        if (failure.problem().kind() == Problem.Kind.NEED_APPROVAL) return failure;
        reclearing = null;
        return placing.nextCell();
    }
}
