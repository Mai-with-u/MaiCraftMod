// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat;

import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Predicate;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.state.BlockState;

import org.maiwithu.maicraft.behavior.interaction.FirstPersonScene;
import org.maiwithu.maicraft.behavior.interaction.spi.SubWorldBlockAccess;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.task.Action;

/**
 * 联动模组交来的子世界方块交互，登记表给它包的一层：模组停用或接口对不上时一律降级回答找不到、不可用，
 * 通用交互自然回落到主世界，不会变成任务的内部错误。
 */
final class CompatSubWorldBlockAccess implements SubWorldBlockAccess {

    private final CompatModule module;
    private final SubWorldBlockAccess access;

    CompatSubWorldBlockAccess(CompatModule module, SubWorldBlockAccess access) {
        this.module = Objects.requireNonNull(module, "module");
        this.access = Objects.requireNonNull(access, "access");
    }

    @Override public Optional<SubWorldBlock> blockAtWorld(BlockPos worldCell, Predicate<BlockState> preferredMatch) {
        return DegradedAnswer.ask(module, () -> access.blockAtWorld(worldCell, preferredMatch), Optional.empty());
    }

    @Override public Optional<SubWorldBlock> blockAtLocal(String structureId, BlockPos localCell) {
        return DegradedAnswer.ask(module, () -> access.blockAtLocal(structureId, localCell), Optional.empty());
    }

    @Override public Optional<SubWorldBlock> nearestBlock(BlockPos worldCenter, int radius, Predicate<BlockState> match,
            Predicate<BlockPos> skipWorldCell) {
        return DegradedAnswer.ask(module, () -> access.nearestBlock(worldCenter, radius, match, skipWorldCell),
                Optional.empty());
    }

    @Override public Optional<Action> approach(String structureId, BlockPos localCell, Direction face,
            Permissions permissions) {
        return DegradedAnswer.ask(module, () -> access.approach(structureId, localCell, face, permissions),
                Optional.empty());
    }

    @Override public Optional<Function<PlayerContext, FirstPersonScene>> scene(String structureId) {
        return DegradedAnswer.ask(module, () -> access.scene(structureId), Optional.empty());
    }
}
