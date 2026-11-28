// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.interaction.spi;

import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Predicate;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import org.maiwithu.maicraft.behavior.interaction.FirstPersonScene;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.task.Action;

/**
 * 挂载在世界里的物理结构（子世界）方块交互接口：把子世界内方块的查找、读取、靠近与第一人称瞄准现场
 * 暴露给通用方块交互与用东西能力，让通用交互透明支持子世界内的坐垫与方块，同时保持 common 层不依赖任何具体模组。
 */
public interface SubWorldBlockAccess {

    /**
     * 命中在子世界里的一格方块。
     *
     * @param structureId 所属物理结构身份
     * @param localCell   结构地块里的局部方块格（发包与瞄准使用）
     * @param worldCell   方块此刻在主世界里对应的整格坐标（展示与距离参考使用）
     * @param worldCenter 方块中心此刻在主世界里的精确坐标
     * @param state       从结构地块读出的真实方块状态
     */
    record SubWorldBlock(String structureId, BlockPos localCell, BlockPos worldCell, Vec3 worldCenter,
                         BlockState state) {
        public SubWorldBlock {
            Objects.requireNonNull(structureId, "structureId");
            localCell = Objects.requireNonNull(localCell, "localCell").immutable();
            worldCell = Objects.requireNonNull(worldCell, "worldCell").immutable();
            Objects.requireNonNull(worldCenter, "worldCenter");
            Objects.requireNonNull(state, "state");
        }
    }

    /**
     * 按主世界坐标查挂载在此处的子世界方块：当主世界该格为空气或不符合要求时调用。
     * 若提供 {@code preferredMatch}，在物理结构旋转或微偏移导致世界格落在边界时优先匹配满足条件的邻近子世界方块。
     */
    Optional<SubWorldBlock> blockAtWorld(BlockPos worldCell, Predicate<BlockState> preferredMatch);

    /** 按物理结构身份与地块局部坐标实时读该格方块状态；结构消失、地块未加载或变成空气时为空。 */
    Optional<SubWorldBlock> blockAtLocal(String structureId, BlockPos localCell);

    /**
     * 在主世界 {@code worldCenter} 半径 {@code radius} 格内的所有已挂载子世界中，
     * 找出满足 {@code match} 且未被 {@code skipWorldCell} 跳过、距中心世界距离最近的一格方块。
     */
    Optional<SubWorldBlock> nearestBlock(BlockPos worldCenter, int radius, Predicate<BlockState> match,
                                         Predicate<BlockPos> skipWorldCell);

    /**
     * 生成靠近指定子世界方块的动作：角色已在结构上够得着时立即完成，否则走上甲板或船边站到够得着、看得见的位置。
     */
    Optional<Action> approach(String structureId, BlockPos localCell, Direction face, Permissions permissions);

    /**
     * 提供对着该物理结构的第一人称现场：镜头瞄准换算后的世界坐标，发包交结构地块局部命中。
     */
    Optional<Function<PlayerContext, FirstPersonScene>> scene(String structureId);
}
