// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.farmersdelight;

import java.util.List;
import java.util.Optional;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;

import org.maiwithu.maicraft.ability.machine.spi.MachineState;

/**
 * 读农夫乐事方块的模组读写接口（双端通用）：厨锅的餐与供热、灶台顶面的食物、煎锅的料
 * 与展示煎锅的火焰附加等级、切割板板上的东西。这些方块实体把内容随方块更新包同步，
 * 客户端与服务端世界里都直接可读；煮的进度不暴露给外部读取接口。
 * 读写实现在 NeoForge 模块里，测试里用替身。
 */
public interface FarmersDelightReads {

    /** 没有读写实现时用：读不出任何东西。 */
    FarmersDelightReads NONE = new FarmersDelightReads() {
        @Override public Optional<List<MachineState.Shown>> meal(Level level, BlockPos at) {
            return Optional.empty();
        }

        @Override public Optional<Boolean> heated(Level level, BlockPos at) {
            return Optional.empty();
        }

        @Override public Optional<List<MachineState.Shown>> stoveTop(Level level, BlockPos at) {
            return Optional.empty();
        }

        @Override public Optional<List<MachineState.Shown>> skilletContents(Level level, BlockPos at) {
            return Optional.empty();
        }

        @Override public Optional<Integer> skilletFireAspect(Level level, BlockPos at) {
            return Optional.empty();
        }

        @Override public Optional<List<MachineState.Shown>> cuttingBoardContents(Level level, BlockPos at) {
            return Optional.empty();
        }

        @Override public Optional<Boolean> cuttingBoardCarved(Level level, BlockPos at) {
            return Optional.empty();
        }
    };

    /**
     * 这一格厨锅里做好的餐：餐品显示格与成品输出格里现在有什么；不是厨锅、没加载给空，
     * 空锅给空表。汤类的餐没配碗时留在显示格不出来，两格一起列。
     */
    Optional<List<MachineState.Shown>> meal(Level level, BlockPos at);

    /** 这一格厨锅或煎锅下方有没有热源（篝火、点着的灶台这类，隔着导热方块也算一格深）；不是这两样给空。 */
    Optional<Boolean> heated(Level level, BlockPos at);

    /** 这一格灶台顶面六格的食物；不是灶台、没加载给空，空着给空表。 */
    Optional<List<MachineState.Shown>> stoveTop(Level level, BlockPos at);

    /** 这一格煎锅锅里的食材（锅里同时只有一份）；不是煎锅、没加载给空，空锅给空表。 */
    Optional<List<MachineState.Shown>> skilletContents(Level level, BlockPos at);

    /** 这一格煎锅展示的煎锅物品的火焰附加等级；不是煎锅给空，没附魔给 0。 */
    Optional<Integer> skilletFireAspect(Level level, BlockPos at);

    /** 这一格切割板上放着的东西（食材，或被雕刻上去的工具）；不是切割板、没加载给空，空板给空表。 */
    Optional<List<MachineState.Shown>> cuttingBoardContents(Level level, BlockPos at);

    /** 这一格切割板上放的是不是雕刻展示的工具；不是切割板给空。 */
    Optional<Boolean> cuttingBoardCarved(Level level, BlockPos at);
}
