// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.machine;

import java.util.List;

import net.minecraft.core.BlockPos;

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
import org.maiwithu.maicraft.behavior.recipe.ShownRecipe;

/** 机器运行经历：选配方时只作同档最后比较，选定后在真实推进中计时并按确认终态留档。 */
final class MachineRunExperience {
    private static final ShadowRanking.Goal GOAL =
            new ShadowRanking.Goal(ResourcePrices.timeOnly(), 0, 0, 0, 0, .9, 0);

    private final MachineServices services;
    private final AttemptCollector attempts;
    private final AttemptRun run;

    MachineRunExperience(MachineServices services) {
        this.services = services;
        this.attempts = services.attempts();
        this.run = new AttemptRun(attempts);
    }

    double recipePreference(ShownRecipe recipe, String typeId, String targetItem, BlockPos cell, long asOf) {
        if (!attempts.mode().applies() || asOf < 0 || attempts.history().size() == 0) return Double.NaN;
        double raw = raw(recipe);
        var prior = List.of(new AttemptAtom(1, CostAmount.time(raw), AttemptEnd.DONE));
        CostView view = attempts.predict(key(recipe, typeId, targetItem, cell), raw, prior, asOf);
        return view.weight() <= 0 ? Double.NaN : ShadowRanking.scored(view, GOAL);
    }

    void begin(ShownRecipe recipe, String typeId, String targetItem, BlockPos cell, long gameTick) {
        run.begin(key(recipe, typeId, targetItem, cell), raw(recipe), gameTick);
        run.markUnobserved(CostPart.HP, CostPart.HUNGER, CostPart.WEAR, CostPart.ITEMS);
    }

    void advance(long gameTick) {
        run.advance(gameTick);
    }

    void finish(AttemptEnd end, String why) {
        run.finishNow(end, why);
    }

    private AttemptKey key(ShownRecipe recipe, String typeId, String targetItem, BlockPos cell) {
        String dimension = services.world().playerSpot().map(MachineWorldView.Spot::dimension).orElse("unknown");
        String method = "machine_run/" + recipe.category() + "/" + recipe.inputs().size();
        String area = cell == null ? "" : cell.getX() + "/" + cell.getY() + "/" + cell.getZ();
        return new AttemptKey(dimension, targetItem, method, typeId, area);
    }

    private static double raw(ShownRecipe recipe) {
        return Math.max(1, recipe.inputs().size());
    }
}
