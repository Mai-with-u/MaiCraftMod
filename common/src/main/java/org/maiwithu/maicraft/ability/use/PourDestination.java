// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.use;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;

import org.maiwithu.maicraft.behavior.interaction.ItemUseAim;
import org.maiwithu.maicraft.kernel.result.Change;

/** 倒桶前后对照同一片现场。交互按手上的桶确认，去向只按读到的变化说。 */
record PourDestination(List<Cell> cells, long stored) {

    /** 只保存出手前看得见的格子，避免把后来加载出来的水源当成本次倒出的。 */
    record Cell(BlockPos pos, String block, UseApi.ReadsWorld.Fluid fluid) {}

    static PourDestination before(UseApi.ReadsWorld world, ResolvedTarget target, UseApi.Built.Ready use) {
        if (use.gesture() != ItemUseAim.Gesture.POUR || target == null || target.isEntity()
                || target.isSubWorld() || use.heldBefore() == null) return new PourDestination(List.of(), -1);
        List<Cell> cells = new ArrayList<>();
        BlockPos at = target.cell();
        remember(world, cells, at);
        for (Direction side : Direction.values()) remember(world, cells, at.relative(side));
        long stored = at.equals(use.effectCell()) ? world.storedFluid(at, use.heldBefore().itemId()) : -1;
        return new PourDestination(List.copyOf(cells), stored);
    }

    private static void remember(UseApi.ReadsWorld world, List<Cell> cells, BlockPos pos) {
        world.blockId(pos).ifPresent(block -> cells.add(new Cell(pos, block, world.fluid(pos))));
    }

    // 取同一份观察写摘要和变化，既不把管线当新放的，也不把没看到的水记入机器。
    String report(UseApi.ReadsWorld world, ResolvedTarget target, UseApi.Built.Ready use, Consumer<Change> record) {
        String bucket = use.heldBefore().itemId();
        List<String> seen = new ArrayList<>();
        for (Cell cell : cells) {
            BlockPos pos = cell.pos();
            String block = world.blockId(pos).orElse(null);
            if (block == null) continue;
            String where = block + "（" + pos.toShortString() + "）";
            if (pos.equals(target.cell()) && received(world, cell, block, bucket)) {
                seen.add(where + " 收下了流体");
                record.accept(new Change(Change.Kind.BLOCK_CHANGED, block, 1, "装入流体，位置 " + pos.toShortString()));
                continue;
            }
            if (cell.fluid() == UseApi.ReadsWorld.Fluid.SOURCE || !world.sourceOf(pos, bucket)) continue;
            boolean contained = block.equals(cell.block()) && cell.fluid() == UseApi.ReadsWorld.Fluid.NONE;
            String note;
            if (contained) {
                note = where + ("minecraft:water_bucket".equals(bucket) ? " 变成含水状态" : " 现在含有流体");
            } else {
                note = pos.equals(use.effectCell()) ? "倒在了 " + where : where + " 出现了源流体";
                if (ItemUseAim.overlapsPlayer(pos, world.feet())) note += "，正是自己站的格子";
            }
            seen.add(note);
            record.accept(new Change(contained || block.equals(cell.block()) ? Change.Kind.BLOCK_CHANGED
                    : Change.Kind.BLOCK_PLACED, block, 1, note));
        }
        String destination = seen.isEmpty() ? "流体去向未确认" : String.join("，", seen);
        return bucket + " 已倒空，" + destination + "，空桶留在手上";
    }

    // 炼药锅装满会换方块，工作盆则保留原方块，核对盆里同种流体的增量。
    private boolean received(UseApi.ReadsWorld world, Cell cell, String block, String bucket) {
        if (stored >= 0 && cell.block().equals(block)) return world.storedFluid(cell.pos(), bucket) > stored;
        if (!cell.block().equals("minecraft:cauldron")) return false;
        return switch (bucket) {
            case "minecraft:water_bucket" -> block.equals("minecraft:water_cauldron");
            case "minecraft:lava_bucket" -> block.equals("minecraft:lava_cauldron");
            case "minecraft:powder_snow_bucket" -> block.equals("minecraft:powder_snow_cauldron");
            default -> false;
        };
    }
}
