// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.construction;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.core.BlockPos;

import org.maiwithu.maicraft.behavior.acquire.spi.AcquisitionCost;
import org.maiwithu.maicraft.behavior.experience.AttemptCollector;
import org.maiwithu.maicraft.behavior.experience.AttemptEnd;
import org.maiwithu.maicraft.behavior.experience.AttemptKey;
import org.maiwithu.maicraft.behavior.experience.AttemptRun;
import org.maiwithu.maicraft.behavior.experience.CostPart;
import org.maiwithu.maicraft.behavior.experience.RecoveryChoices;

/**
 * 放置受阻后的换面恢复：每一次试面按真实推进留档；换面前把还合法的候选面、目标格、
 * 随身材料与所站位置做成可观察小图，只要还剩的面里已有匹配读数，就用完整枚举比较整套换面顺序；
 * 没有读数的面保留按几何与工具算出的先验。冷启动、关闭与观察档或预算耗尽都保留原候选顺序。
 */
final class PlacementRecovery {
    private final AttemptCollector attempts;
    private final AttemptRun run;
    private final int budget;

    PlacementRecovery(AttemptCollector attempts) {
        this(attempts, RecoveryChoices.BUDGET);
    }

    PlacementRecovery(AttemptCollector attempts, int budget) {
        this.attempts = attempts;
        this.run = new AttemptRun(attempts);
        this.budget = budget;
    }

    void begin(PlannedCell cell, PlacementAttempt.Candidate candidate, String itemId,
               ConstructionServices services, long gameTick) {
        failed(gameTick);
        run.begin(key(cell, candidate, itemId, services.site().dimension()), raw(candidate, services), gameTick);
        run.markUnobserved(CostPart.HP, CostPart.HUNGER, CostPart.WEAR, CostPart.ITEMS);
    }

    void advance(long gameTick) {
        run.advance(gameTick);
    }

    /** 外层取消施工时，已经走过的路仍有记录，但没有证据说这一面一定放不了。 */
    void cancel() {
        run.finishNow(AttemptEnd.CANCELLED, "closed");
    }

    void placed(long gameTick) {
        if (run.active()) run.finish(gameTick, AttemptEnd.DONE, "");
    }

    void failed(long gameTick) {
        if (run.active()) run.finish(gameTick, AttemptEnd.BLOCKED, "face_failed");
    }

    /**
     * 在还剩下的合法候选面里挑下一面；返回空表示保留原顺序。
     * 状态只含当前可见的目标格、随身材料、站点位置、候选面集合与工具物品，不读取隐藏的方块内容或掉落。
     */
    PlacementAttempt.Candidate choose(ConstructionServices services, PlannedCell cell,
                                      List<PlacementAttempt.Candidate> remaining, String itemId) {
        if (!attempts.mode().applies() || remaining.size() < 2 || remaining.size() > RecoveryChoices.LIMIT) return null;
        if (services.site().creative() || services.site().carried(itemId) <= 0) return null;
        // 只把当前仍能点的面交给恢复规划，失败后由施工现场重新核对库存、脚下位置与剩余面。
        var choices = new ArrayList<RecoveryChoices.Choice>();
        for (var candidate : remaining) {
            var key = key(cell, candidate, itemId, services.site().dimension());
            choices.add(new RecoveryChoices.Choice(key, raw(candidate, services), 0));
        }
        int first = RecoveryChoices.first(attempts, choices, budget);
        return first == 0 ? null : remaining.get(first);
    }

    static AttemptKey key(PlannedCell cell, PlacementAttempt.Candidate candidate, String itemId, String dimension) {
        BlockPos offset = candidate.clicked().offset(-cell.pos().getX(), -cell.pos().getY(), -cell.pos().getZ());
        String method = "face/" + candidate.face().getName() + (candidate.direct() ? "/direct" : "/support")
                + "/" + offset.getX() + "/" + offset.getY() + "/" + offset.getZ();
        String area = cell.pos().getX() + "/" + cell.pos().getY() + "/" + cell.pos().getZ();
        return new AttemptKey(dimension == null || dimension.isBlank() ? "unknown" : dimension,
                "place", method, itemId, area);
    }

    /** 试这一面的可见原价：从站的位置到那一面中心的直走按现有每格刻数折算，再按一次点击动作算。 */
    static double raw(PlacementAttempt.Candidate candidate, ConstructionServices services) {
        BlockPos feet = services.site().feet();
        double distance = feet == null ? 0 : Math.sqrt(PlacementOrder.faceDistanceSquared(candidate, feet));
        return Math.max(1, distance * AcquisitionCost.ticksPerBlock() + AcquisitionCost.ticksPerAction());
    }
}
