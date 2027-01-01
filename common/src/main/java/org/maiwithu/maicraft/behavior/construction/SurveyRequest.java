// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.construction;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import org.maiwithu.maicraft.behavior.permission.StructureProtection;
import org.maiwithu.maicraft.kernel.param.ParamValues;

/** 本次勘查和确认的范围。改建只认点名档案原来就有、而且现场仍然对得上的方块。 */
public record SurveyRequest(boolean only, String confirmation, StructureProtection target, Blueprint original) {
    public static SurveyRequest from(ParamValues params) {
        return new SurveyRequest(params.has("survey_only") && params.bool("survey_only"),
                params.has("confirm_site") ? params.text("confirm_site") : null, StructureProtection.NONE, null);
    }

    public SurveyRequest renovating(StructureProtection archive, Blueprint previous) {
        return new SurveyRequest(only, confirmation, archive, previous);
    }

    boolean includes(BlockPos pos, BlockState state, StructureProtection owner) {
        if (original == null || owner.protects() && !owner.equals(target)) return false;
        return original.cellAt(pos).filter(cell -> !cell.state().isAir() && state.is(cell.state().getBlock())).isPresent();
    }
}
