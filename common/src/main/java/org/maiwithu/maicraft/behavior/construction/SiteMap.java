// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.construction;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.maiwithu.maicraft.behavior.construction.ConstructionApi.ReadsSite;
import org.maiwithu.maicraft.behavior.permission.StructureProtection;

/** 选址地图。地面和计划分开保存，叠加时还能看见蓝图下面的原物。每行从西向东。 */
public record SiteMap(String dimension, String layer, int x, int y, int z, String player,
                      List<String> rows, List<String> heights, List<String> overlay,
                      Map<String, String> nearby, String legend) {
    private static final String LEGEND = "北朝上，左上角为 x,z，每格一米。?未知 .地面 #障碍 B建筑 M机器 F设施 D门 S楼梯 ~流体 ^树 v脚下悬空；+拟建 -清空 !冲突。高度为地面相对 y-1 的格数，?未知。";

    /** 只查已加载列。看不见的楼层留空，已登记设施按档案标出，不从遮挡后面取方块名。 */
    public static SiteMap draw(ReadsSite world, BlockPos center, int radius, boolean surface,
                               Blueprint blueprint, Set<BlockPos> conflicts) {
        int x = center.getX() - radius;
        int z = center.getZ() - radius;
        List<String> rows = new ArrayList<>();
        List<String> heights = new ArrayList<>();
        List<String> overlay = new ArrayList<>();
        Map<String, String> nearby = new LinkedHashMap<>();
        Set<BlockPos> planned = new HashSet<>();
        Set<BlockPos> cleared = new HashSet<>();
        Set<BlockPos> marked = new HashSet<>();
        if (blueprint != null) {
            for (PlannedCell cell : blueprint.cells()) {
                (cell.state().isAir() ? cleared : planned).add(cell.pos().atY(center.getY()));
            }
        }
        for (BlockPos pos : conflicts) marked.add(pos.atY(center.getY()));
        for (int dz = 0; dz <= radius * 2; dz++) {
            StringBuilder row = new StringBuilder();
            StringBuilder height = new StringBuilder();
            StringBuilder cover = new StringBuilder();
            for (int dx = 0; dx <= radius * 2; dx++) {
                BlockPos point = new BlockPos(x + dx, center.getY(), z + dz);
                BlockPos ground = surface && world.loaded(point) ? point.atY(world.surface(point)) : point.below();
                BlockPos feet = ground.above();
                char symbol = '?';
                boolean mapped = world.loaded(ground) && world.loaded(feet);
                boolean seen = mapped && !world.state(ground).isAir() && world.visible(ground);
                if (dx > 0) height.append(' ');
                height.append(seen ? Integer.toString(feet.getY() - center.getY()) : "?");
                if (mapped) {
                    // 楼层图优先看脚和头的障碍；地表图只看露天的最上面一格。
                    if (!surface && world.state(ground).isAir() && world.visible(ground)) symbol = 'v';
                    for (BlockPos pos : surface ? List.of(ground) : List.of(feet, feet.above(), ground)) {
                        if (!world.loaded(pos)) continue;
                        StructureProtection owner = world.structure(pos);
                        if (owner.protects()) {
                            nearby.putIfAbsent(owner.describe(), pos.toShortString());
                            symbol = owner.route() == StructureProtection.Route.MACHINE ? 'M' : 'B';
                        }
                        BlockState state = world.state(pos);
                        if (state.isAir() || !(pos.equals(ground) ? seen : world.visible(pos))) {
                            if (owner.protects()) break;
                            continue;
                        }
                        if (SiteAccess.entrance(state)) symbol = 'D';
                        else if (state.getBlock() instanceof StairBlock) symbol = 'S';
                        else if (!owner.protects()) {
                            if (state.hasBlockEntity()) symbol = 'F';
                            else if (!state.getFluidState().isEmpty()) symbol = '~';
                            else if (state.is(BlockTags.LEAVES)) symbol = '^';
                            else symbol = pos.equals(ground) || SiteAccess.passable(state) ? '.' : '#';
                        }
                        if ("FDS".indexOf(symbol) >= 0) {
                            String type = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
                            nearby.merge(type, pos.toShortString(), (before, next) -> before + " / " + next);
                        }
                        break;
                    }
                }
                row.append(symbol);
                cover.append(marked.contains(point) ? '!' : planned.contains(point) ? '+' : cleared.contains(point) ? '-' : '.');
            }
            rows.add(row.toString());
            heights.add(height.toString());
            if (blueprint != null) overlay.add(cover.toString());
        }
        return new SiteMap(world.dimension(), surface ? "地表" : "楼层", x, center.getY(), z,
                world.feet() == null ? null : world.feet().toShortString(), rows, heights, overlay, nearby, LEGEND);
    }
}
