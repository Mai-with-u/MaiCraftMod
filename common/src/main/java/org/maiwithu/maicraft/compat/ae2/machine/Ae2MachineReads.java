// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.ae2.machine;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

/**
 * AE2 工作方块与自动合成界面的客户端读写接口：由 NeoForge 读写实现并直接调用 AE2 公开接口，
 * common 层只做判断、编排与状态核对，不触碰任何模组类，也绝不使用反射。
 */
public interface Ae2MachineReads {

    /** 未接入读写实现时的空实现：所有读数给空，发包全部返回 false。 */
    Ae2MachineReads NONE = new Ae2MachineReads() {};

    /** 充能器客户端同步视图：正面朝向、是否工作中、槽 0 物品与带电工具电量。 */
    record ChargerView(Direction front, boolean working, String slotItemId, int slotCount,
            boolean chargeable, double itemEnergy, double itemEnergyMax) {
        public boolean slotEmpty() {
            return slotItemId == null || slotItemId.isEmpty() || slotCount <= 0;
        }
        public boolean fullyCharged() {
            return chargeable && itemEnergyMax > 0 && itemEnergy + 0.01 >= itemEnergyMax;
        }
    }

    /** 木质曲柄客户端同步视图：朝向、附着主机格、可视旋转角与当前是否可继续摇动。 */
    record CrankView(Direction facing, BlockPos attachedTo, float visibleRotation, boolean canTurn) {}

    /** 充能器转化配方视图：配方原料示例物品与产物 ID。 */
    record ChargerRecipeView(String inputItemId, String outputItemId) {}

    /** 随身带电物品的电量视图。 */
    record ItemPowerView(double current, double max) {
        public boolean full() {
            return max > 0 && current + 0.01 >= max;
        }
    }

    /** 振动室客户端同步视图：是否处于燃烧发电状态。 */
    record VibrationView(boolean active) {}

    /** ME 箱子客户端同步视图：通电在线态、槽内元件 ID、元件状态、颜色与相对顶面。 */
    record MeChestView(boolean online, String cellItemId, String cellStatus, String color, Direction topFace) {}

    /** 陨石储罐客户端同步视图：流体 ID、当前毫桶数与容量（16,000 mB）。 */
    record TankView(String fluidId, int amount, int capacity) {}

    /** 水晶催生器客户端同步视图：供电状态与前后两面连网方向。 */
    record GrowthView(boolean powered, Direction front, Direction back) {}

    /** 分子组装室客户端同步视图：供电状态。 */
    record AssemblerView(boolean powered) {}

    /** 振动室打开界面时的同步视图。 */
    record VibrationMenuView(int remainingBurnPercent, double powerPerTick, double fuelEfficiency,
            String fuelItemId, int fuelCount, List<String> upgrades) {}

    /** 物质聚合器打开界面时的同步视图。 */
    record CondenserMenuView(String mode, long storedPower, long requiredEnergy,
            String storageComponentId, String outputItemId, int outputCount) {}

    /** 样板供应器打开界面时的同步视图。 */
    record PatternProviderMenuView(String blockingMode, String lockCraftingMode, String showInAccessTerminal,
            String craftingLockedReason, String unlockStack) {}

    /** 分子组装室打开界面时的同步视图。 */
    record AssemblerMenuView(int craftProgress, boolean hasPattern, String patternOutput, List<String> upgrades) {}

    /** 压印器打开界面时的同步视图。 */
    record InscriberMenuView(String separateSides, String autoExport, String inputCapacity,
            int processingTime, int maxProcessingTime, List<String> upgrades) {}

    /** 合成状态列表中的单台 CPU 条目。 */
    record CpuEntryView(int serial, long storage, int coProcessors, String name, String mode,
            String currentJob, float progress, long elapsedTimeNanos) {}

    /** 合成 CPU 或合成状态界面打开时的同步视图。 */
    record CraftingCpuMenuView(String schedulingMode, boolean cantStoreItems, boolean statusMenu,
            int selectedCpuSerial, List<CpuEntryView> cpus) {}

    /** 样板编码终端打开界面时的同步视图。 */
    record PatternEncodingMenuView(String mode, boolean substitute, boolean substituteFluids,
            String stonecuttingRecipeId, List<String> stonecuttingRecipes,
            String craftingResultId, int blankPatternCount, String encodedPatternOutputId,
            ItemStack encodedPattern, boolean processingInputNonEmpty, boolean processingPrimaryOutputNonEmpty,
            boolean smithingValid) {
        /** 输出槽有旧样板时不能覆盖，也不能只凭物品编号判断取回的是哪一张。 */
        public boolean hasEncodedPattern() { return !encodedPattern.isEmpty(); }
    }

    /** 样板管理终端中当前可见的一台样板容器记录（经公开 PatternSlot 读取，零反射）。 */
    record VisiblePatternContainer(long serverId, String groupName, int totalSlots, int occupiedSlots) {}

    /** 样板管理终端打开界面时的同步视图。 */
    record PatternAccessMenuView(int containerId, String showProviders, boolean linked,
            List<VisiblePatternContainer> visibleContainers) {}

    /** 合成终端或无线合成终端打开界面时的 3×3 合成格视图。 */
    record CraftingTermMenuView(boolean linked, String resultItemId, int resultCount, boolean gridOccupied) {}

    /** 附近已加载的合成终端部件定位。 */
    record CraftingTerminalSpot(BlockPos host, Direction side, AABB panelBox, String partId) {}

    default Optional<ChargerView> chargerAt(Level level, BlockPos at) { return Optional.empty(); }

    /**
     * 从充能器槽里权威收出点名的物品并放进角色背包，服务端一次完成"核对点名 → 移出槽 → 放进背包"：
     * 跟随原版空手右键弹出的语义，槽里是什么就取什么，不分充能与已充能；背包放不下时把没塞进去的部分原样放回槽里并给空。
     * 只有服务端世界动得了方块实体；客户端世界、角色不在、不是充能器、槽空或槽里不是点名的物品都给空。
     * 收成时交出放进背包的那件（物品 ID 与件数给上层的结果说明用）。
     */
    default Optional<ItemStack> takeChargerItem(Level level, BlockPos at, String itemId, Player player) {
        return Optional.empty();
    }
    default Optional<CrankView> crankAt(Level level, BlockPos at) { return Optional.empty(); }
    default Optional<ChargerRecipeView> chargerRecipeForOutput(Level level, String outputItemId) { return Optional.empty(); }
    default Optional<ItemPowerView> itemPower(ItemStack stack) { return Optional.empty(); }
    default Optional<VibrationView> vibrationAt(Level level, BlockPos at) { return Optional.empty(); }
    default Optional<MeChestView> meChestAt(Level level, BlockPos at) { return Optional.empty(); }
    default Optional<TankView> skyStoneTankAt(Level level, BlockPos at) { return Optional.empty(); }
    default Optional<GrowthView> growthAcceleratorAt(Level level, BlockPos at) { return Optional.empty(); }
    default Optional<AssemblerView> molecularAssemblerAt(Level level, BlockPos at) { return Optional.empty(); }
    default Optional<String> patternProviderPushDirection(Level level, BlockPos at) { return Optional.empty(); }
    default Optional<AABB> partBox(Level level, BlockPos host, Direction side) { return Optional.empty(); }
    default Set<Direction> crankAttachableFaces(BlockState hostState, Level level, BlockPos hostPos) { return Set.of(); }
    default Optional<Direction> crankFacing(BlockState crankState) { return Optional.empty(); }
    default boolean isWrenchRotateTool(ItemStack stack) { return false; }

    default Optional<VibrationMenuView> openVibrationMenu() { return Optional.empty(); }
    default Optional<VibrationMenuView> openVibrationMenu(Player player) { return openVibrationMenu(); }
    default Optional<CondenserMenuView> openCondenserMenu() { return Optional.empty(); }
    default Optional<CondenserMenuView> openCondenserMenu(Player player) { return openCondenserMenu(); }
    default Optional<PatternProviderMenuView> openPatternProviderMenu() { return Optional.empty(); }
    default Optional<PatternProviderMenuView> openPatternProviderMenu(Player player) { return openPatternProviderMenu(); }
    default Optional<Integer> openPriorityMenu() { return Optional.empty(); }
    default Optional<Integer> openPriorityMenu(Player player) { return openPriorityMenu(); }
    default boolean sendSetPriority(int priority) { return false; }
    default boolean sendSetPriority(Player player, int priority) { return sendSetPriority(priority); }
    default Optional<AssemblerMenuView> openMolecularAssemblerMenu() { return Optional.empty(); }
    default Optional<AssemblerMenuView> openMolecularAssemblerMenu(Player player) { return openMolecularAssemblerMenu(); }
    default Optional<InscriberMenuView> openInscriberMenu() { return Optional.empty(); }
    default Optional<InscriberMenuView> openInscriberMenu(Player player) { return openInscriberMenu(); }
    default Optional<CraftingCpuMenuView> openCraftingCpuMenu() { return Optional.empty(); }
    default Optional<CraftingCpuMenuView> openCraftingCpuMenu(Player player) { return openCraftingCpuMenu(); }
    default boolean sendCpuCancel() { return false; }
    default boolean sendCpuCancel(Player player) { return sendCpuCancel(); }
    default boolean sendCpuTogglePause() { return false; }
    default boolean sendCpuTogglePause(Player player) { return sendCpuTogglePause(); }
    default boolean sendCpuSelect(int serial) { return false; }
    default boolean sendCpuSelect(Player player, int serial) { return sendCpuSelect(serial); }

    default Optional<PatternEncodingMenuView> openPatternEncodingMenu() { return Optional.empty(); }
    default Optional<PatternEncodingMenuView> openPatternEncodingMenu(Player player) { return openPatternEncodingMenu(); }
    default boolean sendEncodeMode(String mode) { return false; }
    default boolean sendEncodeMode(Player player, String mode) { return sendEncodeMode(mode); }
    default boolean sendEncodeSubstitute(boolean substitute) { return false; }
    default boolean sendEncodeSubstitute(Player player, boolean substitute) { return sendEncodeSubstitute(substitute); }
    default boolean sendEncodeSubstituteFluids(boolean substituteFluids) { return false; }
    default boolean sendEncodeSubstituteFluids(Player player, boolean substituteFluids) {
        return sendEncodeSubstituteFluids(substituteFluids);
    }
    default boolean sendEncodeStonecuttingRecipe(String recipeId) { return false; }
    default boolean sendEncodeStonecuttingRecipe(Player player, String recipeId) {
        return sendEncodeStonecuttingRecipe(recipeId);
    }
    default boolean sendEncodeClear() { return false; }
    default boolean sendEncodeClear(Player player) { return sendEncodeClear(); }
    default boolean sendEncodeCommit() { return false; }
    default boolean sendEncodeCommit(Player player) { return sendEncodeCommit(); }
    default ItemStack wrapGenericStack(String kind, String id, long amount) { return ItemStack.EMPTY; }

    default Optional<PatternAccessMenuView> openPatternAccessMenu() { return Optional.empty(); }
    default Optional<PatternAccessMenuView> openPatternAccessMenu(Player player) { return openPatternAccessMenu(); }
    default boolean sendQuickMovePattern(int containerId, int playerSlotIndex, List<Long> allowedServerIds) { return false; }
    default boolean sendQuickMovePattern(Player player, int containerId, int playerSlotIndex, List<Long> allowedServerIds) {
        return sendQuickMovePattern(containerId, playerSlotIndex, allowedServerIds);
    }

    default Optional<CraftingTermMenuView> openCraftingTermMenu() { return Optional.empty(); }
    default Optional<CraftingTermMenuView> openCraftingTermMenu(Player player) { return openCraftingTermMenu(); }
    default boolean sendFillCraftingGrid(String recipeId, List<ItemStack> templates9) { return false; }
    default boolean sendFillCraftingGrid(Player player, String recipeId, List<ItemStack> templates9) {
        return sendFillCraftingGrid(recipeId, templates9);
    }
    default boolean sendCraftResult(int outputSlotIndex, boolean shift) { return false; }
    default boolean sendCraftResult(Player player, int outputSlotIndex, boolean shift) {
        return sendCraftResult(outputSlotIndex, shift);
    }
    default boolean sendClearCraftingGrid(boolean toPlayerInventory) { return false; }
    default boolean sendClearCraftingGrid(Player player, boolean toPlayerInventory) {
        return sendClearCraftingGrid(toPlayerInventory);
    }
    default List<CraftingTerminalSpot> craftingTerminalsNear(Level level, BlockPos center, int radius) {
        return List.of();
    }
    default Optional<String> carriedLinkedWirelessCraftingTerminal(Player player) { return Optional.empty(); }
}
