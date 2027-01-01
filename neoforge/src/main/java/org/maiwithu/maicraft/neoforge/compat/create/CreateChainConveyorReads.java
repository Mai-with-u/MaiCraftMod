// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.neoforge.compat.create;

import java.util.Optional;
import java.util.Set;

import com.simibubi.create.content.kinetics.chainConveyor.ChainConveyorBlockEntity;
import com.simibubi.create.content.kinetics.chainConveyor.ChainConveyorBlockEntity.ConnectionStats;
import com.simibubi.create.foundation.utility.CreateLang;
import com.simibubi.create.infrastructure.config.AllConfigs;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;

import org.maiwithu.maicraft.compat.create.CreateChainConveyors;

/**
 * 读机械动力链条输送机的读写实现：已连着的那几台在方块实体的公开字段 connections 上（相对位置，双端一致），
 * 一条链要几根锁链按方块实体自己的静态算法，最长与最多几条读 Create 的服务器配置，
 * 清掉接线起点时说的话取 Create 自己的语言条目。只翻译，不判断。
 */
public final class CreateChainConveyorReads implements CreateChainConveyors {

    @Override public Optional<Set<BlockPos>> connections(Level level, BlockPos at) {
        if (!level.isLoaded(at) || !(level.getBlockEntity(at) instanceof ChainConveyorBlockEntity conveyor)) {
            return Optional.empty();
        }
        return Optional.of(Set.copyOf(conveyor.connections));
    }

    @Override public int chainCost(BlockPos delta) {
        return ChainConveyorBlockEntity.getChainCost(delta);
    }

    @Override public int maxLength() {
        return AllConfigs.server().kinetics.maxChainConveyorLength.get();
    }

    @Override public int maxConnections() {
        return AllConfigs.server().kinetics.maxChainConveyorConnections.get();
    }

    // 连线几何在方块实体的公开字段 connectionStats 上（按需现算的起点、终点、链长与切出角）。
    @Override public Optional<ConnectionGeometry> connectionGeometry(Level level, BlockPos at, BlockPos relative) {
        if (!level.isLoaded(at) || !(level.getBlockEntity(at) instanceof ChainConveyorBlockEntity conveyor)) {
            return Optional.empty();
        }
        conveyor.prepareStats();
        ConnectionStats stats = conveyor.connectionStats == null ? null : conveyor.connectionStats.get(relative);
        if (stats == null) return Optional.empty();
        return Optional.of(new ConnectionGeometry(stats.tangentAngle(), stats.chainLength(), stats.start(), stats.end()));
    }

    // 手持锁链潜行按右键清掉起点时，ChainConveyorConnectionHandler 发到动作栏的就是这一条。
    @Override public String selectionClearedText() {
        return CreateLang.translateDirect("chain_conveyor.selection_cleared").getString();
    }
}
