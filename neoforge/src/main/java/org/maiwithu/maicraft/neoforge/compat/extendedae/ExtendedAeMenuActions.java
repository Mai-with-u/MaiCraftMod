// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.neoforge.compat.extendedae;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Consumer;

import appeng.api.config.FullnessMode;
import appeng.api.config.LockCraftingMode;
import appeng.api.config.OperationMode;
import appeng.api.config.Setting;
import appeng.api.config.Settings;
import appeng.api.config.YesNo;
import appeng.api.stacks.AEFluidKey;
import appeng.api.stacks.GenericStack;
import appeng.core.network.ServerboundPacket;
import appeng.core.network.serverbound.ConfigButtonPacket;
import appeng.core.network.serverbound.InventoryActionPacket;
import appeng.core.network.serverbound.SwitchGuisPacket;
import appeng.helpers.InventoryAction;
import appeng.menu.AEBaseMenu;
import appeng.menu.ISubMenu;
import appeng.menu.SlotSemantic;
import appeng.menu.SlotSemantics;
import appeng.menu.implementations.PatternProviderMenu;
import appeng.menu.implementations.PriorityMenu;
import appeng.menu.slot.AppEngSlot;
import com.glodblock.github.extendedae.api.CanerMode;
import com.glodblock.github.extendedae.api.VoidMode;
import com.glodblock.github.extendedae.common.me.wireless.WirelessStatus;
import com.glodblock.github.extendedae.container.ContainerAssemblerMatrix;
import com.glodblock.github.extendedae.container.ContainerCaner;
import com.glodblock.github.extendedae.container.ContainerCircuitCutter;
import com.glodblock.github.extendedae.container.ContainerCrystalAssembler;
import com.glodblock.github.extendedae.container.ContainerExIOPort;
import com.glodblock.github.extendedae.container.ContainerExInscriber;
import com.glodblock.github.extendedae.container.ContainerVoidCell;
import com.glodblock.github.extendedae.container.ContainerWirelessHub;
import com.glodblock.github.extendedae.network.EAENetworkHandler;
import com.glodblock.github.extendedae.network.packet.CEAEGenericPacket;
import com.glodblock.github.extendedae.network.packet.CUpdatePage;
import com.glodblock.github.glodium.network.packet.sync.IActionHolder;
import com.glodblock.github.glodium.network.packet.sync.Paras;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.network.PacketDistributor;

import org.maiwithu.maicraft.compat.extendedae.ExtendedAeReads;

/**
 * ExtendedAE 菜单槽位语义查询、界面同步字段读取与双端动作派发的 NeoForge 实现：
 * 全部通过公开方法、公开同步字段与公开网络包交互，绝不使用反射。
 * 纯服务端角色传入 {@link ServerPlayer} 时直接调用模组公开的服务端包处理或动作表入口，客户端维持原网络发包逻辑不变。
 */
public final class ExtendedAeMenuActions {

    private static final long CRYSTAL_ASSEMBLER_TANK_CAP = 16000L;

    public boolean isMenuOpen() { return isMenuOpen(null); }

    public boolean isMenuOpen(Player player) {
        return openAeMenu(player) != null;
    }

    // 仅返回 AppEngSlot.isSlotEnabled() 为真的槽位编号，使分页界面只暴露当前启用页的槽位。
    public List<Integer> enabledSlotsOf(String semanticId) { return enabledSlotsOf(null, semanticId); }

    public List<Integer> enabledSlotsOf(Player player, String semanticId) {
        return slotsOf(player, semanticId, true);
    }

    public List<Integer> allSlotsOf(String semanticId) { return allSlotsOf(null, semanticId); }

    public List<Integer> allSlotsOf(Player player, String semanticId) {
        return slotsOf(player, semanticId, false);
    }

    private List<Integer> slotsOf(Player player, String semanticId, boolean enabledOnly) {
        if (semanticId == null || semanticId.isEmpty()) return List.of();
        AEBaseMenu menu = openAeMenu(player);
        if (menu == null) return List.of();
        SlotSemantic semantic = SlotSemantics.get(semanticId);
        if (semantic == null) return List.of();
        List<Slot> slots = menu.getSlots(semantic);
        if (slots.isEmpty()) return List.of();
        List<Integer> indices = new ArrayList<>(slots.size());
        for (Slot slot : slots) {
            if (enabledOnly && slot instanceof AppEngSlot aeSlot && !aeSlot.isSlotEnabled()) continue;
            indices.add(slot.index);
        }
        return List.copyOf(indices);
    }

    public boolean sendConfigButton(String settingName, boolean backwards) {
        return sendConfigButton(null, settingName, backwards);
    }

    public boolean sendConfigButton(Player player, String settingName, boolean backwards) {
        Player target = resolvePlayer(player);
        if (target == null || settingName == null || settingName.isEmpty() || openAeMenu(target) == null) return false;
        Setting<?> setting;
        try {
            setting = Settings.getOrThrow(settingName);
        } catch (IllegalArgumentException unknown) {
            return false;
        }
        return dispatchAe2Packet(target, new ConfigButtonPacket(setting, backwards));
    }

    public boolean sendGenericAction(String action, Object... args) {
        return sendGenericAction(null, action, args);
    }

    public boolean sendGenericAction(Player player, String action, Object... args) {
        Player target = resolvePlayer(player);
        if (target == null || action == null || action.isEmpty() || openAeMenu(target) == null) return false;
        Object[] safeArgs = args == null ? new Object[0] : args;
        // 服务端直接查菜单公开的 IActionHolder 动作表并执行，与 CEAEGenericPacket 服务端处理逻辑一致。
        if (target instanceof ServerPlayer) {
            if (!(target.containerMenu instanceof IActionHolder holder)) return false;
            Consumer<Paras> handler = holder.getActionMap().get(action);
            if (handler == null) return false;
            handler.accept(new Paras(safeArgs));
            return true;
        }
        if (target.level().isClientSide) {
            EAENetworkHandler.INSTANCE.sendToServer(new CEAEGenericPacket(action, safeArgs));
            return true;
        }
        return false;
    }

    public boolean sendUpdatePage(int page) { return sendUpdatePage(null, page); }

    public boolean sendUpdatePage(Player player, int page) {
        Player target = resolvePlayer(player);
        if (target == null || openAeMenu(target) == null) return false;
        // 服务端直调 CUpdatePage.onMessage 并同步切换扩展压印器当前启用页的槽位。
        if (target instanceof ServerPlayer serverPlayer) {
            new CUpdatePage(page).onMessage(serverPlayer);
            if (serverPlayer.containerMenu instanceof ContainerExInscriber inscriber) {
                inscriber.showPage();
            }
            return true;
        }
        if (target.level().isClientSide) {
            EAENetworkHandler.INSTANCE.sendToServer(new CUpdatePage(page));
            return true;
        }
        return false;
    }

    // 水晶组装器储罐倒桶走 AE2 原生 InventoryActionPacket(EMPTY_ITEM, tankSlotIndex, 0)。
    public boolean sendEmptyItemToTank(int tankSlotIndex) { return sendEmptyItemToTank(null, tankSlotIndex); }

    public boolean sendEmptyItemToTank(Player player, int tankSlotIndex) {
        Player target = resolvePlayer(player);
        AEBaseMenu menu = openAeMenu(target);
        if (target == null || menu == null || tankSlotIndex < 0 || tankSlotIndex >= menu.slots.size()) return false;
        return dispatchAe2Packet(target, new InventoryActionPacket(InventoryAction.EMPTY_ITEM, tankSlotIndex, 0));
    }

    public boolean openSubMenu(String menuTypeId) { return openSubMenu(null, menuTypeId); }

    public boolean openSubMenu(Player player, String menuTypeId) {
        Player target = resolvePlayer(player);
        if (target == null || menuTypeId == null || menuTypeId.isEmpty() || openAeMenu(target) == null) return false;
        ResourceLocation key = ResourceLocation.tryParse(menuTypeId);
        if (key == null) return false;
        Optional<MenuType<?>> found = BuiltInRegistries.MENU.getOptional(key);
        if (found.isEmpty()) return false;
        @SuppressWarnings("unchecked")
        MenuType<? extends ISubMenu> sub = (MenuType<? extends ISubMenu>) found.get();
        return dispatchAe2Packet(target, SwitchGuisPacket.openSubMenu(sub));
    }

    public boolean returnToParentMenu() { return returnToParentMenu(null); }

    public boolean returnToParentMenu(Player player) {
        Player target = resolvePlayer(player);
        AEBaseMenu menu = openAeMenu(target);
        if (target == null || !(menu instanceof ISubMenu)) return false;
        return dispatchAe2Packet(target, SwitchGuisPacket.returnToParentMenu());
    }

    public Optional<Integer> openPriorityMenu() { return openPriorityMenu(null); }

    public Optional<Integer> openPriorityMenu(Player player) {
        if (!(openRawMenu(player) instanceof PriorityMenu menu)) return Optional.empty();
        syncIfServer(player, menu);
        return Optional.of(menu.getPriorityValue());
    }

    public boolean sendSetPriority(int priority) { return sendSetPriority(null, priority); }

    public boolean sendSetPriority(Player player, int priority) {
        if (!(openRawMenu(player) instanceof PriorityMenu menu)) return false;
        menu.setPriority(priority);
        return true;
    }

    public Optional<ExtendedAeReads.CrystalAssemblerMenuView> openCrystalAssemblerMenu() {
        return openCrystalAssemblerMenu(null);
    }

    public Optional<ExtendedAeReads.CrystalAssemblerMenuView> openCrystalAssemblerMenu(Player player) {
        if (!(openRawMenu(player) instanceof ContainerCrystalAssembler menu)) return Optional.empty();
        syncIfServer(player, menu);
        // 客户端 processingTime 构造初始为 -1，服务端首个同步包到达后才会变为非负；服务端经 broadcastChanges 已立刻就绪。
        if (menu.getCurrentProgress() < 0) return Optional.empty();
        int tankSlotIndex = -1;
        String tankFluidId = "";
        long tankAmount = 0L;
        for (Slot slot : menu.slots) {
            if (menu.isTank(slot)) {
                tankSlotIndex = slot.index;
                GenericStack unwrapped = GenericStack.unwrapItemStack(slot.getItem());
                if (unwrapped != null && unwrapped.what() instanceof AEFluidKey fluidKey) {
                    tankFluidId = fluidKey.getId().toString();
                    tankAmount = unwrapped.amount();
                }
                break;
            }
        }
        List<String> sides = directionNames(menu.getOutputSides());
        return Optional.of(new ExtendedAeReads.CrystalAssemblerMenuView(
                menu.getCurrentProgress(), menu.getMaxProgress(), yesNoName(menu.getAutoExport()),
                sides, tankSlotIndex, tankFluidId, tankAmount, CRYSTAL_ASSEMBLER_TANK_CAP, upgradeIds(menu)));
    }

    public Optional<ExtendedAeReads.CircuitCutterMenuView> openCircuitCutterMenu() {
        return openCircuitCutterMenu(null);
    }

    public Optional<ExtendedAeReads.CircuitCutterMenuView> openCircuitCutterMenu(Player player) {
        if (!(openRawMenu(player) instanceof ContainerCircuitCutter menu)) return Optional.empty();
        syncIfServer(player, menu);
        if (menu.getCurrentProgress() < 0) return Optional.empty();
        return Optional.of(new ExtendedAeReads.CircuitCutterMenuView(
                menu.getCurrentProgress(), menu.getMaxProgress(), yesNoName(menu.getAutoExport()),
                directionNames(menu.getOutputSides()), upgradeIds(menu)));
    }

    public Optional<ExtendedAeReads.ExInscriberMenuView> openExInscriberMenu() {
        return openExInscriberMenu(null);
    }

    public Optional<ExtendedAeReads.ExInscriberMenuView> openExInscriberMenu(Player player) {
        if (!(openRawMenu(player) instanceof ContainerExInscriber menu)) return Optional.empty();
        syncIfServer(player, menu);
        if (menu.getMaxProgress() < 0) return Optional.empty();
        int page = menu.getPage();
        boolean enabled = areInscriberPageSlotsEnabled(menu, page);
        return Optional.of(new ExtendedAeReads.ExInscriberMenuView(
                page, yesNoName(menu.getSeparateSides()), yesNoName(menu.getAutoExport()),
                menu.getStackMode(), menu.getCurrentProgress(), menu.getMaxProgress(),
                upgradeIds(menu), enabled));
    }

    public Optional<ExtendedAeReads.PatternProviderMenuView> openPatternProviderMenu() {
        return openPatternProviderMenu(null);
    }

    public Optional<ExtendedAeReads.PatternProviderMenuView> openPatternProviderMenu(Player player) {
        if (!(openRawMenu(player) instanceof PatternProviderMenu menu)) return Optional.empty();
        syncIfServer(player, menu);
        return Optional.of(new ExtendedAeReads.PatternProviderMenuView(
                yesNoName(menu.getBlockingMode()),
                lockModeName(menu.getLockCraftingMode()),
                yesNoName(menu.getShowInAccessTerminal())));
    }

    public Optional<ExtendedAeReads.CellTransferMenuView> openExCellTransferMenu() {
        return openExCellTransferMenu(null);
    }

    public Optional<ExtendedAeReads.CellTransferMenuView> openExCellTransferMenu(Player player) {
        if (!(openRawMenu(player) instanceof ContainerExIOPort menu)) return Optional.empty();
        syncIfServer(player, menu);
        return Optional.of(new ExtendedAeReads.CellTransferMenuView(
                fullnessName(menu.getFullMode()), operationName(menu.getOperationMode()), upgradeIds(menu)));
    }

    public Optional<ExtendedAeReads.CanerMenuView> openCanerMenu() { return openCanerMenu(null); }

    public Optional<ExtendedAeReads.CanerMenuView> openCanerMenu(Player player) {
        if (!(openRawMenu(player) instanceof ContainerCaner menu)) return Optional.empty();
        syncIfServer(player, menu);
        CanerMode mode = menu.getMode();
        String name = mode == null ? "fill" : mode.name().toLowerCase(Locale.ROOT);
        return Optional.of(new ExtendedAeReads.CanerMenuView(name));
    }

    public Optional<ExtendedAeReads.WirelessHubMenuView> openWirelessHubMenu() {
        return openWirelessHubMenu(null);
    }

    public Optional<ExtendedAeReads.WirelessHubMenuView> openWirelessHubMenu(Player player) {
        if (!(openRawMenu(player) instanceof ContainerWirelessHub menu)) return Optional.empty();
        syncIfServer(player, menu);
        List<ExtendedAeReads.HubLinkView> links = new ArrayList<>(ExtendedAeReads.WIRELESS_HUB_SLOTS);
        for (int i = 0; i < ExtendedAeReads.WIRELESS_HUB_SLOTS; i++) {
            WirelessStatus status = menu.getStatus(i);
            String statusName = status == null ? "unconnected" : status.name().toLowerCase(Locale.ROOT);
            BlockPos remote = menu.getRemotePosition(i);
            String posText = remote == null || status == WirelessStatus.UNCONNECTED ? "" : remote.toShortString();
            links.add(new ExtendedAeReads.HubLinkView(i, statusName, posText, menu.getRemoteChannel(i)));
        }
        return Optional.of(new ExtendedAeReads.WirelessHubMenuView(
                menu.powerUse, menu.usedChannel, menu.maxChannel, links));
    }

    public boolean isAssemblerMatrixMenuOpen() { return isAssemblerMatrixMenuOpen(null); }

    public boolean isAssemblerMatrixMenuOpen(Player player) {
        return openRawMenu(player) instanceof ContainerAssemblerMatrix;
    }

    public Optional<ExtendedAeReads.VoidCellMenuView> openVoidCellMenu() { return openVoidCellMenu(null); }

    public Optional<ExtendedAeReads.VoidCellMenuView> openVoidCellMenu(Player player) {
        if (!(openRawMenu(player) instanceof ContainerVoidCell menu)) return Optional.empty();
        syncIfServer(player, menu);
        // mode 序号由广播从物品 VOID_MODE 组件刷新，0 只销毁、1 攒物质球、2 攒奇点。
        VoidMode mode = VoidMode.values()[Math.floorMod(menu.mode, VoidMode.values().length)];
        return Optional.of(new ExtendedAeReads.VoidCellMenuView(mode.ordinal(), mode.name().toLowerCase(Locale.ROOT)));
    }

    // 统一双端 AE2 上行包派发：服务端角色直调公开服务端处理入口，客户端维持原发包路径。
    private static boolean dispatchAe2Packet(Player player, ServerboundPacket packet) {
        if (player instanceof ServerPlayer serverPlayer) {
            packet.handleOnServer(serverPlayer);
            return true;
        }
        if (player.level().isClientSide) {
            PacketDistributor.sendToServer(packet);
            return true;
        }
        return false;
    }

    // 服务端读取刚打开的菜单前先刷新 @GuiSync 同步字段，避免初始值 -1 阻挡读取。
    private static void syncIfServer(Player player, AbstractContainerMenu menu) {
        Player target = resolvePlayer(player);
        if (target instanceof ServerPlayer) {
            menu.broadcastChanges();
        }
    }

    private static boolean areInscriberPageSlotsEnabled(ContainerExInscriber menu, int page) {
        String[] semantics = switch (Math.max(0, Math.min(3, page))) {
            case 1 -> new String[]{"EX_1", "EX_4", "EX_7", "EX_10"};
            case 2 -> new String[]{"EX_2", "EX_5", "EX_8", "EX_11"};
            case 3 -> new String[]{"EX_3", "EX_6", "EX_9", "EX_12"};
            default -> new String[]{"INSCRIBER_PLATE_TOP", "INSCRIBER_PLATE_BOTTOM",
                    "MACHINE_INPUT", "MACHINE_OUTPUT"};
        };
        for (String id : semantics) {
            SlotSemantic sem = SlotSemantics.get(id);
            if (sem == null) return false;
            List<Slot> slots = menu.getSlots(sem);
            if (slots.isEmpty()) return false;
            if (slots.getFirst() instanceof AppEngSlot ae && !ae.isSlotEnabled()) return false;
        }
        return true;
    }

    private static AEBaseMenu openAeMenu(Player player) {
        AbstractContainerMenu raw = openRawMenu(player);
        return raw instanceof AEBaseMenu menu ? menu : null;
    }

    private static AbstractContainerMenu openRawMenu(Player player) {
        Player target = resolvePlayer(player);
        return target == null ? null : target.containerMenu;
    }

    private static Player resolvePlayer(Player explicit) {
        if (explicit != null) return explicit;
        return FMLEnvironment.dist.isClient() ? ExtendedAeClientOnly.currentPlayer() : null;
    }

    private static List<String> upgradeIds(AEBaseMenu menu) {
        List<Slot> slots = menu.getSlots(SlotSemantics.UPGRADE);
        List<String> list = new ArrayList<>(slots.size());
        for (Slot slot : slots) {
            ItemStack stack = slot.getItem();
            list.add(stack.isEmpty() ? "empty" : BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
        }
        return List.copyOf(list);
    }

    private static List<String> directionNames(List<Direction> dirs) {
        if (dirs == null || dirs.isEmpty()) return List.of();
        List<String> names = new ArrayList<>(dirs.size());
        for (Direction dir : dirs) {
            if (dir != null) names.add(dir.getSerializedName());
        }
        return List.copyOf(names);
    }

    private static String yesNoName(YesNo v) { return v == YesNo.YES ? "yes" : "no"; }

    private static String lockModeName(LockCraftingMode mode) {
        if (mode == null) return "none";
        return switch (mode) {
            case NONE -> "none";
            case LOCK_UNTIL_PULSE -> "until_pulse";
            case LOCK_WHILE_HIGH -> "while_high";
            case LOCK_WHILE_LOW -> "while_low";
            case LOCK_UNTIL_RESULT -> "until_result";
        };
    }

    private static String fullnessName(FullnessMode mode) {
        if (mode == null) return "empty";
        return switch (mode) {
            case EMPTY -> "empty";
            case HALF -> "half";
            case FULL -> "full";
        };
    }

    private static String operationName(OperationMode mode) {
        if (mode == null) return "empty";
        return mode == OperationMode.FILL ? "fill" : "empty";
    }
}
