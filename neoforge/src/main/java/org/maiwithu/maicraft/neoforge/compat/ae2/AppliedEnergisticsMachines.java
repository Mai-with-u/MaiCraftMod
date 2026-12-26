// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.neoforge.compat.ae2;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import appeng.api.implementations.blockentities.ICrankable;
import appeng.api.implementations.items.IAEItemPowerStorage;
import appeng.api.orientation.BlockOrientation;
import appeng.api.orientation.RelativeSide;
import appeng.api.parts.IPart;
import appeng.api.parts.IPartHost;
import appeng.api.storage.cells.CellState;
import appeng.api.util.AEColor;
import appeng.block.crafting.PatternProviderBlock;
import appeng.block.misc.ChargerBlock;
import appeng.block.misc.CrankBlock;
import appeng.block.misc.GrowthAcceleratorBlock;
import appeng.block.misc.InscriberBlock;
import appeng.blockentity.crafting.MolecularAssemblerBlockEntity;
import appeng.blockentity.misc.ChargerBlockEntity;
import appeng.blockentity.misc.ChargerRecipes;
import appeng.blockentity.misc.CrankBlockEntity;
import appeng.blockentity.misc.GrowthAcceleratorBlockEntity;
import appeng.blockentity.misc.VibrationChamberBlockEntity;
import appeng.blockentity.storage.MEChestBlockEntity;
import appeng.blockentity.storage.SkyStoneTankBlockEntity;
import appeng.items.tools.powered.WirelessCraftingTerminalItem;
import appeng.parts.BusCollisionHelper;
import appeng.parts.reporting.CraftingTerminalPart;
import appeng.recipes.handlers.ChargerRecipe;
import appeng.util.InteractionUtil;
import appeng.util.Platform;
import net.minecraft.world.level.Level;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.fluids.IFluidTank;

import org.maiwithu.maicraft.compat.ExternalKeyWrappers;
import org.maiwithu.maicraft.compat.ae2.machine.Ae2MachineReads;

/**
 * AE2 工作方块与自动合成闭环的 NeoForge 读写实现：
 * 直接调用 AE2 公开接口与公开方块实体字段读取世界状态、部件包围盒、充能配方、带电物品电量与合成终端位置；
 * 菜单读数与专有网络发包委托给同包 {@link AppliedEnergisticsMachinesMenus}，全程零反射。
 */
public final class AppliedEnergisticsMachines implements Ae2MachineReads {

    private final AppliedEnergisticsMachinesMenus menus;

    /** 兼容未注入外部扩展键表的旧构造。 */
    public AppliedEnergisticsMachines() {
        this(ExternalKeyWrappers.NONE);
    }

    public AppliedEnergisticsMachines(ExternalKeyWrappers externalKeys) {
        this.menus = new AppliedEnergisticsMachinesMenus(Objects.requireNonNull(externalKeys, "externalKeys"));
    }

    @Override public Optional<ChargerView> chargerAt(Level level, BlockPos at) {
        if (level == null || !level.isLoaded(at)) return Optional.empty();
        if (!(level.getBlockEntity(at) instanceof ChargerBlockEntity charger)) return Optional.empty();
        ItemStack slot = charger.getInternalInventory().getStackInSlot(0);
        if (slot.isEmpty()) {
            return Optional.of(new ChargerView(charger.getFront(), charger.isWorking(), "", 0, false, 0, 0));
        }
        String itemId = BuiltInRegistries.ITEM.getKey(slot.getItem()).toString();
        boolean chargeable = Platform.isChargeable(slot) && slot.getItem() instanceof IAEItemPowerStorage;
        double energy = 0;
        double maxEnergy = 0;
        if (chargeable) {
            IAEItemPowerStorage storage = (IAEItemPowerStorage) slot.getItem();
            energy = storage.getAECurrentPower(slot);
            maxEnergy = storage.getAEMaxPower(slot);
        }
        return Optional.of(new ChargerView(charger.getFront(), charger.isWorking(), itemId, slot.getCount(),
                chargeable, energy, maxEnergy));
    }

    // 充能器槽直取的服务端权威实现：与原版空手右键弹出同一写法（把槽 0 直接置空，不走槽的提取过滤），
    // 槽内是什么就取什么，不分充能与已充能；收出后当场放进角色背包，背包放不下时照 AE2 界面取样板的做法
    // 把没塞进去的部分原样放回槽里并按没收成算。内部库存的变更回调会把变化同步回客户端；
    // 客户端世界的方块实体只是本地同步副本，写了也进不了服务端存档，所以客户端一侧给空不写。
    @Override public Optional<ItemStack> takeChargerItem(Level level, BlockPos at, String itemId, Player player) {
        if (level == null || level.isClientSide() || !level.isLoaded(at) || itemId == null || itemId.isBlank()
                || player == null) {
            return Optional.empty();
        }
        if (!(level.getBlockEntity(at) instanceof ChargerBlockEntity charger)) return Optional.empty();
        ItemStack slot = charger.getInternalInventory().getStackInSlot(0);
        if (slot.isEmpty() || !BuiltInRegistries.ITEM.getKey(slot.getItem()).toString().equals(itemId)) {
            return Optional.empty();
        }
        ItemStack receipt = slot.copy();
        ItemStack working = slot.copy();
        if (!player.getInventory().add(working) && !working.isEmpty()) {
            charger.getInternalInventory().setItemDirect(0, working);
            return Optional.empty();
        }
        charger.getInternalInventory().setItemDirect(0, ItemStack.EMPTY);
        return Optional.of(receipt);
    }

    // 读取木质曲柄客户端同步视角：除 ICrankable.canTurn() 外，若附着充能器内工具已满电也立刻报告不可摇，防止空摇销毁。
    @Override public Optional<CrankView> crankAt(Level level, BlockPos at) {
        if (level == null || !level.isLoaded(at)) return Optional.empty();
        BlockState state = level.getBlockState(at);
        if (!(state.getBlock() instanceof CrankBlock crankBlock)) return Optional.empty();
        if (!(level.getBlockEntity(at) instanceof CrankBlockEntity crank)) return Optional.empty();
        Direction facing = crankBlock.getOrientationStrategy().getFacing(state);
        BlockPos attachedTo = at.relative(facing.getOpposite());
        ICrankable crankable = crankBlock.getCrankable(state, level, at);
        boolean canTurn = crankable != null && crankable.canTurn();
        if (canTurn && level.getBlockEntity(attachedTo) instanceof ChargerBlockEntity charger) {
            ItemStack inside = charger.getInternalInventory().getStackInSlot(0);
            if (!inside.isEmpty() && inside.getItem() instanceof IAEItemPowerStorage storage
                    && storage.getAECurrentPower(inside) + 0.01 >= storage.getAEMaxPower(inside)) {
                canTurn = false;
            }
        }
        return Optional.of(new CrankView(facing, attachedTo, crank.getVisibleRotation(), canTurn));
    }

    @Override public Optional<ChargerRecipeView> chargerRecipeForOutput(Level level, String outputItemId) {
        if (level == null || outputItemId == null || outputItemId.isBlank()) return Optional.empty();
        for (RecipeHolder<ChargerRecipe> holder : ChargerRecipes.getRecipes(level)) {
            ChargerRecipe recipe = holder.value();
            ItemStack result = recipe.getResultItem();
            if (result.isEmpty()) continue;
            String outId = BuiltInRegistries.ITEM.getKey(result.getItem()).toString();
            if (!outputItemId.equals(outId)) continue;
            ItemStack[] inputs = recipe.getIngredient().getItems();
            if (inputs.length == 0 || inputs[0].isEmpty()) continue;
            String inId = BuiltInRegistries.ITEM.getKey(inputs[0].getItem()).toString();
            return Optional.of(new ChargerRecipeView(inId, outId));
        }
        return Optional.empty();
    }

    @Override public Optional<ItemPowerView> itemPower(ItemStack stack) {
        if (stack == null || stack.isEmpty() || !(stack.getItem() instanceof IAEItemPowerStorage storage)) {
            return Optional.empty();
        }
        return Optional.of(new ItemPowerView(storage.getAECurrentPower(stack), storage.getAEMaxPower(stack)));
    }

    @Override public Optional<VibrationView> vibrationAt(Level level, BlockPos at) {
        if (level == null || !level.isLoaded(at)) return Optional.empty();
        if (!(level.getBlockEntity(at) instanceof VibrationChamberBlockEntity vibration)) return Optional.empty();
        return Optional.of(new VibrationView(vibration.isOn));
    }

    @Override public Optional<MeChestView> meChestAt(Level level, BlockPos at) {
        if (level == null || !level.isLoaded(at)) return Optional.empty();
        if (!(level.getBlockEntity(at) instanceof MEChestBlockEntity chest)) return Optional.empty();
        Item cellItem = chest.getCellItem(0);
        String cellId = cellItem == null || cellItem == Items.AIR
                ? "" : BuiltInRegistries.ITEM.getKey(cellItem).toString();
        CellState status = chest.getCellStatus(0);
        String statusName = status == null ? "absent" : status.name().toLowerCase(Locale.ROOT);
        AEColor color = chest.getColor();
        String colorName = color == null ? "transparent" : color.name().toLowerCase(Locale.ROOT);
        return Optional.of(new MeChestView(chest.isPowered(), cellId, statusName, colorName, chest.getTop()));
    }

    @Override public Optional<TankView> skyStoneTankAt(Level level, BlockPos at) {
        if (level == null || !level.isLoaded(at)) return Optional.empty();
        if (!(level.getBlockEntity(at) instanceof SkyStoneTankBlockEntity tankEntity)) return Optional.empty();
        IFluidTank tank = tankEntity.getTank();
        FluidStack fluid = tank.getFluid();
        String fluidId = fluid.isEmpty() ? "" : BuiltInRegistries.FLUID.getKey(fluid.getFluid()).toString();
        return Optional.of(new TankView(fluidId, fluid.getAmount(), tank.getCapacity()));
    }

    @Override public Optional<GrowthView> growthAcceleratorAt(Level level, BlockPos at) {
        if (level == null || !level.isLoaded(at)) return Optional.empty();
        if (!(level.getBlockEntity(at) instanceof GrowthAcceleratorBlockEntity growth)) return Optional.empty();
        BlockOrientation orientation = growth.getOrientation();
        Direction front = orientation.getSide(RelativeSide.FRONT);
        Direction back = orientation.getSide(RelativeSide.BACK);
        return Optional.of(new GrowthView(growth.isPowered(), front, back));
    }

    @Override public Optional<AssemblerView> molecularAssemblerAt(Level level, BlockPos at) {
        if (level == null || !level.isLoaded(at)) return Optional.empty();
        if (!(level.getBlockEntity(at) instanceof MolecularAssemblerBlockEntity assembler)) return Optional.empty();
        return Optional.of(new AssemblerView(assembler.isPowered()));
    }

    @Override public Optional<String> patternProviderPushDirection(Level level, BlockPos at) {
        if (level == null || !level.isLoaded(at)) return Optional.empty();
        BlockState state = level.getBlockState(at);
        if (!(state.getBlock() instanceof PatternProviderBlock)) return Optional.empty();
        return Optional.of(state.getValue(PatternProviderBlock.PUSH_DIRECTION).getSerializedName());
    }

    // 算出线缆格某面部件在世界坐标中的精确包围盒，供打开部件界面时瞄准部件盒而不是线缆芯。
    @Override public Optional<AABB> partBox(Level level, BlockPos hostPos, Direction side) {
        if (level == null || hostPos == null || side == null || !level.isLoaded(hostPos)) return Optional.empty();
        if (!(level.getBlockEntity(hostPos) instanceof IPartHost host)) return Optional.empty();
        IPart part = host.getPart(side);
        if (part == null) return Optional.empty();
        List<AABB> boxes = new ArrayList<>();
        part.getBoxes(new BusCollisionHelper(boxes, side, true));
        if (boxes.isEmpty()) return Optional.empty();
        AABB merged = boxes.getFirst();
        for (AABB box : boxes) merged = merged.minmax(box);
        return Optional.of(merged.move(hostPos));
    }

    // 全仓支持 ICrankable 的三类主机：充能器非正面 5 面、压印器非正面 5 面、水晶催生器前后 2 面。
    @Override public Set<Direction> crankAttachableFaces(BlockState hostState, Level level, BlockPos hostPos) {
        if (hostState == null) return Set.of();
        Block block = hostState.getBlock();
        if (block instanceof ChargerBlock charger) {
            Direction front = charger.getOrientation(hostState).getSide(RelativeSide.FRONT);
            return EnumSet.complementOf(EnumSet.of(front));
        }
        if (block instanceof InscriberBlock inscriber) {
            Direction front = inscriber.getOrientation(hostState).getSide(RelativeSide.FRONT);
            return EnumSet.complementOf(EnumSet.of(front));
        }
        if (block instanceof GrowthAcceleratorBlock growth) {
            BlockOrientation orientation = growth.getOrientation(hostState);
            return EnumSet.of(orientation.getSide(RelativeSide.FRONT), orientation.getSide(RelativeSide.BACK));
        }
        return Set.of();
    }

    @Override public Optional<Direction> crankFacing(BlockState crankState) {
        if (crankState == null || !(crankState.getBlock() instanceof CrankBlock crank)) return Optional.empty();
        return Optional.of(crank.getOrientationStrategy().getFacing(crankState));
    }

    @Override public boolean isWrenchRotateTool(ItemStack stack) {
        return stack != null && !stack.isEmpty() && InteractionUtil.canWrenchRotate(stack);
    }

    @Override public List<CraftingTerminalSpot> craftingTerminalsNear(Level level, BlockPos center, int radius) {
        if (level == null || center == null || radius < 0) return List.of();
        List<CraftingTerminalSpot> found = new ArrayList<>();
        int minX = center.getX() - radius;
        int maxX = center.getX() + radius;
        int minY = center.getY() - radius;
        int maxY = center.getY() + radius;
        int minZ = center.getZ() - radius;
        int maxZ = center.getZ() + radius;
        for (int cx = minX >> 4; cx <= maxX >> 4; cx++) {
            for (int cz = minZ >> 4; cz <= maxZ >> 4; cz++) {
                LevelChunk chunk = level.getChunkSource().getChunkNow(cx, cz);
                if (chunk == null) continue;
                collectCraftingTerminals(chunk, minX, maxX, minY, maxY, minZ, maxZ, found);
            }
        }
        return List.copyOf(found);
    }

    private static void collectCraftingTerminals(LevelChunk chunk, int minX, int maxX, int minY, int maxY,
            int minZ, int maxZ, List<CraftingTerminalSpot> found) {
        for (Map.Entry<BlockPos, BlockEntity> entry : chunk.getBlockEntities().entrySet()) {
            BlockPos at = entry.getKey();
            if (at.getX() < minX || at.getX() > maxX || at.getY() < minY || at.getY() > maxY
                    || at.getZ() < minZ || at.getZ() > maxZ) continue;
            if (!(entry.getValue() instanceof IPartHost host)) continue;
            for (Direction side : Direction.values()) {
                IPart part = host.getPart(side);
                if (!(part instanceof CraftingTerminalPart terminal)) continue;
                List<AABB> boxes = new ArrayList<>();
                terminal.getBoxes(new BusCollisionHelper(boxes, side, true));
                if (boxes.isEmpty()) continue;
                AABB merged = boxes.getFirst();
                for (AABB box : boxes) merged = merged.minmax(box);
                String partId = BuiltInRegistries.ITEM.getKey(terminal.getPartItem().asItem()).toString();
                found.add(new CraftingTerminalSpot(at.immutable(), side, merged.move(at), partId));
            }
        }
    }

    @Override public Optional<String> carriedLinkedWirelessCraftingTerminal(Player player) {
        if (player == null) return Optional.empty();
        Inventory inv = player.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack stack = inv.getItem(i);
            if (!stack.isEmpty() && stack.getItem() instanceof WirelessCraftingTerminalItem wireless
                    && wireless.getLinkedPosition(stack) != null) {
                return Optional.of(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
            }
        }
        return Optional.empty();
    }

    @Override public Optional<VibrationMenuView> openVibrationMenu() { return menus.openVibrationMenu(null); }
    @Override public Optional<VibrationMenuView> openVibrationMenu(Player player) { return menus.openVibrationMenu(player); }
    @Override public Optional<CondenserMenuView> openCondenserMenu() { return menus.openCondenserMenu(null); }
    @Override public Optional<CondenserMenuView> openCondenserMenu(Player player) { return menus.openCondenserMenu(player); }
    @Override public Optional<PatternProviderMenuView> openPatternProviderMenu() { return menus.openPatternProviderMenu(null); }
    @Override public Optional<PatternProviderMenuView> openPatternProviderMenu(Player player) { return menus.openPatternProviderMenu(player); }
    @Override public Optional<Integer> openPriorityMenu() { return menus.openPriorityMenu(null); }
    @Override public Optional<Integer> openPriorityMenu(Player player) { return menus.openPriorityMenu(player); }
    @Override public boolean sendSetPriority(int priority) { return menus.sendSetPriority(null, priority); }
    @Override public boolean sendSetPriority(Player player, int priority) { return menus.sendSetPriority(player, priority); }
    @Override public Optional<AssemblerMenuView> openMolecularAssemblerMenu() { return menus.openMolecularAssemblerMenu(null); }
    @Override public Optional<AssemblerMenuView> openMolecularAssemblerMenu(Player player) { return menus.openMolecularAssemblerMenu(player); }
    @Override public Optional<InscriberMenuView> openInscriberMenu() { return menus.openInscriberMenu(null); }
    @Override public Optional<InscriberMenuView> openInscriberMenu(Player player) { return menus.openInscriberMenu(player); }
    @Override public Optional<CraftingCpuMenuView> openCraftingCpuMenu() { return menus.openCraftingCpuMenu(null); }
    @Override public Optional<CraftingCpuMenuView> openCraftingCpuMenu(Player player) { return menus.openCraftingCpuMenu(player); }
    @Override public boolean sendCpuCancel() { return menus.sendCpuCancel(null); }
    @Override public boolean sendCpuCancel(Player player) { return menus.sendCpuCancel(player); }
    @Override public boolean sendCpuTogglePause() { return menus.sendCpuTogglePause(null); }
    @Override public boolean sendCpuTogglePause(Player player) { return menus.sendCpuTogglePause(player); }
    @Override public boolean sendCpuSelect(int serial) { return menus.sendCpuSelect(null, serial); }
    @Override public boolean sendCpuSelect(Player player, int serial) { return menus.sendCpuSelect(player, serial); }
    @Override public Optional<PatternEncodingMenuView> openPatternEncodingMenu() { return menus.openPatternEncodingMenu(null); }
    @Override public Optional<PatternEncodingMenuView> openPatternEncodingMenu(Player player) { return menus.openPatternEncodingMenu(player); }
    @Override public boolean sendEncodeMode(String mode) { return menus.sendEncodeMode(null, mode); }
    @Override public boolean sendEncodeMode(Player player, String mode) { return menus.sendEncodeMode(player, mode); }
    @Override public boolean sendEncodeSubstitute(boolean substitute) { return menus.sendEncodeSubstitute(null, substitute); }
    @Override public boolean sendEncodeSubstitute(Player player, boolean substitute) { return menus.sendEncodeSubstitute(player, substitute); }
    @Override public boolean sendEncodeSubstituteFluids(boolean substituteFluids) { return menus.sendEncodeSubstituteFluids(null, substituteFluids); }
    @Override public boolean sendEncodeSubstituteFluids(Player player, boolean substituteFluids) { return menus.sendEncodeSubstituteFluids(player, substituteFluids); }
    @Override public boolean sendEncodeStonecuttingRecipe(String recipeId) { return menus.sendEncodeStonecuttingRecipe(null, recipeId); }
    @Override public boolean sendEncodeStonecuttingRecipe(Player player, String recipeId) { return menus.sendEncodeStonecuttingRecipe(player, recipeId); }
    @Override public boolean sendEncodeClear() { return menus.sendEncodeClear(null); }
    @Override public boolean sendEncodeClear(Player player) { return menus.sendEncodeClear(player); }
    @Override public boolean sendEncodeCommit() { return menus.sendEncodeCommit(null); }
    @Override public boolean sendEncodeCommit(Player player) { return menus.sendEncodeCommit(player); }
    @Override public ItemStack wrapGenericStack(String kind, String id, long amount) { return menus.wrapGenericStack(kind, id, amount); }
    @Override public Optional<PatternAccessMenuView> openPatternAccessMenu() { return menus.openPatternAccessMenu(null); }
    @Override public Optional<PatternAccessMenuView> openPatternAccessMenu(Player player) { return menus.openPatternAccessMenu(player); }
    @Override public boolean sendQuickMovePattern(int containerId, int playerSlotIndex, List<Long> allowedServerIds) {
        return menus.sendQuickMovePattern(null, containerId, playerSlotIndex, allowedServerIds);
    }
    @Override public boolean sendQuickMovePattern(Player player, int containerId, int playerSlotIndex, List<Long> allowedServerIds) {
        return menus.sendQuickMovePattern(player, containerId, playerSlotIndex, allowedServerIds);
    }
    @Override public Optional<CraftingTermMenuView> openCraftingTermMenu() { return menus.openCraftingTermMenu(null); }
    @Override public Optional<CraftingTermMenuView> openCraftingTermMenu(Player player) { return menus.openCraftingTermMenu(player); }
    @Override public boolean sendFillCraftingGrid(String recipeId, List<ItemStack> templates9) {
        return menus.sendFillCraftingGrid(null, recipeId, templates9);
    }
    @Override public boolean sendFillCraftingGrid(Player player, String recipeId, List<ItemStack> templates9) {
        return menus.sendFillCraftingGrid(player, recipeId, templates9);
    }
    @Override public boolean sendCraftResult(int outputSlotIndex, boolean shift) {
        return menus.sendCraftResult(null, outputSlotIndex, shift);
    }
    @Override public boolean sendCraftResult(Player player, int outputSlotIndex, boolean shift) {
        return menus.sendCraftResult(player, outputSlotIndex, shift);
    }
    @Override public boolean sendClearCraftingGrid(boolean toPlayerInventory) {
        return menus.sendClearCraftingGrid(null, toPlayerInventory);
    }
    @Override public boolean sendClearCraftingGrid(Player player, boolean toPlayerInventory) {
        return menus.sendClearCraftingGrid(player, toPlayerInventory);
    }
}
