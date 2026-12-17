// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.extendedae;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;

import org.maiwithu.maicraft.compat.CompatModule;
import org.maiwithu.maicraft.compat.CompatRegistry;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.serverlink.ServerReads;

/**
 * AE2 扩展（ExtendedAE）客户端联动入口：统一向联动登记表贡献语义界面布局证明、
 * 全部核心加工机与扩展网络设备/多方块机器类型、服务端只读操作 {@code extendedae.device}（版本 1）
 * 与中文知识页。所有模组读写均经 {@link #call} 包装，装入不兼容版本时自动停用不让游戏崩溃。
 */
public final class ExtendedAeCompat extends CompatModule {

    public static final String MOD_ID = "extendedae";
    public static final String DEVICE_OPERATION = ExtendedAeDeviceReadings.DEVICE_OPERATION;

    private final ExtendedAeReads reads;
    /** 进世界时绑定的角色上下文来源：供菜单布局证明与菜单读写在双端透传角色实体。 */
    private Supplier<PlayerContext> activeContext = () -> null;

    public ExtendedAeCompat(ExtendedAeReads reads) {
        super(MOD_ID, "AE2 扩展");
        this.reads = Objects.requireNonNull(reads, "reads");
    }

    @Override public void contribute(CompatRegistry registry) {
        registry.menuLayout(this, new ExtendedAeSemanticsLayout(this));
        // 虚空元件与两块无限元件走物品设置：machine_inspect 读模式/产物/固定键，machine_configure 切销毁模式。
        registry.itemSettings(this, services -> new VoidCellItemSettings(this, services));
        registry.itemSettings(this, services -> new UnlimitedCellItemSettings(this));
        for (ExtendedAeMachineCatalog.Kind kind : ExtendedAeMachineCatalog.kinds()) {
            registry.machineType(this, services -> {
                if (services != null) {
                    activeContext = services.context();
                }
                ExtendedAeDeviceReadings deviceReadings = new ExtendedAeDeviceReadings(
                        services == null ? ServerReads.NONE : services.serverReads());
                Map<String, ExtendedAeDeviceOps> opsById = createDeviceOps(deviceReadings);
                return new ExtendedAeMachineType(kind, this, services, kind.blocks(),
                        opsById.get(kind.id()));
            });
        }
        registry.serverRead(this, DEVICE_OPERATION, ExtendedAeDeviceReadings.DEVICE_OPERATION_VERSION);
        registry.knowledgeSource(this, new ExtendedAeKnowledge());
    }

    private Map<String, ExtendedAeDeviceOps> createDeviceOps(ExtendedAeDeviceReadings deviceReadings) {
        Map<String, ExtendedAeDeviceOps> map = new LinkedHashMap<>();
        map.put(ExtendedAeMachineCatalog.CRYSTAL_ASSEMBLER, new CrystalAssemblerOps(this, deviceReadings));
        map.put(ExtendedAeMachineCatalog.CIRCUIT_CUTTER, new CircuitCutterOps(this, deviceReadings));
        map.put(ExtendedAeMachineCatalog.EX_INSCRIBER, new ExInscriberOps(this, deviceReadings));
        map.put(ExtendedAeMachineCatalog.EX_CHARGER, new ExChargerOps(this));
        map.put(ExtendedAeMachineCatalog.CRYSTAL_FIXER, new CrystalFixerOps(this));
        map.put(ExtendedAeMachineCatalog.EX_PATTERN_PROVIDER,
                new ExtendedAeNetworkOps.PatternProviderOps(this, deviceReadings, null));
        map.put(ExtendedAeMachineCatalog.EX_DRIVE, new ExtendedAeNetworkOps.DriveOps(this));
        map.put(ExtendedAeMachineCatalog.EX_INTERFACE,
                new ExtendedAeNetworkOps.InterfaceOps(this, deviceReadings, false));
        map.put(ExtendedAeMachineCatalog.OVERSIZE_INTERFACE,
                new ExtendedAeNetworkOps.InterfaceOps(this, deviceReadings, true));
        map.put(ExtendedAeMachineCatalog.EX_MOLECULAR_ASSEMBLER,
                new ExtendedAeNetworkOps.MolecularAssemblerOps(this, deviceReadings, null));
        map.put(ExtendedAeMachineCatalog.EX_IO_TRANSFER,
                new ExtendedAeNetworkOps.ExCellTransferOps(this, deviceReadings, null));
        map.put(ExtendedAeMachineCatalog.INGREDIENT_BUFFER,
                new ExtendedAeFacilityOps.IngredientBufferOps(deviceReadings));
        map.put(ExtendedAeMachineCatalog.CANER, new ExtendedAeFacilityOps.CanerOps(this, deviceReadings, null));
        map.put(ExtendedAeMachineCatalog.WIRELESS_CONNECT,
                new ExtendedAeFacilityOps.WirelessOps(this, deviceReadings, false, null));
        map.put(ExtendedAeMachineCatalog.WIRELESS_HUB,
                new ExtendedAeFacilityOps.WirelessOps(this, deviceReadings, true, null));
        map.put(ExtendedAeMachineCatalog.ASSEMBLER_MATRIX,
                new ExtendedAeFacilityOps.AssemblerMatrixOps(this, deviceReadings, null));
        return map;
    }

    /** 读写接口本体：包内的物品设置类经它读客户端同步的物品状态。 */
    ExtendedAeReads reads() {
        return reads;
    }

    /** 当前是否开着虚空元件的配置界面。 */
    boolean voidCellMenuOpen() {
        return openVoidCellMenu().isPresent();
    }

    /** 当前虚空元件配置界面里的模式序号；界面没开着给 -1。 */
    int voidCellMenuMode() {
        return openVoidCellMenu().map(ExtendedAeReads.VoidCellMenuView::mode).orElse(-1);
    }

    private Optional<ExtendedAeReads.VoidCellMenuView> openVoidCellMenu() {
        Player player = currentPlayer();
        return player != null
                ? call("读虚空元件配置界面状态", () -> reads.openVoidCellMenu(player))
                : call("读虚空元件配置界面状态", reads::openVoidCellMenu);
    }

    public boolean isMenuOpen() {
        Player player = currentPlayer();
        return player != null
                ? call("检查 ExtendedAE 界面是否打开", () -> reads.isMenuOpen(player))
                : call("检查 ExtendedAE 界面是否打开", reads::isMenuOpen);
    }

    public List<Integer> enabledMenuSlotsOf(String semanticId) {
        Player player = currentPlayer();
        return player != null
                ? call("按语义查 ExtendedAE 启用槽位", () -> reads.enabledSlotsOf(player, semanticId))
                : call("按语义查 ExtendedAE 启用槽位", () -> reads.enabledSlotsOf(semanticId));
    }

    public List<Integer> allMenuSlotsOf(String semanticId) {
        Player player = currentPlayer();
        return player != null
                ? call("按语义查 ExtendedAE 全部槽位", () -> reads.allSlotsOf(player, semanticId))
                : call("按语义查 ExtendedAE 全部槽位", () -> reads.allSlotsOf(semanticId));
    }

    public boolean sendConfigButton(String settingName, boolean backwards) {
        Player player = currentPlayer();
        return player != null
                ? call("发送 AE2 配置按钮包", () -> reads.sendConfigButton(player, settingName, backwards))
                : call("发送 AE2 配置按钮包", () -> reads.sendConfigButton(settingName, backwards));
    }

    public boolean sendGenericAction(String action, Object... args) {
        Player player = currentPlayer();
        return player != null
                ? call("发送 ExtendedAE 通用动作包", () -> reads.sendGenericAction(player, action, args))
                : call("发送 ExtendedAE 通用动作包", () -> reads.sendGenericAction(action, args));
    }

    public boolean sendUpdatePage(int page) {
        Player player = currentPlayer();
        return player != null
                ? call("发送 ExtendedAE 切页包", () -> reads.sendUpdatePage(player, page))
                : call("发送 ExtendedAE 切页包", () -> reads.sendUpdatePage(page));
    }

    public boolean sendEmptyItemToTank(int tankSlotIndex) {
        Player player = currentPlayer();
        return player != null
                ? call("发送储罐倒桶包", () -> reads.sendEmptyItemToTank(player, tankSlotIndex))
                : call("发送储罐倒桶包", () -> reads.sendEmptyItemToTank(tankSlotIndex));
    }

    public boolean openSubMenu(String menuTypeId) {
        Player player = currentPlayer();
        return player != null
                ? call("打开 AE2 子界面", () -> reads.openSubMenu(player, menuTypeId))
                : call("打开 AE2 子界面", () -> reads.openSubMenu(menuTypeId));
    }

    public boolean returnToParentMenu() {
        Player player = currentPlayer();
        return player != null
                ? call("返回 AE2 上级界面", () -> reads.returnToParentMenu(player))
                : call("返回 AE2 上级界面", reads::returnToParentMenu);
    }

    public Optional<Integer> openPriorityMenu() {
        Player player = currentPlayer();
        return player != null
                ? call("读优先级子界面数值", () -> reads.openPriorityMenu(player))
                : call("读优先级子界面数值", reads::openPriorityMenu);
    }

    public boolean sendSetPriority(int priority) {
        Player player = currentPlayer();
        return player != null
                ? call("写入优先级子界面数值", () -> reads.sendSetPriority(player, priority))
                : call("写入优先级子界面数值", () -> reads.sendSetPriority(priority));
    }

    public Optional<ExtendedAeReads.CrystalAssemblerView> crystalAssemblerAt(Level level, BlockPos at) {
        return call("读水晶组装器状态", () -> reads.crystalAssemblerAt(level, at));
    }

    public Optional<ExtendedAeReads.CircuitCutterView> circuitCutterAt(Level level, BlockPos at) {
        return call("读电路切片器状态", () -> reads.circuitCutterAt(level, at));
    }

    public Optional<ExtendedAeReads.ExInscriberView> exInscriberAt(Level level, BlockPos at) {
        return call("读扩展压印器状态", () -> reads.exInscriberAt(level, at));
    }

    public Optional<ExtendedAeReads.ExChargerView> exChargerAt(Level level, BlockPos at) {
        return call("读扩展充能器状态", () -> reads.exChargerAt(level, at));
    }

    public Optional<ExtendedAeReads.ChargerRecipeView> chargerRecipeForOutput(Level level, String outputItemId) {
        return call("查充能配方", () -> reads.chargerRecipeForOutput(level, outputItemId));
    }

    public Optional<ExtendedAeReads.ItemPowerView> itemPower(ItemStack stack) {
        return call("读带电物品电量", () -> reads.itemPower(stack));
    }

    public Optional<ExtendedAeReads.CrystalFixerView> crystalFixerAt(Level level, BlockPos at) {
        return call("读水晶修复器状态", () -> reads.crystalFixerAt(level, at));
    }

    public Optional<ExtendedAeReads.ExDriveView> exDriveAt(Level level, BlockPos at) {
        return call("读 ME 扩展驱动器槽位", () -> reads.exDriveAt(level, at));
    }

    public Optional<ExtendedAeReads.NetworkDeviceView> exMolecularAssemblerAt(Level level, BlockPos at) {
        return call("读扩展分子组装室状态", () -> reads.exMolecularAssemblerAt(level, at));
    }

    public Optional<ExtendedAeReads.CanerView> canerAt(Level level, BlockPos at) {
        return call("读 ME 装罐机状态", () -> reads.canerAt(level, at));
    }

    public Optional<ExtendedAeReads.MatrixView> matrixBlockAt(Level level, BlockPos at) {
        return call("读组装矩阵方块状态", () -> reads.matrixBlockAt(level, at));
    }

    public Optional<ExtendedAeReads.NetworkDeviceView> networkDeviceAt(Level level, BlockPos at) {
        return call("读扩展 ME 网络设备状态", () -> reads.networkDeviceAt(level, at));
    }

    public Optional<ExtendedAeReads.CrystalAssemblerMenuView> openCrystalAssemblerMenu() {
        Player player = currentPlayer();
        return player != null
                ? call("读水晶组装器界面状态", () -> reads.openCrystalAssemblerMenu(player))
                : call("读水晶组装器界面状态", reads::openCrystalAssemblerMenu);
    }

    public Optional<ExtendedAeReads.CircuitCutterMenuView> openCircuitCutterMenu() {
        Player player = currentPlayer();
        return player != null
                ? call("读电路切片器界面状态", () -> reads.openCircuitCutterMenu(player))
                : call("读电路切片器界面状态", reads::openCircuitCutterMenu);
    }

    public Optional<ExtendedAeReads.ExInscriberMenuView> openExInscriberMenu() {
        Player player = currentPlayer();
        return player != null
                ? call("读扩展压印器界面状态", () -> reads.openExInscriberMenu(player))
                : call("读扩展压印器界面状态", reads::openExInscriberMenu);
    }

    public Optional<ExtendedAeReads.PatternProviderMenuView> openPatternProviderMenu() {
        Player player = currentPlayer();
        return player != null
                ? call("读扩展样板供应器界面状态", () -> reads.openPatternProviderMenu(player))
                : call("读扩展样板供应器界面状态", reads::openPatternProviderMenu);
    }

    public Optional<ExtendedAeReads.CellTransferMenuView> openExCellTransferMenu() {
        Player player = currentPlayer();
        return player != null
                ? call("读 ME 扩展 IO 传输站界面状态", () -> reads.openExCellTransferMenu(player))
                : call("读 ME 扩展 IO 传输站界面状态", reads::openExCellTransferMenu);
    }

    public Optional<ExtendedAeReads.CanerMenuView> openCanerMenu() {
        Player player = currentPlayer();
        return player != null
                ? call("读 ME 装罐机界面状态", () -> reads.openCanerMenu(player))
                : call("读 ME 装罐机界面状态", reads::openCanerMenu);
    }

    public Optional<ExtendedAeReads.WirelessHubMenuView> openWirelessHubMenu() {
        Player player = currentPlayer();
        return player != null
                ? call("读 ME 无线集线器界面状态", () -> reads.openWirelessHubMenu(player))
                : call("读 ME 无线集线器界面状态", reads::openWirelessHubMenu);
    }

    public boolean isAssemblerMatrixMenuOpen() {
        Player player = currentPlayer();
        return player != null
                ? call("检查组装矩阵界面是否打开", () -> reads.isAssemblerMatrixMenuOpen(player))
                : call("检查组装矩阵界面是否打开", reads::isAssemblerMatrixMenuOpen);
    }

    private Player currentPlayer() {
        PlayerContext ctx = activeContext.get();
        return ctx == null ? null : ctx.player();
    }
}
