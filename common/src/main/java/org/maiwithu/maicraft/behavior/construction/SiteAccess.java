// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.construction;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.AbstractChestBlock;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.maiwithu.maicraft.behavior.construction.ConstructionApi.ReadsSite;
import org.maiwithu.maicraft.behavior.navigation.util.BlockPassability;

/** 在脚和头两层叠上蓝图，检查既有出入口、楼梯和局部通道有没有被占住。 */
final class SiteAccess {
    private final ReadsSite world;
    private final Blueprint plan;
    /** 施工自己走近垫下的格（工地账给）：评估现状通路时按没有算——它们等着施工去改，不算既有通道上的东西。 */
    private final Set<BlockPos> approachPlaced;

    SiteAccess(ReadsSite world, Blueprint plan) {
        this(world, plan, Set.of());
    }

    /** 复核沿用开工前的通路，施工自己刚砌的墙不算旧走廊。 */
    SiteAccess(ReadsSite world, Blueprint plan, Set<BlockPos> approachPlaced) {
        this.approachPlaced = approachPlaced;
        this.world = world;
        this.plan = plan;
    }

    /** 空气、可穿过的植物和可以打开的门都能作为通路，门开关状态不改变判断。 */
    static boolean passable(BlockState state) {
        return state.isAir() || state.canBeReplaced() && state.getFluidState().isEmpty()
                || entrance(state) || !state.blocksMotion() && state.getFluidState().isEmpty();
    }

    static boolean entrance(BlockState state) {
        return state.getBlock() instanceof DoorBlock || state.getBlock() instanceof FenceGateBlock;
    }

    /** 一格会影响脚位和它下面一格的头顶。只在已有用处真的消失时提问。 */
    void effects(PlannedCell cell, Set<String> impacts) {
        BlockPos p = cell.pos();
        if (!world.loaded(p)) return;
        BlockState old = world.state(p);
        // 换地基也要先拆旧支撑，门、铁轨和红石粉可能随之掉落；野草随地形清理。
        BlockPos top = p.above();
        if (!passable(old) && world.loaded(top) && BuildOrder.needsSupport(world.state(top))
                && known(top) && !world.natural(top) && !removed(top)) {
            impacts.add("拆掉支撑会影响 " + top.toShortString());
        }
        if (passable(cell.state()) && passable(old)) return;
        if (!passable(cell.state()) && world.loaded(p.below()) && world.state(p.below()).getBlock() instanceof AbstractChestBlock<?>
                && known(p.below()) && !removed(p.below())) impacts.add("箱盖上方被占 " + p.below().toShortString());
        for (BlockPos feet : List.of(p, p.below(), top)) {
            // 既考虑脚、头位置被占，也考虑门口地面被挖。能站的判据与寻路一致。
            if (!open(feet, false) || open(feet, true)) continue;
            if (world.state(feet.below()).getBlock() instanceof StairBlock && known(feet.below())
                    && !removed(feet.below())) impacts.add("楼梯上方被挡 " + feet.below().toShortString());
            for (Direction direction : Direction.Plane.HORIZONTAL) {
                BlockPos near = feet.relative(direction);
                if (!world.loaded(near)) continue;
                BlockState state = world.state(near);
                // 设备仍有其他可站的操作面时不要求额外许可。
                if (state.hasBlockEntity() && known(near) && !removed(near) && !anotherSide(near)) {
                    impacts.add("设施旁最后一处平地被占 " + near.toShortString());
                }
                if (entrance(state) && state.getValue(BlockStateProperties.HORIZONTAL_FACING).getAxis() == direction.getAxis()
                        && known(near) && !removed(near)) impacts.add("门口通行被挡 " + near.toShortString());
                if (state.getBlock() instanceof StairBlock && state.getValue(BlockStateProperties.HORIZONTAL_FACING).getAxis() == direction.getAxis()
                        && known(near) && !removed(near)) impacts.add("楼梯通行被挡 " + near.toShortString());
            }
            // 比较原本可走的相邻格。能在附近绕行就不把普通空地上的一堵墙说成封路。
            if (!known(feet.below())) continue;
            for (Direction axis : List.of(Direction.NORTH, Direction.EAST)) {
                BlockPos start = feet.relative(axis);
                BlockPos end = feet.relative(axis.getOpposite());
                if (open(feet.relative(axis.getClockWise()), false) && open(feet.relative(axis.getCounterClockWise()), false)) continue;
                if (open(start, true) && open(end, true) && open(start, false) && open(end, false)
                        && !connected(start, end, feet)) impacts.add("局部通道被截断 " + feet.toShortString());
            }
        }
    }

    private boolean known(BlockPos p) {
        // 走近垫下的格不算「已知」：垫的是临时脚手架，不把垫块当成既有设施、楼梯或门口来计较。
        return !approachPlaced.contains(p) && (world.structure(p).protects() || world.visible(p));
    }

    private boolean removed(BlockPos pos) {
        return plan.cellAt(pos).map(cell -> !cell.state().is(world.state(pos).getBlock())).orElse(false);
    }

    private BlockState at(BlockPos p, boolean after) {
        // 评估现状可不可以站时，走近垫下的格按空气算：垫块是施工自己垫的脚手架，不算「现场被占」。
        if (!after && approachPlaced.contains(p)) return Blocks.AIR.defaultBlockState();
        return after ? plan.cellAt(p).map(PlannedCell::state).orElseGet(() -> world.state(p)) : world.state(p);
    }

    private boolean anotherSide(BlockPos facility) {
        for (Direction side : Direction.Plane.HORIZONTAL) {
            BlockPos next = facility.relative(side);
            if (!world.loaded(next) || open(next, true)) return true;
        }
        return false;
    }

    private boolean open(BlockPos p, boolean after) {
        return BlockPassability.standable(pos -> world.loaded(pos) ? at(pos, after) : null, p);
    }

    private boolean connected(BlockPos start, BlockPos end, BlockPos center) {
        Set<BlockPos> visited = new HashSet<>();
        ArrayDeque<BlockPos> queue = new ArrayDeque<>();
        queue.add(start);
        visited.add(start);
        while (!queue.isEmpty()) {
            BlockPos here = queue.remove();
            if (here.equals(end)) return true;
            for (Direction direction : Direction.Plane.HORIZONTAL) {
                BlockPos next = here.relative(direction);
                if (next.distManhattan(center) <= 5 && visited.add(next) && open(next, true)) queue.add(next);
            }
        }
        return false;
    }
}
