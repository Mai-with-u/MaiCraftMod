// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.deposit;

import org.maiwithu.maicraft.ability.machine.spi.MachineFeeding;
import org.maiwithu.maicraft.behavior.inventory.containers.BucketInput;
import org.maiwithu.maicraft.ability.machine.spi.MachineType;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

import net.minecraft.world.level.Level;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.state.BlockState;

import org.maiwithu.maicraft.behavior.perception.Scene;
import org.maiwithu.maicraft.behavior.perception.SceneSign;
import org.maiwithu.maicraft.behavior.worldmemory.WorldMemory;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;

/**
 * 找位置的生产实现：观察编号与看得见的告示牌从感知的场景表里查，记得的地点从世界记忆里查，脚下按角色此刻的位置读。
 */
final class LiveDepositPlaces implements DepositApi.FindsPlaces {

    private final List<MachineType> machines;
    private final Supplier<Scene> scene;
    private final WorldMemory memory;
    private final Supplier<PlayerContext> contexts;

    LiveDepositPlaces(Supplier<Scene> scene, WorldMemory memory, Supplier<PlayerContext> contexts, List<MachineType> machines) {
        this.machines = machines;
        this.scene = Objects.requireNonNull(scene, "scene");
        this.memory = Objects.requireNonNull(memory, "memory");
        this.contexts = Objects.requireNonNull(contexts, "contexts");
    }

    @Override public Optional<WorldPosition> seen(String seenId) {
        Scene current = scene.get();
        return current == null ? Optional.empty() : current.lookup(seenId).map(entry -> entry.position());
    }

    @Override public Optional<WorldPosition> landmark(String name) {
        return memory.place(name);
    }

    // 主播立的"仓库"路牌：和 observe 里列的是同一份看得见的告示牌。
    @Override public List<SceneSign> signs() {
        Scene current = scene.get();
        return current == null ? List.of() : current.signs();
    }

    // 只按点名那一格的真实机器找投法，不向相邻管道、终端或其他机器转投。
    @Override public Optional<BucketInput> bucketInputAt(WorldPosition at) {
        return blockAt(at).flatMap(state -> machines.stream().filter(type -> type.covers(state)).findFirst())
                .flatMap(MachineType::feeding).flatMap(MachineFeeding::bucketInput);
    }

    @Override public Optional<String> blockIdAt(WorldPosition at) {
        return blockAt(at).map(state -> BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString());
    }

    private Optional<BlockState> blockAt(WorldPosition at) {
        PlayerContext current = contexts.get();
        Level level = current == null ? null : current.gameLevel();
        if (level == null || at == null) {
            return Optional.empty();
        }
        // 只读当前维度已加载格子的实心或设备方块，避免把空气或异维度坐标错报成具体方块。
        String hereDim = level.dimension().location().toString();
        if (at.dimension() != null && !at.dimension().equals(hereDim)) {
            return Optional.empty();
        }
        BlockPos cell = new BlockPos(at.x(), at.y(), at.z());
        if (!level.isLoaded(cell)) {
            return Optional.empty();
        }
        BlockState state = level.getBlockState(cell);
        return state.isAir() ? Optional.empty() : Optional.of(state);
    }

    @Override public BlockPos feet() {
        PlayerContext current = contexts.get();
        return current == null || current.player() == null ? null : current.player().blockPosition();
    }
}
