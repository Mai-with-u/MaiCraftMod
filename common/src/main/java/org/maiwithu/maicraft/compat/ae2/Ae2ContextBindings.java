// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.ae2;

import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.function.Supplier;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

import org.maiwithu.maicraft.compat.ae2.machine.Ae2MachineReads;
import org.maiwithu.maicraft.compat.ae2.part.Ae2PartControl;
import org.maiwithu.maicraft.compat.ae2.tool.Ae2ToolReads;
import org.maiwithu.maicraft.game.player.PlayerContext;

/**
 * 为 AE2 各子模块读写实现绑定当前世界的角色上下文：
 * 当已进入世界（客户端或纯服务端角色）且角色实体可用时，将无参菜单读写、发包与罗盘查询自动转发到
 * 显式传入 {@link Player} / {@link Level} 的双端重载，避免底层实现回退到客户端全局单例。
 */
final class Ae2ContextBindings {

    private Ae2ContextBindings() {}

    static Ae2MachineReads bindMachineReads(Ae2MachineReads delegate, Supplier<PlayerContext> contexts) {
        return new ContextBoundMachineReads(delegate, contexts);
    }

    static Ae2PartControl bindPartControl(Ae2PartControl delegate, Supplier<PlayerContext> contexts) {
        return new ContextBoundPartControl(delegate, contexts);
    }

    static Ae2ToolReads bindToolReads(Ae2ToolReads delegate, Supplier<PlayerContext> contexts) {
        return new ContextBoundToolReads(delegate, contexts);
    }

    private static Player playerOf(Supplier<PlayerContext> contexts) {
        PlayerContext ctx = contexts.get();
        return ctx == null ? null : ctx.player();
    }

    private static Level levelOf(Supplier<PlayerContext> contexts) {
        PlayerContext ctx = contexts.get();
        return ctx == null ? null : ctx.gameLevel();
    }

    /** 自动透传当前角色上下文的 AE2 工作方块与自动合成菜单读取接口包装。 */
    private static final class ContextBoundMachineReads implements Ae2MachineReads {
        private final Ae2MachineReads delegate;
        private final Supplier<PlayerContext> contexts;

        ContextBoundMachineReads(Ae2MachineReads delegate, Supplier<PlayerContext> contexts) {
            this.delegate = delegate;
            this.contexts = contexts;
        }

        private Player player() { return playerOf(contexts); }

        @Override public Optional<ChargerView> chargerAt(Level level, BlockPos at) { return delegate.chargerAt(level, at); }
        @Override public Optional<CrankView> crankAt(Level level, BlockPos at) { return delegate.crankAt(level, at); }
        @Override public Optional<ChargerRecipeView> chargerRecipeForOutput(Level level, String outputItemId) {
            return delegate.chargerRecipeForOutput(level, outputItemId);
        }
        @Override public Optional<ItemPowerView> itemPower(ItemStack stack) { return delegate.itemPower(stack); }
        @Override public Optional<VibrationView> vibrationAt(Level level, BlockPos at) { return delegate.vibrationAt(level, at); }
        @Override public Optional<MeChestView> meChestAt(Level level, BlockPos at) { return delegate.meChestAt(level, at); }
        @Override public Optional<TankView> skyStoneTankAt(Level level, BlockPos at) { return delegate.skyStoneTankAt(level, at); }
        @Override public Optional<GrowthView> growthAcceleratorAt(Level level, BlockPos at) {
            return delegate.growthAcceleratorAt(level, at);
        }
        @Override public Optional<AssemblerView> molecularAssemblerAt(Level level, BlockPos at) {
            return delegate.molecularAssemblerAt(level, at);
        }
        @Override public Optional<String> patternProviderPushDirection(Level level, BlockPos at) {
            return delegate.patternProviderPushDirection(level, at);
        }
        @Override public Optional<AABB> partBox(Level level, BlockPos host, Direction side) {
            return delegate.partBox(level, host, side);
        }
        @Override public Set<Direction> crankAttachableFaces(BlockState hostState, Level level, BlockPos hostPos) {
            return delegate.crankAttachableFaces(hostState, level, hostPos);
        }
        @Override public Optional<Direction> crankFacing(BlockState crankState) { return delegate.crankFacing(crankState); }
        @Override public boolean isWrenchRotateTool(ItemStack stack) { return delegate.isWrenchRotateTool(stack); }

        @Override public Optional<VibrationMenuView> openVibrationMenu() {
            Player p = player();
            return p != null ? delegate.openVibrationMenu(p) : delegate.openVibrationMenu();
        }
        @Override public Optional<VibrationMenuView> openVibrationMenu(Player p) { return delegate.openVibrationMenu(p); }
        @Override public Optional<CondenserMenuView> openCondenserMenu() {
            Player p = player();
            return p != null ? delegate.openCondenserMenu(p) : delegate.openCondenserMenu();
        }
        @Override public Optional<CondenserMenuView> openCondenserMenu(Player p) { return delegate.openCondenserMenu(p); }
        @Override public Optional<PatternProviderMenuView> openPatternProviderMenu() {
            Player p = player();
            return p != null ? delegate.openPatternProviderMenu(p) : delegate.openPatternProviderMenu();
        }
        @Override public Optional<PatternProviderMenuView> openPatternProviderMenu(Player p) {
            return delegate.openPatternProviderMenu(p);
        }
        @Override public Optional<Integer> openPriorityMenu() {
            Player p = player();
            return p != null ? delegate.openPriorityMenu(p) : delegate.openPriorityMenu();
        }
        @Override public Optional<Integer> openPriorityMenu(Player p) { return delegate.openPriorityMenu(p); }
        @Override public boolean sendSetPriority(int priority) {
            Player p = player();
            return p != null ? delegate.sendSetPriority(p, priority) : delegate.sendSetPriority(priority);
        }
        @Override public boolean sendSetPriority(Player p, int priority) { return delegate.sendSetPriority(p, priority); }
        @Override public Optional<AssemblerMenuView> openMolecularAssemblerMenu() {
            Player p = player();
            return p != null ? delegate.openMolecularAssemblerMenu(p) : delegate.openMolecularAssemblerMenu();
        }
        @Override public Optional<AssemblerMenuView> openMolecularAssemblerMenu(Player p) {
            return delegate.openMolecularAssemblerMenu(p);
        }
        @Override public Optional<InscriberMenuView> openInscriberMenu() {
            Player p = player();
            return p != null ? delegate.openInscriberMenu(p) : delegate.openInscriberMenu();
        }
        @Override public Optional<InscriberMenuView> openInscriberMenu(Player p) { return delegate.openInscriberMenu(p); }
        @Override public Optional<CraftingCpuMenuView> openCraftingCpuMenu() {
            Player p = player();
            return p != null ? delegate.openCraftingCpuMenu(p) : delegate.openCraftingCpuMenu();
        }
        @Override public Optional<CraftingCpuMenuView> openCraftingCpuMenu(Player p) {
            return delegate.openCraftingCpuMenu(p);
        }
        @Override public boolean sendCpuCancel() {
            Player p = player();
            return p != null ? delegate.sendCpuCancel(p) : delegate.sendCpuCancel();
        }
        @Override public boolean sendCpuCancel(Player p) { return delegate.sendCpuCancel(p); }
        @Override public boolean sendCpuTogglePause() {
            Player p = player();
            return p != null ? delegate.sendCpuTogglePause(p) : delegate.sendCpuTogglePause();
        }
        @Override public boolean sendCpuTogglePause(Player p) { return delegate.sendCpuTogglePause(p); }
        @Override public boolean sendCpuSelect(int serial) {
            Player p = player();
            return p != null ? delegate.sendCpuSelect(p, serial) : delegate.sendCpuSelect(serial);
        }
        @Override public boolean sendCpuSelect(Player p, int serial) { return delegate.sendCpuSelect(p, serial); }
        @Override public Optional<PatternEncodingMenuView> openPatternEncodingMenu() {
            Player p = player();
            return p != null ? delegate.openPatternEncodingMenu(p) : delegate.openPatternEncodingMenu();
        }
        @Override public Optional<PatternEncodingMenuView> openPatternEncodingMenu(Player p) {
            return delegate.openPatternEncodingMenu(p);
        }
        @Override public boolean sendEncodeMode(String mode) {
            Player p = player();
            return p != null ? delegate.sendEncodeMode(p, mode) : delegate.sendEncodeMode(mode);
        }
        @Override public boolean sendEncodeMode(Player p, String mode) { return delegate.sendEncodeMode(p, mode); }
        @Override public boolean sendEncodeSubstitute(boolean substitute) {
            Player p = player();
            return p != null ? delegate.sendEncodeSubstitute(p, substitute) : delegate.sendEncodeSubstitute(substitute);
        }
        @Override public boolean sendEncodeSubstitute(Player p, boolean substitute) {
            return delegate.sendEncodeSubstitute(p, substitute);
        }
        @Override public boolean sendEncodeSubstituteFluids(boolean substituteFluids) {
            Player p = player();
            return p != null
                    ? delegate.sendEncodeSubstituteFluids(p, substituteFluids)
                    : delegate.sendEncodeSubstituteFluids(substituteFluids);
        }
        @Override public boolean sendEncodeSubstituteFluids(Player p, boolean substituteFluids) {
            return delegate.sendEncodeSubstituteFluids(p, substituteFluids);
        }
        @Override public boolean sendEncodeStonecuttingRecipe(String recipeId) {
            Player p = player();
            return p != null
                    ? delegate.sendEncodeStonecuttingRecipe(p, recipeId)
                    : delegate.sendEncodeStonecuttingRecipe(recipeId);
        }
        @Override public boolean sendEncodeStonecuttingRecipe(Player p, String recipeId) {
            return delegate.sendEncodeStonecuttingRecipe(p, recipeId);
        }
        @Override public boolean sendEncodeClear() {
            Player p = player();
            return p != null ? delegate.sendEncodeClear(p) : delegate.sendEncodeClear();
        }
        @Override public boolean sendEncodeClear(Player p) { return delegate.sendEncodeClear(p); }
        @Override public boolean sendEncodeCommit() {
            Player p = player();
            return p != null ? delegate.sendEncodeCommit(p) : delegate.sendEncodeCommit();
        }
        @Override public boolean sendEncodeCommit(Player p) { return delegate.sendEncodeCommit(p); }
        @Override public ItemStack wrapGenericStack(String kind, String id, long amount) {
            return delegate.wrapGenericStack(kind, id, amount);
        }
        @Override public Optional<PatternAccessMenuView> openPatternAccessMenu() {
            Player p = player();
            return p != null ? delegate.openPatternAccessMenu(p) : delegate.openPatternAccessMenu();
        }
        @Override public Optional<PatternAccessMenuView> openPatternAccessMenu(Player p) {
            return delegate.openPatternAccessMenu(p);
        }
        @Override public boolean sendQuickMovePattern(int containerId, int playerSlotIndex, List<Long> allowedServerIds) {
            Player p = player();
            return p != null
                    ? delegate.sendQuickMovePattern(p, containerId, playerSlotIndex, allowedServerIds)
                    : delegate.sendQuickMovePattern(containerId, playerSlotIndex, allowedServerIds);
        }
        @Override public boolean sendQuickMovePattern(Player p, int containerId, int playerSlotIndex,
                List<Long> allowedServerIds) {
            return delegate.sendQuickMovePattern(p, containerId, playerSlotIndex, allowedServerIds);
        }
        @Override public Optional<CraftingTermMenuView> openCraftingTermMenu() {
            Player p = player();
            return p != null ? delegate.openCraftingTermMenu(p) : delegate.openCraftingTermMenu();
        }
        @Override public Optional<CraftingTermMenuView> openCraftingTermMenu(Player p) {
            return delegate.openCraftingTermMenu(p);
        }
        @Override public boolean sendFillCraftingGrid(String recipeId, List<ItemStack> templates9) {
            Player p = player();
            return p != null
                    ? delegate.sendFillCraftingGrid(p, recipeId, templates9)
                    : delegate.sendFillCraftingGrid(recipeId, templates9);
        }
        @Override public boolean sendFillCraftingGrid(Player p, String recipeId, List<ItemStack> templates9) {
            return delegate.sendFillCraftingGrid(p, recipeId, templates9);
        }
        @Override public boolean sendCraftResult(int outputSlotIndex, boolean shift) {
            Player p = player();
            return p != null
                    ? delegate.sendCraftResult(p, outputSlotIndex, shift)
                    : delegate.sendCraftResult(outputSlotIndex, shift);
        }
        @Override public boolean sendCraftResult(Player p, int outputSlotIndex, boolean shift) {
            return delegate.sendCraftResult(p, outputSlotIndex, shift);
        }
        @Override public boolean sendClearCraftingGrid(boolean toPlayerInventory) {
            Player p = player();
            return p != null
                    ? delegate.sendClearCraftingGrid(p, toPlayerInventory)
                    : delegate.sendClearCraftingGrid(toPlayerInventory);
        }
        @Override public boolean sendClearCraftingGrid(Player p, boolean toPlayerInventory) {
            return delegate.sendClearCraftingGrid(p, toPlayerInventory);
        }
        @Override public List<CraftingTerminalSpot> craftingTerminalsNear(Level level, BlockPos center, int radius) {
            return delegate.craftingTerminalsNear(level, center, radius);
        }
        @Override public Optional<String> carriedLinkedWirelessCraftingTerminal(Player player) {
            return delegate.carriedLinkedWirelessCraftingTerminal(player);
        }
    }

    /** 自动透传当前角色上下文的 AE2 线缆部件控制读取接口包装。 */
    private static final class ContextBoundPartControl implements Ae2PartControl {
        private final Ae2PartControl delegate;
        private final Supplier<PlayerContext> contexts;

        ContextBoundPartControl(Ae2PartControl delegate, Supplier<PlayerContext> contexts) {
            this.delegate = delegate;
            this.contexts = contexts;
        }

        private Player player() { return playerOf(contexts); }

        @Override public Optional<AABB> partBox(Level level, BlockPos host, Direction side) {
            return delegate.partBox(level, host, side);
        }
        @Override public Optional<ClientPartReading> readClientPart(Level level, BlockPos host, Direction side) {
            return delegate.readClientPart(level, host, side);
        }
        @Override public Optional<OpenMenuSnapshot> readOpenMenu() {
            Player p = player();
            return p != null ? delegate.readOpenMenu(p) : delegate.readOpenMenu();
        }
        @Override public Optional<OpenMenuSnapshot> readOpenMenu(Player p) { return delegate.readOpenMenu(p); }
        @Override public boolean selectKeyType(String keyType, boolean enabled) {
            Player p = player();
            return p != null ? delegate.selectKeyType(p, keyType, enabled) : delegate.selectKeyType(keyType, enabled);
        }
        @Override public boolean selectKeyType(Player p, String keyType, boolean enabled) {
            return delegate.selectKeyType(p, keyType, enabled);
        }
        @Override public boolean setCellWorkbenchFuzzy(String fuzzyMode) {
            Player p = player();
            return p != null ? delegate.setCellWorkbenchFuzzy(p, fuzzyMode) : delegate.setCellWorkbenchFuzzy(fuzzyMode);
        }
        @Override public boolean setCellWorkbenchFuzzy(Player p, String fuzzyMode) {
            return delegate.setCellWorkbenchFuzzy(p, fuzzyMode);
        }
        @Override public Optional<ItemStack> filterStackOf(String targetId) { return delegate.filterStackOf(targetId); }
        @Override public Optional<String> p2pAttunementOf(ItemStack stack) { return delegate.p2pAttunementOf(stack); }
        @Override public boolean isTransferableCell(ItemStack stack) { return delegate.isTransferableCell(stack); }
        @Override public boolean isMemoryCard(ItemStack stack) { return delegate.isMemoryCard(stack); }
        @Override public Optional<String> memoryCardP2pType(ItemStack stack) { return delegate.memoryCardP2pType(stack); }
        @Override public OptionalInt memoryCardP2pFrequency(ItemStack stack) {
            return delegate.memoryCardP2pFrequency(stack);
        }
        @Override public boolean isMenuType(AbstractContainerMenu menu, String menuTypeId) {
            return delegate.isMenuType(menu, menuTypeId);
        }
        @Override public boolean isFluidContainerFor(ItemStack stack, String fluidId) {
            return delegate.isFluidContainerFor(stack, fluidId);
        }
    }

    /** 自动透传当前角色与世界上下文的 AE2 手持工具读取接口包装。 */
    private static final class ContextBoundToolReads implements Ae2ToolReads {
        private final Ae2ToolReads delegate;
        private final Supplier<PlayerContext> contexts;

        ContextBoundToolReads(Ae2ToolReads delegate, Supplier<PlayerContext> contexts) {
            this.delegate = delegate;
            this.contexts = contexts;
        }

        @Override public boolean canDisassembleBlock(BlockState state) { return delegate.canDisassembleBlock(state); }
        @Override public boolean canDisassembleTool(ItemStack stack) { return delegate.canDisassembleTool(stack); }
        @Override public boolean canRotateTool(ItemStack stack) { return delegate.canRotateTool(stack); }
        @Override public Optional<BlockState> rotateBlock(BlockState state, Direction clickedFace) {
            return delegate.rotateBlock(state, clickedFace);
        }
        @Override public boolean isCableBus(BlockState state) { return delegate.isCableBus(state); }
        @Override public List<CableTarget> cableDisassembleTargets(Level level, BlockPos cell) {
            return delegate.cableDisassembleTargets(level, cell);
        }
        @Override public boolean cableTargetPresent(Level level, BlockPos cell, TargetKind kind, Direction side) {
            return delegate.cableTargetPresent(level, cell, kind, side);
        }
        @Override public Optional<PortableCellSnapshot> readPortableCell(ItemStack stack) {
            return delegate.readPortableCell(stack);
        }
        @Override public boolean isPortableCellMenu(AbstractContainerMenu menu, boolean fluid) {
            return delegate.isPortableCellMenu(menu, fluid);
        }
        @Override public boolean isMetalIngot(ItemStack stack) { return delegate.isMetalIngot(stack); }
        @Override public boolean isQuartzKnifeMenu(AbstractContainerMenu menu) { return delegate.isQuartzKnifeMenu(menu); }
        @Override public boolean setQuartzKnifeName(AbstractContainerMenu menu, String name) {
            return delegate.setQuartzKnifeName(menu, name);
        }
        @Override public Optional<String> namePressName(ItemStack stack) { return delegate.namePressName(stack); }
        @Override public Optional<BlockPos> closestMeteorite(BlockPos playerPos) {
            Level level = levelOf(contexts);
            return level != null ? delegate.closestMeteorite(level, playerPos) : delegate.closestMeteorite(playerPos);
        }
        @Override public Optional<BlockPos> closestMeteorite(Level level, BlockPos playerPos) {
            return delegate.closestMeteorite(level, playerPos);
        }
        @Override public Optional<MemoryCardSnapshot> readMemoryCard(ItemStack stack) {
            return delegate.readMemoryCard(stack);
        }
        @Override public List<ItemStack> readNetworkToolbox(ItemStack stack) {
            return delegate.readNetworkToolbox(stack);
        }
        @Override public boolean isNetworkToolMenu(AbstractContainerMenu menu) { return delegate.isNetworkToolMenu(menu); }
        @Override public Optional<EnergyReading> readEnergy(ItemStack stack) { return delegate.readEnergy(stack); }
        @Override public Optional<MatterCannonSnapshot> readMatterCannon(ItemStack stack, Level level) {
            return delegate.readMatterCannon(stack, level);
        }
        @Override public long matterCannonTotalAmmo(ItemStack stack) { return delegate.matterCannonTotalAmmo(stack); }
        @Override public Optional<ColorApplicatorSnapshot> readColorApplicator(ItemStack stack) {
            return delegate.readColorApplicator(stack);
        }
        @Override public boolean selectApplicatorColor(String colorName) {
            Player p = playerOf(contexts);
            return p != null ? delegate.selectApplicatorColor(p, colorName) : delegate.selectApplicatorColor(colorName);
        }
        @Override public boolean selectApplicatorColor(Player player, String colorName) {
            return delegate.selectApplicatorColor(player, colorName);
        }
        @Override public List<String> listGuidePages() { return delegate.listGuidePages(); }
        @Override public Optional<String> readGuidePage(String relativePath) { return delegate.readGuidePage(relativePath); }
    }
}
