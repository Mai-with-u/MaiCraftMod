// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.neoforge.compat.create;

import net.minecraft.world.phys.AABB;
import net.minecraft.core.BlockPos;
import com.simibubi.create.content.redstone.link.controller.LinkedControllerInputPacket;
import com.simibubi.create.content.contraptions.glue.SuperGlueSelectionPacket;
import com.simibubi.create.content.contraptions.glue.SuperGlueEntity;
import com.simibubi.create.content.contraptions.bearing.BearingBlock;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import com.simibubi.create.content.redstone.link.controller.LinkedControllerItem;
import net.neoforged.neoforge.items.ItemStackHandler;
import com.simibubi.create.AllDataComponents;
import com.simibubi.create.AllRecipeTypes;
import com.simibubi.create.api.equipment.potatoCannon.PotatoCannonProjectileType;
import com.simibubi.create.content.kinetics.deployer.ItemApplicationRecipe;
import com.simibubi.create.content.processing.recipe.ProcessingOutput;
import com.simibubi.create.content.equipment.toolbox.ToolboxBlockEntity;
import com.simibubi.create.content.equipment.toolbox.ToolboxEquipPacket;
import com.simibubi.create.content.equipment.toolbox.ToolboxHandler;
import com.simibubi.create.content.equipment.toolbox.ToolboxInventory;
import com.simibubi.create.infrastructure.config.AllConfigs;
import net.minecraft.world.entity.player.Player;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.items.IItemHandler;
import com.simibubi.create.content.trains.track.TrackBlock;
import com.simibubi.create.content.trains.track.TrackBlockEntity;
import com.simibubi.create.content.trains.track.TrackPlacement;
import com.simibubi.create.content.equipment.wrench.IWrenchable;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;

import org.maiwithu.maicraft.compat.create.CreateTools;

/**
 * 读机械动力手持工具的读写实现：能不能用扳手拆看方块是不是 Create 的可调方块；
 * 砂纸配方从当前世界的配方管理器里按 Create 的砂纸打磨类型取，原料取配方唯一那一格能放的全部物品；
 * 铺轨读轨道物品记着的起点与两头轨道方块实体里的连接；工具箱读 Create 自己记着的附近工具箱，
 * 强力胶、工具箱挂格与遥控器按键均经双端派发器执行。只翻译，不判断。
 */
public final class CreateToolReads implements CreateTools {

    @Override public boolean wrenchable(BlockState state) {
        return state.getBlock() instanceof IWrenchable;
    }

    // 扳手点一面：照 Create 自己的转法算（方向机器绕被点那一面的轴转九十度，点朝向那一面切换转轴）。
    @Override public Optional<BlockState> wrenched(BlockState state, Direction face) {
        return state.getBlock() instanceof IWrenchable wrenchable
                ? Optional.of(wrenchable.getRotatedBlockState(state, face)) : Optional.empty();
    }

    @Override public List<Polishing> polishing(Level level) {
        List<Polishing> recipes = new ArrayList<>();
        for (RecipeHolder<? extends Recipe<?>> holder
                : level.getRecipeManager().getAllRecipesFor(AllRecipeTypes.SANDPAPER_POLISHING.getType())) {
            Recipe<?> recipe = holder.value();
            if (recipe.getIngredients().isEmpty()) continue;
            Ingredient ingredient = recipe.getIngredients().getFirst();
            Set<String> inputs = new LinkedHashSet<>();
            for (ItemStack option : ingredient.getItems()) {
                inputs.add(BuiltInRegistries.ITEM.getKey(option.getItem()).toString());
            }
            ItemStack result = recipe.getResultItem(level.registryAccess());
            if (inputs.isEmpty() || result.isEmpty()) continue;
            recipes.add(new Polishing(List.copyOf(inputs), BuiltInRegistries.ITEM.getKey(result.getItem()).toString(),
                    result.getCount()));
        }
        return recipes;
    }

    // 手工涂抹配方：从当前世界配方管理器读 create:item_application，第 0 格筛能放成方块的基底物品，第 1 格取手持涂抹物；
    // 主产物是方块时原地替换成 1 格该方块，不是方块时原格变空气并掉出主产物。
    @Override public List<ItemApplication> itemApplications(Level level) {
        List<ItemApplication> recipes = new ArrayList<>();
        for (RecipeHolder<? extends Recipe<?>> holder
                : level.getRecipeManager().getAllRecipesFor(AllRecipeTypes.ITEM_APPLICATION.getType())) {
            if (!(holder.value() instanceof ItemApplicationRecipe application)) continue;
            if (application.getRollableResults().isEmpty()) continue;
            Set<String> bases = new LinkedHashSet<>();
            for (ItemStack option : application.getProcessedItem().getItems()) {
                if (!option.isEmpty() && option.getItem() instanceof BlockItem) {
                    bases.add(BuiltInRegistries.ITEM.getKey(option.getItem()).toString());
                }
            }
            Set<String> held = new LinkedHashSet<>();
            for (ItemStack option : application.getRequiredHeldItem().getItems()) {
                if (!option.isEmpty()) {
                    held.add(BuiltInRegistries.ITEM.getKey(option.getItem()).toString());
                }
            }
            ProcessingOutput main = application.getRollableResults().getFirst();
            ItemStack result = main.getStack();
            if (bases.isEmpty() || held.isEmpty() || result.isEmpty()) continue;
            boolean placesBlock = result.getItem() instanceof BlockItem;
            int count = placesBlock ? 1 : Math.max(1, result.getCount());
            recipes.add(new ItemApplication(holder.id().toString(), List.copyOf(bases), List.copyOf(held),
                    application.shouldKeepHeldItem(), BuiltInRegistries.ITEM.getKey(result.getItem()).toString(),
                    count, placesBlock));
        }
        return recipes;
    }

    @Override public void glue(BlockPos from, BlockPos to) {
        glue(null, from, to);
    }

    @Override public void glue(Player player, BlockPos from, BlockPos to) {
        CreatePackets.dispatch(player, new SuperGlueSelectionPacket(from, to));
    }

    // 那一片有没有胶：附近的胶里有一块的范围正好是这一片（Create 用 span 算两角盖住的方块）。
    @Override public boolean glued(Level level, BlockPos from, BlockPos to) {
        AABB span = SuperGlueEntity.span(from, to);
        return level.getEntitiesOfClass(SuperGlueEntity.class, span.inflate(1)).stream()
                .anyMatch(glue -> glue.getBoundingBox().equals(span));
    }

    // 轴承：机械动力的轴承都继承 BearingBlock（航空学的螺旋桨轴承、陀螺仪螺旋桨轴承也是），朝向就是转子那一面。
    @Override public Optional<Direction> bearingFacing(BlockState state) {
        return state.getBlock() instanceof BearingBlock ? Optional.of(state.getValue(BlockStateProperties.FACING))
                : Optional.empty();
    }

    // 附近每一块胶的框：胶是实体，双端均按包围盒查询。
    @Override public List<AABB> glueBoxes(Level level, AABB area) {
        return level.getEntitiesOfClass(SuperGlueEntity.class, area).stream().map(SuperGlueEntity::getBoundingBox).toList();
    }

    @Override public boolean track(BlockState state) {
        return state.getBlock() instanceof TrackBlock;
    }

    // 轨道物品右键过一格轨道后，起点记在它的数据组件 TRACK_CONNECTING_FROM 里。
    @Override public Optional<BlockPos> trackStart(ItemStack held) {
        TrackPlacement.ConnectingFrom from = held.get(AllDataComponents.TRACK_CONNECTING_FROM);
        return from == null ? Optional.empty() : Optional.of(from.pos());
    }

    // 铺成的一段两头各记一份：两格轨道的方块实体都以对方的位置为键记着这一段。
    @Override public boolean trackConnected(Level level, BlockPos from, BlockPos to) {
        return level.getBlockEntity(from) instanceof TrackBlockEntity start && start.getConnections().containsKey(to)
                && level.getBlockEntity(to) instanceof TrackBlockEntity end && end.getConnections().containsKey(from);
    }

    // 够得着的工具箱：Create 自己记着每个已加载的工具箱，按范围与远近挑（最多八个）；工具箱的库存经物品能力读，
    // 一格四叠装的都是同一种东西，按装着的数件数（空着的格拿不出东西，不列）。
    @Override public List<Toolbox> toolboxes(Level level, Player player) {
        List<Toolbox> boxes = new ArrayList<>();
        for (ToolboxBlockEntity box : ToolboxHandler.getNearest(level, player, 8)) {
            IItemHandler inventory = level.getCapability(Capabilities.ItemHandler.BLOCK, box.getBlockPos(), null);
            if (inventory == null) continue;
            List<Compartment> compartments = new ArrayList<>();
            for (int index = 0; index < 8; index++) {
                ItemStack sample = ItemStack.EMPTY;
                int count = 0;
                for (int i = 0; i < ToolboxInventory.STACKS_PER_COMPARTMENT; i++) {
                    int slot = index * ToolboxInventory.STACKS_PER_COMPARTMENT + i;
                    if (slot >= inventory.getSlots()) break;
                    ItemStack stack = inventory.getStackInSlot(slot);
                    if (stack.isEmpty()) continue;
                    if (sample.isEmpty()) sample = stack;
                    count += stack.getCount();
                }
                if (count == 0) continue;
                compartments.add(new Compartment(index, BuiltInRegistries.ITEM.getKey(sample.getItem()).toString(), count,
                        sample.getMaxStackSize()));
            }
            boxes.add(new Toolbox(box.getBlockPos(), compartments));
        }
        return boxes;
    }

    @Override public int toolboxRange() {
        try {
            return AllConfigs.server().equipment.toolboxRange.get();
        } catch (RuntimeException unreadable) {
            return 10;
        }
    }

    @Override public void equipFromToolbox(BlockPos box, int compartment, int hotbarSlot) {
        equipFromToolbox(null, box, compartment, hotbarSlot);
    }

    @Override public void equipFromToolbox(Player player, BlockPos box, int compartment, int hotbarSlot) {
        CreatePackets.dispatch(player, new ToolboxEquipPacket(box, compartment, hotbarSlot));
    }

    // 弹药类型是数据包注册表、带网络编码，双端注册表里都有。
    @Override public Optional<PotatoAmmo> potatoAmmo(Player player, ItemStack ammo) {
        if (ammo.isEmpty()) return Optional.empty();
        return PotatoCannonProjectileType.getTypeForItem(player.level().registryAccess(), ammo.getItem())
                .map(reference -> {
                    PotatoCannonProjectileType type = reference.value();
                    return new PotatoAmmo(type.reloadTicks(), type.split(), type.drag(), type.velocityMultiplier(),
                            type.gravityMultiplier());
                });
    }

    @Override public void remoteButtons(List<Integer> buttons, boolean press) {
        remoteButtons(null, buttons, press);
    }

    @Override public void remoteButtons(Player player, List<Integer> buttons, boolean press) {
        CreatePackets.dispatch(player, new LinkedControllerInputPacket(buttons, press));
    }

    // 遥控器的十二个频率格：第 i 个键是第 2i、2i+1 格，和机械动力按键时算频率的同一份。
    @Override public List<List<ItemStack>> remoteFrequencies(ItemStack controller) {
        if (!(controller.getItem() instanceof LinkedControllerItem)) return List.of();
        ItemStackHandler items = LinkedControllerItem.getFrequencyItems(controller);
        List<List<ItemStack>> keys = new ArrayList<>();
        for (int key = 0; key < items.getSlots() / 2; key++) {
            keys.add(List.of(items.getStackInSlot(key * 2).copy(), items.getStackInSlot(key * 2 + 1).copy()));
        }
        return keys;
    }

    @Override public int linkRange() {
        try {
            return AllConfigs.server().logistics.linkRange.get();
        } catch (RuntimeException unreadable) {
            return 256;
        }
    }
}
