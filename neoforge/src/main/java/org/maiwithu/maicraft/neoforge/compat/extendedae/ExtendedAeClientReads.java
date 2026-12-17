// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.neoforge.compat.extendedae;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import appeng.api.implementations.IPowerChannelState;
import appeng.api.implementations.items.IAEItemPowerStorage;
import appeng.api.inventories.InternalInventory;
import appeng.api.orientation.BlockOrientation;
import appeng.api.orientation.RelativeSide;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.KeyCounter;
import appeng.api.storage.cells.CellState;
import appeng.api.upgrades.IUpgradeInventory;
import appeng.blockentity.misc.ChargerRecipes;
import appeng.blockentity.storage.DriveBlockEntity;
import appeng.recipes.handlers.ChargerRecipe;
import appeng.util.Platform;
import com.glodblock.github.extendedae.api.CanerMode;
import com.glodblock.github.extendedae.api.VoidMode;
import com.glodblock.github.extendedae.common.EAESingletons;
import com.glodblock.github.extendedae.common.blocks.BlockCircuitCutter;
import com.glodblock.github.extendedae.common.blocks.BlockCrystalAssembler;
import com.glodblock.github.extendedae.common.inventory.InfinityCellInventory;
import com.glodblock.github.extendedae.common.inventory.VoidCellInventory;
import com.glodblock.github.extendedae.common.items.ItemInfinityCell;
import com.glodblock.github.extendedae.common.items.ItemVoidCell;
import com.glodblock.github.extendedae.common.tileentities.TileCaner;
import com.glodblock.github.extendedae.common.tileentities.TileCircuitCutter;
import com.glodblock.github.extendedae.common.tileentities.TileCrystalAssembler;
import com.glodblock.github.extendedae.common.tileentities.TileCrystalFixer;
import com.glodblock.github.extendedae.common.tileentities.TileExCharger;
import com.glodblock.github.extendedae.common.tileentities.TileExDrive;
import com.glodblock.github.extendedae.common.tileentities.TileExInscriber;
import com.glodblock.github.extendedae.common.tileentities.TileExMolecularAssembler;
import com.glodblock.github.extendedae.common.tileentities.matrix.TileAssemblerMatrixBase;
import it.unimi.dsi.fastutil.objects.Object2LongMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.Property;

import org.maiwithu.maicraft.ability.machine.spi.MachineState;
import org.maiwithu.maicraft.compat.extendedae.ExtendedAeReads;

/**
 * ExtendedAE 客户端世界与方块实体读写实现（NeoForge {@code compileOnly} 零反射实现）：
 * 直接调用 ExtendedAE 与 AE2 公开方块实体接口读取水晶组装器、电路切片器、扩展压印器、
 * 扩展充能器、水晶修复器、扩展驱动器、扩展分子组装室、装罐机与组装矩阵的客户端同步状态；
 * 菜单读数与网络包发送委托给同包 {@link ExtendedAeMenuActions}。
 */
public final class ExtendedAeClientReads implements ExtendedAeReads {

    private final ExtendedAeMenuActions menuActions = new ExtendedAeMenuActions();

    @Override public Optional<CrystalAssemblerView> crystalAssemblerAt(Level level, BlockPos at) {
        if (level == null || !level.isLoaded(at)) return Optional.empty();
        if (!(level.getBlockEntity(at) instanceof TileCrystalAssembler tile)) return Optional.empty();
        BlockState state = level.getBlockState(at);
        boolean working = tile.isWorking()
                || (state.hasProperty(BlockCrystalAssembler.WORKING) && state.getValue(BlockCrystalAssembler.WORKING));
        boolean powered = readPowered(tile, state);
        boolean active = readActive(tile, powered);
        Direction top = tile.getOrientation().getSide(RelativeSide.TOP);
        return Optional.of(new CrystalAssemblerView(working, powered, active, top));
    }

    @Override public Optional<CircuitCutterView> circuitCutterAt(Level level, BlockPos at) {
        if (level == null || !level.isLoaded(at)) return Optional.empty();
        if (!(level.getBlockEntity(at) instanceof TileCircuitCutter tile)) return Optional.empty();
        BlockState state = level.getBlockState(at);
        boolean working = tile.isWorking()
                || (state.hasProperty(BlockCircuitCutter.WORKING) && state.getValue(BlockCircuitCutter.WORKING));
        boolean powered = readPowered(tile, state);
        boolean active = readActive(tile, powered);
        BlockOrientation orientation = tile.getOrientation();
        ItemStack input = tile.getInput().getStackInSlot(0);
        ItemStack renderOut = tile.getRenderOutput();
        return Optional.of(new CircuitCutterView(working, powered, active,
                orientation.getSide(RelativeSide.FRONT), orientation.getSide(RelativeSide.BACK),
                toShown(input), toShown(renderOut)));
    }

    @Override public Optional<ExInscriberView> exInscriberAt(Level level, BlockPos at) {
        if (level == null || !level.isLoaded(at)) return Optional.empty();
        if (!(level.getBlockEntity(at) instanceof TileExInscriber tile)) return Optional.empty();
        BlockState state = level.getBlockState(at);
        boolean powered = readPowered(tile, state);
        boolean active = readActive(tile, powered);
        Direction front = tile.getOrientation().getSide(RelativeSide.FRONT);
        List<InscriberPageView> pages = new ArrayList<>(4);
        for (int p = 0; p < 4; p++) {
            InternalInventory inv = tile.getIndexInventory(p);
            MachineState.Shown top = inv != null && inv.size() > 0 ? toShown(inv.getStackInSlot(0)) : null;
            MachineState.Shown bottom = inv != null && inv.size() > 1 ? toShown(inv.getStackInSlot(1)) : null;
            MachineState.Shown middle = inv != null && inv.size() > 2 ? toShown(inv.getStackInSlot(2)) : null;
            MachineState.Shown output = inv != null && inv.size() > 3 ? toShown(inv.getStackInSlot(3)) : null;
            pages.add(new InscriberPageView(p, top, bottom, middle, output));
        }
        return Optional.of(new ExInscriberView(front, powered, active, tile.isSmash(), tile.getInvStackSize(), pages));
    }

    @Override public Optional<ExChargerView> exChargerAt(Level level, BlockPos at) {
        if (level == null || !level.isLoaded(at)) return Optional.empty();
        if (!(level.getBlockEntity(at) instanceof TileExCharger tile)) return Optional.empty();
        BlockState state = level.getBlockState(at);
        Direction front = tile.getOrientation().getSide(RelativeSide.FRONT);
        InternalInventory inv = tile.getInternalInventory();
        int count = Math.min(4, inv.size());
        List<ChargerSlotView> slots = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            ItemStack stack = inv.getStackInSlot(i);
            if (stack.isEmpty()) {
                slots.add(new ChargerSlotView(i, "", 0, false, 0.0, 0.0));
                continue;
            }
            String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
            boolean chargeable = Platform.isChargeable(stack) && stack.getItem() instanceof IAEItemPowerStorage;
            double energy = 0.0;
            double maxEnergy = 0.0;
            if (chargeable) {
                IAEItemPowerStorage storage = (IAEItemPowerStorage) stack.getItem();
                energy = storage.getAECurrentPower(stack);
                maxEnergy = storage.getAEMaxPower(stack);
            }
            slots.add(new ChargerSlotView(i, id, stack.getCount(), chargeable, energy, maxEnergy));
        }
        return Optional.of(new ExChargerView(front, tile.isWorking(), readPowered(tile, state), slots));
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

    @Override public Optional<CrystalFixerView> crystalFixerAt(Level level, BlockPos at) {
        if (level == null || !level.isLoaded(at)) return Optional.empty();
        if (!(level.getBlockEntity(at) instanceof TileCrystalFixer tile)) return Optional.empty();
        BlockState state = level.getBlockState(at);
        BlockOrientation orientation = tile.getOrientation();
        ItemStack fuel = tile.getInternalInventory().getStackInSlot(0);
        String fuelId = fuel.isEmpty() ? "" : BuiltInRegistries.ITEM.getKey(fuel.getItem()).toString();
        return Optional.of(new CrystalFixerView(
                orientation.getSide(RelativeSide.FRONT), orientation.getSide(RelativeSide.BACK),
                readPowered(tile, state), fuelId, fuel.getCount()));
    }

    @Override public Optional<ExDriveView> exDriveAt(Level level, BlockPos at) {
        if (level == null || !level.isLoaded(at)) return Optional.empty();
        if (!(level.getBlockEntity(at) instanceof TileExDrive drive)) return Optional.empty();
        int count = drive.getCellCount();
        List<DriveCellView> slots = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            Item item = drive.getCellItem(i);
            String itemId = item == null ? "" : BuiltInRegistries.ITEM.getKey(item).toString();
            CellState status = drive.getCellStatus(i);
            String statusName = status == null ? "absent" : status.name().toLowerCase(Locale.ROOT);
            slots.add(new DriveCellView(i, itemId, statusName));
        }
        return Optional.of(new ExDriveView(drive.isPowered(), slots));
    }

    @Override public Optional<NetworkDeviceView> exMolecularAssemblerAt(Level level, BlockPos at) {
        if (level == null || !level.isLoaded(at)) return Optional.empty();
        if (!(level.getBlockEntity(at) instanceof TileExMolecularAssembler tile)) return Optional.empty();
        return Optional.of(new NetworkDeviceView(tile.isPowered(), tile.isActive()));
    }

    @Override public Optional<CanerView> canerAt(Level level, BlockPos at) {
        if (level == null || !level.isLoaded(at)) return Optional.empty();
        if (!(level.getBlockEntity(at) instanceof TileCaner tile)) return Optional.empty();
        BlockState state = level.getBlockState(at);
        BlockOrientation orientation = tile.getOrientation();
        CanerMode mode = tile.getMode();
        String modeName = mode == null ? "" : mode.name().toLowerCase(Locale.ROOT);
        boolean powered = readPowered(tile, state);
        return Optional.of(new CanerView(
                orientation.getSide(RelativeSide.TOP), orientation.getSide(RelativeSide.BOTTOM),
                powered, readActive(tile, powered), modeName));
    }

    @Override public Optional<MatrixView> matrixBlockAt(Level level, BlockPos at) {
        if (level == null || !level.isLoaded(at)) return Optional.empty();
        if (!(level.getBlockEntity(at) instanceof TileAssemblerMatrixBase tile)) return Optional.empty();
        return Optional.of(new MatrixView(tile.isFormed(), tile.isPowered(), tile.isActive()));
    }

    @Override public Optional<NetworkDeviceView> networkDeviceAt(Level level, BlockPos at) {
        if (level == null || !level.isLoaded(at)) return Optional.empty();
        BlockEntity entity = level.getBlockEntity(at);
        if (entity == null) return Optional.empty();
        BlockState state = level.getBlockState(at);
        boolean powered = readPowered(entity, state);
        return Optional.of(new NetworkDeviceView(powered, readActive(entity, powered)));
    }

    @Override public Optional<VoidCellItemView> voidCellItem(ItemStack stack) {
        if (stack == null || stack.isEmpty() || !(stack.getItem() instanceof ItemVoidCell cell)) {
            return Optional.empty();
        }
        // 现场用一次只读的元件库存对象：分区判断、待机耗电与存着的产物都从它读。
        VoidCellInventory inventory = new VoidCellInventory(stack, null);
        VoidMode mode = stack.getOrDefault(EAESingletons.VOID_MODE, VoidMode.TRASH);
        double voidEnergy = stack.getOrDefault(EAESingletons.VOID_ENERGY, 0.0);
        List<String> stored = new ArrayList<>();
        KeyCounter products = new KeyCounter();
        inventory.getAvailableStacks(products);
        for (Object2LongMap.Entry<AEKey> entry : products) {
            stored.add(entry.getKey().getId().toString() + " ×" + entry.getLongValue());
        }
        // 反相卡把清单从白名单切黑名单；从物品的升级卡槽直接认。
        boolean inverted = upgradeContains(cell.getUpgrades(stack), "ae2:inverter_card");
        String filterSummary = !inventory.isPartitioned() ? "未分区（不销毁任何东西）"
                : inverted ? "黑名单（除清单外全销毁）；具体清单在元件工作台看"
                : "白名单（销毁清单内物品）；具体清单在元件工作台看";
        return Optional.of(new VoidCellItemView(mode.name().toLowerCase(Locale.ROOT), voidEnergy,
                stored, filterSummary, inventory.getIdleDrain()));
    }

    @Override public Optional<UnlimitedCellView> unlimitedCellItem(ItemStack stack) {
        if (stack == null || stack.isEmpty() || !(stack.getItem() instanceof ItemInfinityCell cell)) {
            return Optional.empty();
        }
        AEKey record = cell.getRecord();
        if (record == null) return Optional.empty();
        // 待机耗电读模组配置项（默认 8 AE/刻，服务端可调）。
        return Optional.of(new UnlimitedCellView(
                record.getId().toString(), new InfinityCellInventory(stack).getIdleDrain()));
    }

    @Override public boolean isMenuOpen() { return menuActions.isMenuOpen(); }
    @Override public boolean isMenuOpen(Player player) { return menuActions.isMenuOpen(player); }
    @Override public List<Integer> enabledSlotsOf(String semanticId) { return menuActions.enabledSlotsOf(semanticId); }
    @Override public List<Integer> enabledSlotsOf(Player player, String semanticId) {
        return menuActions.enabledSlotsOf(player, semanticId);
    }
    @Override public List<Integer> allSlotsOf(String semanticId) { return menuActions.allSlotsOf(semanticId); }
    @Override public List<Integer> allSlotsOf(Player player, String semanticId) {
        return menuActions.allSlotsOf(player, semanticId);
    }
    @Override public boolean sendConfigButton(String settingName, boolean backwards) {
        return menuActions.sendConfigButton(settingName, backwards);
    }
    @Override public boolean sendConfigButton(Player player, String settingName, boolean backwards) {
        return menuActions.sendConfigButton(player, settingName, backwards);
    }
    @Override public boolean sendGenericAction(String action, Object... args) {
        return menuActions.sendGenericAction(action, args);
    }
    @Override public boolean sendGenericAction(Player player, String action, Object... args) {
        return menuActions.sendGenericAction(player, action, args);
    }
    @Override public boolean sendUpdatePage(int page) { return menuActions.sendUpdatePage(page); }
    @Override public boolean sendUpdatePage(Player player, int page) { return menuActions.sendUpdatePage(player, page); }
    @Override public boolean sendEmptyItemToTank(int tankSlotIndex) {
        return menuActions.sendEmptyItemToTank(tankSlotIndex);
    }
    @Override public boolean sendEmptyItemToTank(Player player, int tankSlotIndex) {
        return menuActions.sendEmptyItemToTank(player, tankSlotIndex);
    }
    @Override public boolean openSubMenu(String menuTypeId) { return menuActions.openSubMenu(menuTypeId); }
    @Override public boolean openSubMenu(Player player, String menuTypeId) {
        return menuActions.openSubMenu(player, menuTypeId);
    }
    @Override public boolean returnToParentMenu() { return menuActions.returnToParentMenu(); }
    @Override public boolean returnToParentMenu(Player player) { return menuActions.returnToParentMenu(player); }
    @Override public Optional<Integer> openPriorityMenu() { return menuActions.openPriorityMenu(); }
    @Override public Optional<Integer> openPriorityMenu(Player player) { return menuActions.openPriorityMenu(player); }
    @Override public boolean sendSetPriority(int priority) { return menuActions.sendSetPriority(priority); }
    @Override public boolean sendSetPriority(Player player, int priority) {
        return menuActions.sendSetPriority(player, priority);
    }
    @Override public Optional<CrystalAssemblerMenuView> openCrystalAssemblerMenu() {
        return menuActions.openCrystalAssemblerMenu();
    }
    @Override public Optional<CrystalAssemblerMenuView> openCrystalAssemblerMenu(Player player) {
        return menuActions.openCrystalAssemblerMenu(player);
    }
    @Override public Optional<CircuitCutterMenuView> openCircuitCutterMenu() {
        return menuActions.openCircuitCutterMenu();
    }
    @Override public Optional<CircuitCutterMenuView> openCircuitCutterMenu(Player player) {
        return menuActions.openCircuitCutterMenu(player);
    }
    @Override public Optional<ExInscriberMenuView> openExInscriberMenu() {
        return menuActions.openExInscriberMenu();
    }
    @Override public Optional<ExInscriberMenuView> openExInscriberMenu(Player player) {
        return menuActions.openExInscriberMenu(player);
    }
    @Override public Optional<PatternProviderMenuView> openPatternProviderMenu() {
        return menuActions.openPatternProviderMenu();
    }
    @Override public Optional<PatternProviderMenuView> openPatternProviderMenu(Player player) {
        return menuActions.openPatternProviderMenu(player);
    }
    @Override public Optional<CellTransferMenuView> openExCellTransferMenu() {
        return menuActions.openExCellTransferMenu();
    }
    @Override public Optional<CellTransferMenuView> openExCellTransferMenu(Player player) {
        return menuActions.openExCellTransferMenu(player);
    }
    @Override public Optional<CanerMenuView> openCanerMenu() { return menuActions.openCanerMenu(); }
    @Override public Optional<CanerMenuView> openCanerMenu(Player player) { return menuActions.openCanerMenu(player); }
    @Override public Optional<WirelessHubMenuView> openWirelessHubMenu() {
        return menuActions.openWirelessHubMenu();
    }
    @Override public Optional<WirelessHubMenuView> openWirelessHubMenu(Player player) {
        return menuActions.openWirelessHubMenu(player);
    }
    @Override public boolean isAssemblerMatrixMenuOpen() { return menuActions.isAssemblerMatrixMenuOpen(); }
    @Override public boolean isAssemblerMatrixMenuOpen(Player player) {
        return menuActions.isAssemblerMatrixMenuOpen(player);
    }
    @Override public Optional<VoidCellMenuView> openVoidCellMenu() { return menuActions.openVoidCellMenu(); }
    @Override public Optional<VoidCellMenuView> openVoidCellMenu(Player player) {
        return menuActions.openVoidCellMenu(player);
    }

    // 升级卡槽里有没有指定物品（按注册 ID 认，不写模组枚举依赖）。
    private static boolean upgradeContains(IUpgradeInventory upgrades, String itemId) {
        for (int i = 0; i < upgrades.size(); i++) {
            ItemStack card = upgrades.getStackInSlot(i);
            if (!card.isEmpty() && BuiltInRegistries.ITEM.getKey(card.getItem()).toString().equals(itemId)) {
                return true;
            }
        }
        return false;
    }

    private static MachineState.Shown toShown(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return null;
        return new MachineState.Shown(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(), stack.getCount());
    }

    private static boolean readPowered(BlockEntity entity, BlockState state) {
        if (entity instanceof IPowerChannelState channel) return channel.isPowered();
        if (entity instanceof DriveBlockEntity drive) return drive.isPowered();
        for (Property<?> prop : state.getProperties()) {
            if (prop instanceof BooleanProperty flag && "powered".equals(prop.getName())) {
                return state.getValue(flag);
            }
        }
        return true;
    }

    private static boolean readActive(BlockEntity entity, boolean fallback) {
        if (entity instanceof IPowerChannelState channel) return channel.isActive();
        return fallback;
    }
}
