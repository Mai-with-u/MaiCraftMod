// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.farmersdelight;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.AABB;

import org.maiwithu.maicraft.ability.machine.spi.MachineState;
import org.maiwithu.maicraft.behavior.perception.spi.ModSight;
import org.maiwithu.maicraft.behavior.perception.spi.ModThing;
import org.maiwithu.maicraft.behavior.perception.spi.ModVisibility;
import org.maiwithu.maicraft.compat.BlockIds;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;

/**
 * 农夫乐事的方块在观察里的样子：灶台、煎锅、切割板按格子领 b#，木篮与竹篮也是；
 * 篮子只给编号不给字段，里面的东西点开箱子界面读。灶台给点没点着与顶面六格的食物，
 * 煎锅给下没下热源、锅里的料与展示煎锅的火焰附加等级，切割板给板上的食材或雕刻的工具。
 * 方块实体把内容随方块更新包同步过来，这些读数客户端直接算得出来。
 */
final class FarmersDelightSight implements ModSight {

    private final FarmersDelightCompat compat;
    /** 四类方块的对象集合：扫描时按方块对象认，注册表里没有的 ID 不算数。 */
    private final Map<Category, Set<Block>> blocksByCategory;

    FarmersDelightSight(FarmersDelightCompat compat) {
        this.compat = Objects.requireNonNull(compat, "compat");
        this.blocksByCategory = Map.of(
                Category.STOVE, BlockIds.blocksOf(List.of("farmersdelight:stove")),
                Category.SKILLET, BlockIds.blocksOf(List.of("farmersdelight:skillet")),
                Category.CUTTING_BOARD, BlockIds.blocksOf(List.of("farmersdelight:cutting_board")),
                Category.BASKET, BlockIds.blocksOf(List.of("farmersdelight:wooden_basket",
                        "farmersdelight:bamboo_basket")));
    }

    @Override public void sight(Level level, Player viewer, AABB region, ModVisibility visibility,
            Consumer<ModThing> sink) {
        if (level == null) return;
        String dimension = level.dimension().location().toString();
        // 区域按区块找方块实体：一格一格扫几十万格太重，区块里方块实体的名单本来就是现成的。
        int minXChunk = (int) Math.floor(region.minX) >> 4;
        int maxXChunk = (int) Math.floor(region.maxX) >> 4;
        int minZChunk = (int) Math.floor(region.minZ) >> 4;
        int maxZChunk = (int) Math.floor(region.maxZ) >> 4;
        for (int cx = minXChunk; cx <= maxXChunk; cx++) {
            for (int cz = minZChunk; cz <= maxZChunk; cz++) {
                if (!level.hasChunk(cx, cz)) continue;
                for (Map.Entry<BlockPos, BlockEntity> entry : level.getChunk(cx, cz).getBlockEntities().entrySet()) {
                    BlockPos at = entry.getKey();
                    if (!region.contains(at.getX() + 0.5, at.getY() + 0.5, at.getZ() + 0.5)) continue;
                    Category category = categoryOf(entry.getValue().getBlockState());
                    if (category == null) continue;
                    // 方块格照常过世界可见尺：隔墙的炊具不报进场景。
                    if (viewer != null && !visibility.block(viewer, at)) continue;
                    sink.accept(new ModThing(category.word, ModThing.Identity.BLOCK, "",
                            new WorldPosition(at.getX(), at.getY(), at.getZ(), dimension),
                            summary(category, level, at, entry.getValue().getBlockState()), null));
                }
            }
        }
    }

    private enum Category {
        STOVE("stove"),
        SKILLET("skillet"),
        CUTTING_BOARD("cutting_board"),
        BASKET("basket");

        private final String word;

        Category(String word) {
            this.word = word;
        }
    }

    /** 这一格是四类里的哪一类；都不是给空。 */
    private Category categoryOf(BlockState state) {
        for (Map.Entry<Category, Set<Block>> kind : blocksByCategory.entrySet()) {
            if (kind.getValue().contains(state.getBlock())) return kind.getKey();
        }
        return null;
    }

    // 场景里列的：篮子什么都不给；切割板板上放着雕刻的工具时给工具 ID，否则给食材；空着的字段省略。
    private JsonObject summary(Category category, Level level, BlockPos at, BlockState state) {
        return switch (category) {
            case BASKET -> new JsonObject();
            case STOVE -> stove(compat, level, at, state);
            case SKILLET -> skillet(compat, level, at);
            case CUTTING_BOARD -> cuttingBoard(compat, level, at);
        };
    }

    // 灶台：点没点着（方块属性 LIT）、顶面六格的食物列表。
    static JsonObject stove(FarmersDelightCompat compat, Level level, BlockPos at, BlockState state) {
        JsonObject summary = new JsonObject();
        boolean lit = state.hasProperty(BlockStateProperties.LIT) && state.getValue(BlockStateProperties.LIT);
        summary.addProperty("lit", lit);
        List<MachineState.Shown> food = compat.stoveTop(level, at).orElse(List.of());
        if (!food.isEmpty()) summary.add("food", items(food));
        return summary;
    }

    // 煎锅：下方有没有热源、锅里的食材；展示的煎锅带火焰附加时给等级，没带不给。
    static JsonObject skillet(FarmersDelightCompat compat, Level level, BlockPos at) {
        JsonObject summary = new JsonObject();
        compat.potHeated(level, at).ifPresent(heated -> summary.addProperty("heated", heated));
        List<MachineState.Shown> food = compat.skilletContents(level, at).orElse(List.of());
        if (!food.isEmpty()) summary.add("food", items(food));
        int fireAspect = compat.skilletFireAspect(level, at).orElse(0);
        if (fireAspect > 0) summary.addProperty("fire_aspect", fireAspect);
        return summary;
    }

    // 切割板：板上放着雕刻的工具时给 carved（工具 ID），放的是食材时给 food。
    static JsonObject cuttingBoard(FarmersDelightCompat compat, Level level, BlockPos at) {
        JsonObject summary = new JsonObject();
        List<MachineState.Shown> stored = compat.cuttingBoardContents(level, at).orElse(List.of());
        if (stored.isEmpty()) return summary;
        boolean carved = compat.cuttingBoardCarved(level, at).orElse(false);
        if (carved) {
            summary.addProperty("carved", stored.get(0).itemId());
        } else {
            summary.add("food", items(stored));
        }
        return summary;
    }

    private static JsonArray items(List<MachineState.Shown> shown) {
        JsonArray items = new JsonArray();
        for (MachineState.Shown stack : shown) {
            items.add(stack.count() == 1 ? stack.itemId()
                    : stack.itemId() + "×" + stack.count());
        }
        return items;
    }
}
