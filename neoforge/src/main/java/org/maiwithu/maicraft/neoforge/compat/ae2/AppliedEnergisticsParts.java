// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.neoforge.compat.ae2;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;

import appeng.api.behaviors.ContainerItemStrategies;
import appeng.api.config.FuzzyMode;
import appeng.api.config.YesNo;
import appeng.api.features.P2PTunnelAttunement;
import appeng.api.ids.AEComponents;
import appeng.api.implementations.items.IMemoryCard;
import appeng.api.parts.IPart;
import appeng.api.parts.IPartHost;
import appeng.api.stacks.AEFluidKey;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.AEKeyType;
import appeng.api.stacks.AEKeyTypes;
import appeng.api.stacks.GenericStack;
import appeng.api.storage.StorageCells;
import appeng.api.storage.cells.IBasicCellItem;
import appeng.core.definitions.AEItems;
import appeng.menu.AEBaseMenu;
import appeng.menu.SlotSemantic;
import appeng.menu.SlotSemantics;
import appeng.menu.implementations.CellWorkbenchMenu;
import appeng.menu.implementations.EnergyLevelEmitterMenu;
import appeng.menu.implementations.FormationPlaneMenu;
import appeng.menu.implementations.IOBusMenu;
import appeng.menu.implementations.IOPortMenu;
import appeng.menu.implementations.PriorityMenu;
import appeng.menu.implementations.SetStockAmountMenu;
import appeng.menu.implementations.StorageBusMenu;
import appeng.menu.implementations.StorageLevelEmitterMenu;
import appeng.menu.implementations.UpgradeableMenu;
import appeng.menu.implementations.WirelessAccessPointMenu;
import appeng.menu.interfaces.KeyTypeSelectionMenu;
import appeng.menu.slot.AppEngSlot;
import appeng.parts.BusCollisionHelper;
import appeng.parts.p2p.P2PTunnelPart;
import appeng.parts.reporting.AbstractMonitorPart;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.AABB;

import org.maiwithu.maicraft.compat.ExternalKeyWrappers;
import org.maiwithu.maicraft.compat.ae2.part.Ae2PartControl;

/**
 * AE2 线缆部件、元件工作台、ME IO 传输站与无线访问点的 NeoForge 客户端读写实现。
 *
 * <p>全部直接调用 AE2 公开接口与公开数据包，不使用反射，也不直接引用附属模组类；
 * 扩展介质键（如应用机械化学品）通过 {@link ExternalKeyWrappers} 与 AE2 公开的 {@link AEKeyTypes} 按需配合。
 */
public final class AppliedEnergisticsParts implements Ae2PartControl {

    private static final String CHEMICAL_KEY_TYPE_ID = "appmek:chemical";
    private static final String CHEMICAL_PREFIX = "chemical:";

    private final ExternalKeyWrappers externalKeys;

    /** 兼容未注入外部扩展键表的旧构造。 */
    public AppliedEnergisticsParts() {
        this(ExternalKeyWrappers.NONE);
    }

    public AppliedEnergisticsParts(ExternalKeyWrappers externalKeys) {
        this.externalKeys = Objects.requireNonNull(externalKeys, "externalKeys");
    }

    // 按部件自身报告的碰撞形状拼出世界坐标下的交互包围盒，避免右键误点中心线缆或邻面部件。
    @Override public Optional<AABB> partBox(Level level, BlockPos host, Direction side) {
        if (level == null || host == null || side == null || !level.isLoaded(host)) return Optional.empty();
        BlockEntity entity = level.getBlockEntity(host);
        if (!(entity instanceof IPartHost partHost)) return Optional.empty();
        IPart part = partHost.getPart(side);
        if (part == null) return Optional.empty();
        List<AABB> boxes = new ArrayList<>();
        part.getBoxes(new BusCollisionHelper(boxes, side, true));
        if (boxes.isEmpty()) return Optional.empty();
        AABB union = boxes.getFirst();
        for (AABB box : boxes) {
            union = union.minmax(box);
        }
        return Optional.of(union.move(host));
    }

    // 读取部件实时状态：监视器（全状态）与 P2P 通道（仅频率）。
    @Override public Optional<ClientPartReading> readClientPart(Level level, BlockPos host, Direction side) {
        if (level == null || host == null || side == null || !level.isLoaded(host)) return Optional.empty();
        BlockEntity entity = level.getBlockEntity(host);
        if (!(entity instanceof IPartHost partHost)) return Optional.empty();
        IPart part = partHost.getPart(side);
        if (part instanceof AbstractMonitorPart monitor) {
            AEKey displayed = monitor.getDisplayed();
            String id = formatMonitorDisplayed(displayed);
            return Optional.of(ClientPartReading.monitor(id, monitor.getAmount(), monitor.canCraft(),
                    monitor.isLocked()));
        }
        if (part instanceof P2PTunnelPart<?> tunnel) {
            return Optional.of(ClientPartReading.p2p(Short.toUnsignedInt(tunnel.getFrequency())));
        }
        return Optional.empty();
    }

    // 汇总当前打开的 AE2 菜单里全部同步设置、子菜单数值与各语义槽位，彻底避免硬编码槽位索引。
    @Override public Optional<OpenMenuSnapshot> readOpenMenu() {
        return readOpenMenu(null);
    }

    @Override public Optional<OpenMenuSnapshot> readOpenMenu(Player player) {
        Player target = AppliedEnergisticsPackets.resolvePlayer(player);
        AEBaseMenu menu = openMenu(target);
        if (menu == null) return Optional.empty();
        // 服务端读取菜单前先刷新同步字段，保证 @GuiSync 数值与设置实时可见。
        if (target instanceof ServerPlayer) menu.broadcastChanges();
        String typeId = menuTypeIdOf(menu);
        Map<String, String> settings = new LinkedHashMap<>();
        Map<String, Boolean> keyTypes = new LinkedHashMap<>();
        String connectedTo = null;
        OptionalLong reporting = OptionalLong.empty();
        OptionalInt priority = OptionalInt.empty();
        OptionalInt stockInitial = OptionalInt.empty();
        OptionalInt stockMax = OptionalInt.empty();
        boolean hasRedstoneCard = false;
        OptionalInt wirelessBoosters = OptionalInt.empty();

        if (menu instanceof UpgradeableMenu<?> upgradeable) {
            readUpgradeableSettings(upgradeable, settings);
            hasRedstoneCard = upgradeable.hasUpgrade(AEItems.REDSTONE_CARD);
        }
        if (menu instanceof KeyTypeSelectionMenu keyMenu) {
            readKeyTypes(keyMenu, keyTypes);
        }
        if (menu instanceof StorageBusMenu storageBus) {
            putEnum(settings, "access", storageBus.getReadWriteMode());
            putEnum(settings, "storage_filter", storageBus.getStorageFilter());
            putEnum(settings, "filter_on_extract", storageBus.getFilterOnExtract());
            Component desc = storageBus.getConnectedTo();
            connectedTo = desc == null ? null : desc.getString();
        }
        if (menu instanceof FormationPlaneMenu plane) {
            YesNo place = plane.getPlaceMode();
            if (place != null) settings.put("place_mode", place == YesNo.YES ? "block" : "drop");
        }
        if (menu instanceof StorageLevelEmitterMenu emitter) {
            reporting = OptionalLong.of(emitter.getCurrentValue());
            putEnum(settings, "craft_via_redstone", emitter.getCraftingMode());
        }
        if (menu instanceof EnergyLevelEmitterMenu energyEmitter) {
            reporting = OptionalLong.of(energyEmitter.getReportingValue());
        }
        if (menu instanceof PriorityMenu priorityMenu) {
            priority = OptionalInt.of(priorityMenu.getPriorityValue());
        }
        if (menu instanceof SetStockAmountMenu stockMenu) {
            stockInitial = OptionalInt.of(stockMenu.getInitialAmount());
            stockMax = OptionalInt.of(stockMenu.getMaxAmount());
        }
        if (menu instanceof CellWorkbenchMenu workbench) {
            putEnum(settings, "copy_mode", workbench.getCopyMode());
            putEnum(settings, "fuzzy_mode", workbench.getFuzzyMode());
        }
        if (menu instanceof IOPortMenu transfer) {
            putEnum(settings, "operation_mode", transfer.getOperationMode());
            putEnum(settings, "fullness_mode", transfer.getFullMode());
        }
        List<MenuSlotEntry> storageSlots = readSemanticSlots(menu, SlotSemantics.STORAGE, false);
        if (menu instanceof WirelessAccessPointMenu) {
            int boosters = storageSlots.isEmpty() || storageSlots.getFirst().isEmpty()
                    ? 0 : (int) storageSlots.getFirst().count();
            wirelessBoosters = OptionalInt.of(boosters);
        }
        return Optional.of(new OpenMenuSnapshot(
                typeId, settings, keyTypes, connectedTo, reporting, priority, stockInitial, stockMax,
                hasRedstoneCard, wirelessBoosters,
                readSemanticSlots(menu, SlotSemantics.CONFIG, true),
                readSemanticSlots(menu, SlotSemantics.UPGRADE, false),
                storageSlots,
                readSemanticSlots(menu, SlotSemantics.STORAGE_CELL, false),
                readSemanticSlots(menu, SlotSemantics.MACHINE_INPUT, false),
                readSemanticSlots(menu, SlotSemantics.MACHINE_OUTPUT, false)));
    }

    // 输入总线切换导入物品/流体/化学品类型：经 AE2 公开接口与 AEKeyTypes 查注册通道，未装附属时安全返回 false。
    @Override public boolean selectKeyType(String keyType, boolean enabled) {
        return selectKeyType(null, keyType, enabled);
    }

    @Override public boolean selectKeyType(Player player, String keyType, boolean enabled) {
        if (!(openMenu(player) instanceof IOBusMenu menu)) return false;
        AEKeyType resolved = resolveKeyType(keyType);
        if (resolved == null) return false;
        menu.selectKeyType(resolved, enabled);
        return true;
    }

    private static AEKeyType resolveKeyType(String keyType) {
        String normalized = keyType == null ? "" : keyType.trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "item" -> AEKeyType.items();
            case "fluid" -> AEKeyType.fluids();
            case "chemical" -> findRegisteredKeyType(CHEMICAL_KEY_TYPE_ID);
            default -> null;
        };
    }

    private static AEKeyType findRegisteredKeyType(String typeId) {
        for (AEKeyType candidate : AEKeyTypes.getAll()) {
            if (candidate != null && typeId.equals(candidate.getId().toString())) {
                return candidate;
            }
        }
        return null;
    }

    // 元件工作台模糊模式存在元件组件上，必须走 CellWorkbenchMenu.setCellFuzzyMode（双端原生支持）。
    @Override public boolean setCellWorkbenchFuzzy(String fuzzyMode) {
        return setCellWorkbenchFuzzy(null, fuzzyMode);
    }

    @Override public boolean setCellWorkbenchFuzzy(Player player, String fuzzyMode) {
        if (!(openMenu(player) instanceof CellWorkbenchMenu menu) || fuzzyMode == null) return false;
        FuzzyMode parsed;
        try {
            parsed = FuzzyMode.valueOf(fuzzyMode.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ignored) {
            return false;
        }
        menu.setCellFuzzyMode(parsed);
        return true;
    }

    // 过滤目标支持显式 chemical:<id> 前缀消歧、普通物品、流体，以及裸 ID 未命中物品/流体时的化学品回落包装。
    @Override public Optional<ItemStack> filterStackOf(String targetId) {
        if (targetId == null || targetId.isBlank()) return Optional.empty();
        String trimmed = targetId.trim();
        if (trimmed.equalsIgnoreCase("empty")) return Optional.of(ItemStack.EMPTY);
        if (trimmed.regionMatches(true, 0, CHEMICAL_PREFIX, 0, CHEMICAL_PREFIX.length())) {
            String chemicalId = trimmed.substring(CHEMICAL_PREFIX.length()).trim();
            return externalKeys.wrap(CHEMICAL_KEY_TYPE_ID, chemicalId, 1L);
        }
        ResourceLocation key = ResourceLocation.tryParse(trimmed);
        if (key == null) return Optional.empty();
        Optional<Item> item = BuiltInRegistries.ITEM.getOptional(key);
        if (item.isPresent() && item.get() != Items.AIR) {
            return Optional.of(new ItemStack(item.get()));
        }
        Optional<Fluid> fluid = BuiltInRegistries.FLUID.getOptional(key);
        if (fluid.isPresent() && fluid.get() != Fluids.EMPTY) {
            return Optional.of(GenericStack.wrapInItemStack(AEFluidKey.of(fluid.get()), 1));
        }
        return externalKeys.wrap(CHEMICAL_KEY_TYPE_ID, trimmed, 1L);
    }

    // 调用 AE2 公开的 P2PTunnelAttunement 查这件物品能调谐出哪种 P2P 通道（含应用机械化学品 P2P）。
    @Override public Optional<String> p2pAttunementOf(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return Optional.empty();
        ItemStack tunnel = P2PTunnelAttunement.getTunnelPartByTriggerItem(stack);
        if (tunnel.isEmpty()) return Optional.empty();
        String id = BuiltInRegistries.ITEM.getKey(tunnel.getItem()).toString();
        return switch (id) {
            case "ae2:me_p2p_tunnel" -> Optional.of("me");
            case "ae2:redstone_p2p_tunnel" -> Optional.of("redstone");
            case "ae2:item_p2p_tunnel" -> Optional.of("item");
            case "ae2:fluid_p2p_tunnel" -> Optional.of("fluid");
            case "ae2:fe_p2p_tunnel" -> Optional.of("fe");
            case "ae2:light_p2p_tunnel" -> Optional.of("light");
            case "appmek:chemical_p2p_tunnel" -> Optional.of("chemical");
            default -> Optional.empty();
        };
    }

    // ME IO 传输站可接受任意存储元件与实现 IBasicCellItem 的工具（如物质炮、上色器）。
    @Override public boolean isTransferableCell(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return false;
        return stack.getItem() instanceof IBasicCellItem || StorageCells.isCellHandled(stack);
    }

    @Override public boolean isMemoryCard(ItemStack stack) {
        return stack != null && !stack.isEmpty() && stack.getItem() instanceof IMemoryCard;
    }

    @Override public Optional<String> memoryCardP2pType(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return Optional.empty();
        Item item = stack.get(AEComponents.EXPORTED_P2P_TYPE);
        if (item == null) return Optional.empty();
        return Optional.of(BuiltInRegistries.ITEM.getKey(item).toString());
    }

    @Override public OptionalInt memoryCardP2pFrequency(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return OptionalInt.empty();
        Short freq = stack.get(AEComponents.EXPORTED_P2P_FREQUENCY);
        return freq == null ? OptionalInt.empty() : OptionalInt.of(Short.toUnsignedInt(freq));
    }

    @Override public boolean isMenuType(AbstractContainerMenu menu, String menuTypeId) {
        if (menu == null || menuTypeId == null) return false;
        return menuTypeIdOf(menu).equals(menuTypeId.toLowerCase(Locale.ROOT));
    }

    // 监视器二次右键流体或化学品容器物品时切到内含物：按 AE2 原生 ContainerItemStrategies 核对容器内键，支持 chemical:<id> 消歧。
    @Override public boolean isFluidContainerFor(ItemStack stack, String targetId) {
        if (stack == null || stack.isEmpty() || targetId == null || targetId.isBlank()) return false;
        GenericStack contained = ContainerItemStrategies.getContainedStack(stack);
        if (contained == null) return false;
        String trimmed = targetId.trim();
        if (trimmed.regionMatches(true, 0, CHEMICAL_PREFIX, 0, CHEMICAL_PREFIX.length())) {
            String bareId = trimmed.substring(CHEMICAL_PREFIX.length()).trim();
            return CHEMICAL_KEY_TYPE_ID.equals(contained.what().getType().getId().toString())
                    && contained.what().getId().toString().equals(bareId);
        }
        return contained.what().getId().toString().equals(trimmed);
    }

    private static void readUpgradeableSettings(UpgradeableMenu<?> menu, Map<String, String> settings) {
        putEnum(settings, "redstone_mode", menu.getRedStoneMode());
        putEnum(settings, "fuzzy_mode", menu.getFuzzyMode());
        putEnum(settings, "craft_only", menu.getCraftingMode());
        putEnum(settings, "scheduling_mode", menu.getSchedulingMode());
    }

    private static void readKeyTypes(KeyTypeSelectionMenu menu, Map<String, Boolean> keyTypes) {
        Map<AEKeyType, Boolean> synced = menu.getClientKeyTypeSelection().keyTypes();
        for (Map.Entry<AEKeyType, Boolean> entry : synced.entrySet()) {
            AEKeyType type = entry.getKey();
            Boolean enabled = entry.getValue();
            if (type == null || enabled == null) continue;
            if (type == AEKeyType.items()) {
                keyTypes.put("item", enabled);
            } else if (type == AEKeyType.fluids()) {
                keyTypes.put("fluid", enabled);
            } else if (CHEMICAL_KEY_TYPE_ID.equals(type.getId().toString())) {
                keyTypes.put("chemical", enabled);
            }
        }
    }

    private static List<MenuSlotEntry> readSemanticSlots(AEBaseMenu menu, SlotSemantic semantic, boolean unwrapGeneric) {
        List<Slot> slots = menu.getSlots(semantic);
        if (slots.isEmpty()) return List.of();
        List<MenuSlotEntry> list = new ArrayList<>(slots.size());
        for (int i = 0; i < slots.size(); i++) {
            Slot slot = slots.get(i);
            boolean enabled = !(slot instanceof AppEngSlot aeSlot) || aeSlot.isSlotEnabled();
            ItemStack stack = slot.getItem();
            if (stack.isEmpty()) {
                list.add(new MenuSlotEntry(slot.index, i, enabled, null, 0L, ""));
                continue;
            }
            if (unwrapGeneric) {
                GenericStack generic = GenericStack.fromItemStack(stack);
                if (generic != null) {
                    long count = generic.amount() <= 0 ? 1L : generic.amount();
                    String keyType = keyTypeCategory(generic.what());
                    list.add(new MenuSlotEntry(slot.index, i, enabled, generic.what().getId().toString(), count,
                            keyType));
                    continue;
                }
            }
            String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
            list.add(new MenuSlotEntry(slot.index, i, enabled, id, stack.getCount(), "item"));
        }
        return List.copyOf(list);
    }

    private static String keyTypeCategory(AEKey key) {
        if (key.getType() == AEKeyType.items()) return "item";
        if (key.getType() == AEKeyType.fluids()) return "fluid";
        String typeId = key.getType().getId().toString();
        return CHEMICAL_KEY_TYPE_ID.equals(typeId) ? "chemical" : typeId;
    }

    // 监视器展示应用机械化学品时输出 chemical:<id>，与过滤/备料槽格式对齐并区分同名流体。
    private static String formatMonitorDisplayed(AEKey displayed) {
        if (displayed == null) return null;
        String id = displayed.getId().toString();
        return CHEMICAL_KEY_TYPE_ID.equals(displayed.getType().getId().toString()) ? CHEMICAL_PREFIX + id : id;
    }

    private static void putEnum(Map<String, String> settings, String key, Enum<?> value) {
        if (value != null) {
            settings.put(key, value.name().toLowerCase(Locale.ROOT));
        }
    }

    private static String menuTypeIdOf(AbstractContainerMenu menu) {
        try {
            MenuType<?> type = menu.getType();
            ResourceLocation key = BuiltInRegistries.MENU.getKey(type);
            return key == null ? "" : key.toString().toLowerCase(Locale.ROOT);
        } catch (UnsupportedOperationException ignored) {
            return "";
        }
    }

    private static AEBaseMenu openMenu(Player player) {
        Player target = AppliedEnergisticsPackets.resolvePlayer(player);
        return target != null && target.containerMenu instanceof AEBaseMenu menu ? menu : null;
    }
}
