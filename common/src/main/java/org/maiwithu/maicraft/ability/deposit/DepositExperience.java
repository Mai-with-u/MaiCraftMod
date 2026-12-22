// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.deposit;

import java.util.List;

import org.maiwithu.maicraft.behavior.acquire.spi.AcquisitionCost;
import org.maiwithu.maicraft.behavior.experience.AttemptAtom;
import org.maiwithu.maicraft.behavior.experience.AttemptCollector;
import org.maiwithu.maicraft.behavior.experience.AttemptEnd;
import org.maiwithu.maicraft.behavior.experience.AttemptKey;
import org.maiwithu.maicraft.behavior.experience.AttemptRun;
import org.maiwithu.maicraft.behavior.experience.CostAmount;
import org.maiwithu.maicraft.behavior.experience.CostPart;
import org.maiwithu.maicraft.behavior.experience.CostView;
import org.maiwithu.maicraft.behavior.experience.ResourcePrices;
import org.maiwithu.maicraft.behavior.experience.ShadowRanking;
import org.maiwithu.maicraft.behavior.inventory.containers.ContainerChooser;

/** 存东西到容器的历史观测：每个目标容器一次真实存放记一笔；同“已存同类/有空位”档内按预计耗时选箱。 */
final class DepositExperience {
    private static final ShadowRanking.Goal GOAL =
            new ShadowRanking.Goal(ResourcePrices.timeOnly(), 0, 0, 0, 0, .9, 0);

    private final AttemptCollector attempts;
    private final AttemptRun run;

    DepositExperience(AttemptCollector attempts) {
        this.attempts = attempts;
        this.run = new AttemptRun(attempts);
    }

    long now() {
        return attempts.history().now();
    }

    boolean active() {
        return run.active();
    }

    double preference(ContainerChooser.Candidate candidate, String itemTypeId, long asOf) {
        if (!attempts.mode().applies() || asOf < 0 || attempts.history().size() == 0) return Double.NaN;
        double raw = raw(candidate);
        var prior = List.of(new AttemptAtom(1, CostAmount.time(raw), AttemptEnd.DONE));
        CostView view = attempts.predict(key(candidate, itemTypeId), raw, prior, asOf);
        return ShadowRanking.scored(view, GOAL);
    }

    void begin(ContainerChooser.Candidate candidate, String itemTypeId, long gameTick) {
        run.begin(key(candidate, itemTypeId), raw(candidate), gameTick);
        run.markUnobserved(CostPart.HP, CostPart.HUNGER, CostPart.WEAR, CostPart.ITEMS);
    }

    void advance(long gameTick) {
        run.advance(gameTick);
    }

    void finish(long gameTick, AttemptEnd end, String why) {
        run.finish(gameTick, end, why);
    }

    void finishNow(AttemptEnd end, String why) {
        run.finishNow(end, why);
    }

    private static AttemptKey key(ContainerChooser.Candidate candidate, String itemTypeId) {
        String dimension = candidate.at().dimension();
        String area = candidate.at().x() + "/" + candidate.at().y() + "/" + candidate.at().z();
        return new AttemptKey(dimension == null || dimension.isBlank() ? "unknown" : dimension,
                "deposit", "store/" + (itemTypeId == null ? "" : itemTypeId), "hand", area);
    }

    private static double raw(ContainerChooser.Candidate candidate) {
        return Math.max(1, candidate.walkCost() * AcquisitionCost.ticksPerBlock());
    }
}
