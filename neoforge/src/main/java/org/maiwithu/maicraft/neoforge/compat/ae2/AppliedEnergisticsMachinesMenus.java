// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.neoforge.compat.ae2;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

import appeng.api.config.CondenserOutput;
import appeng.api.config.CpuSelectionMode;
import appeng.api.config.InscriberInputCapacity;
import appeng.api.config.LockCraftingMode;
import appeng.api.config.ShowPatternProviders;
import appeng.api.config.YesNo;
import appeng.api.crafting.IPatternDetails;
import appeng.api.crafting.PatternDetailsHelper;
import appeng.api.stacks.AEFluidKey;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.GenericStack;
import appeng.core.network.serverbound.FillCraftingGridFromRecipePacket;
import appeng.core.network.serverbound.InventoryActionPacket;
import appeng.core.network.serverbound.QuickMovePatternPacket;
import appeng.helpers.InventoryAction;
import appeng.menu.AEBaseMenu;
import appeng.menu.SlotSemantic;
import appeng.menu.SlotSemantics;
import appeng.menu.implementations.CondenserMenu;
import appeng.menu.implementations.InscriberMenu;
import appeng.menu.implementations.MolecularAssemblerMenu;
import appeng.menu.implementations.PatternAccessTermMenu;
import appeng.menu.implementations.PatternProviderMenu;
import appeng.menu.implementations.PriorityMenu;
import appeng.menu.implementations.VibrationChamberMenu;
import appeng.menu.me.crafting.CraftingCPUMenu;
import appeng.menu.me.crafting.CraftingStatusMenu;
import appeng.menu.me.items.CraftingTermMenu;
import appeng.menu.me.items.PatternEncodingTermMenu;
import appeng.parts.encoding.EncodingMode;
import net.minecraft.core.NonNullList;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.SmithingRecipeInput;
import net.minecraft.world.item.crafting.StonecutterRecipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.fml.loading.FMLEnvironment;

import org.maiwithu.maicraft.compat.ExternalKeyWrappers;
import org.maiwithu.maicraft.compat.ae2.machine.Ae2MachineReads;

/**
 * AE2 工作方块与自动合成菜单的双端读写实现：
 * 全部通过 AE2 公开菜单 getter、@GuiSync 公开字段、公开双端菜单方法与 {@link AppliedEnergisticsPackets} 派发交互，
 * 仅客户端可见的 {@code PatternSlot} 读取经 {@link AppliedEnergisticsClientOnly} 惰性隔离，零反射且专用服类加载安全。
 */
final class AppliedEnergisticsMachinesMenus {

    private static final String CHEMICAL_KEY_TYPE_ID = "appmek:chemical";

    private final ExternalKeyWrappers externalKeys;

    AppliedEnergisticsMachinesMenus() {
        this(ExternalKeyWrappers.NONE);
    }

    AppliedEnergisticsMachinesMenus(ExternalKeyWrappers externalKeys) {
        this.externalKeys = Objects.requireNonNull(externalKeys, "externalKeys");
    }

    Optional<Ae2MachineReads.VibrationMenuView> openVibrationMenu(Player player) {
        if (!(openMenu(player) instanceof VibrationChamberMenu menu)) return Optional.empty();
        syncIfServer(player, menu);
        ItemStack fuel = firstSlotStack(menu, SlotSemantics.MACHINE_INPUT);
        String fuelId = fuel.isEmpty() ? "" : itemId(fuel);
        return Optional.of(new Ae2MachineReads.VibrationMenuView(
                menu.getRemainingBurnTime(), menu.getPowerPerTick(), menu.getFuelEfficiency(),
                fuelId, fuel.getCount(), upgradeIds(menu)));
    }

    Optional<Ae2MachineReads.CondenserMenuView> openCondenserMenu(Player player) {
        if (!(openMenu(player) instanceof CondenserMenu menu)) return Optional.empty();
        syncIfServer(player, menu);
        ItemStack comp = firstSlotStack(menu, SlotSemantics.STORAGE_CELL);
        ItemStack out = firstSlotStack(menu, SlotSemantics.MACHINE_OUTPUT);
        return Optional.of(new Ae2MachineReads.CondenserMenuView(
                condenserModeName(menu.getOutput()),
                menu.storedPower, menu.requiredEnergy,
                comp.isEmpty() ? "" : itemId(comp),
                out.isEmpty() ? "" : itemId(out),
                out.getCount()));
    }

    Optional<Ae2MachineReads.PatternProviderMenuView> openPatternProviderMenu(Player player) {
        if (!(openMenu(player) instanceof PatternProviderMenu menu)) return Optional.empty();
        syncIfServer(player, menu);
        GenericStack unlock = menu.getUnlockStack();
        String unlockText = unlock == null ? "" : unlock.what().getId() + " ×" + unlock.amount();
        return Optional.of(new Ae2MachineReads.PatternProviderMenuView(
                yesNoName(menu.getBlockingMode()),
                lockModeName(menu.getLockCraftingMode()),
                yesNoName(menu.getShowInAccessTerminal()),
                lockModeName(menu.getCraftingLockedReason()),
                unlockText));
    }

    Optional<Integer> openPriorityMenu(Player player) {
        if (!(openMenu(player) instanceof PriorityMenu menu)) return Optional.empty();
        syncIfServer(player, menu);
        return Optional.of(menu.getPriorityValue());
    }

    boolean sendSetPriority(Player player, int priority) {
        if (!(openMenu(player) instanceof PriorityMenu menu)) return false;
        menu.setPriority(priority);
        return true;
    }

    Optional<Ae2MachineReads.AssemblerMenuView> openMolecularAssemblerMenu(Player player) {
        Player target = AppliedEnergisticsPackets.resolvePlayer(player);
        if (target == null || !(target.containerMenu instanceof MolecularAssemblerMenu menu)) return Optional.empty();
        syncIfServer(target, menu);
        ItemStack pat = firstSlotStack(menu, SlotSemantics.ENCODED_PATTERN);
        String outId = "";
        if (!pat.isEmpty() && PatternDetailsHelper.isEncodedPattern(pat)) {
            IPatternDetails decoded = PatternDetailsHelper.decodePattern(pat, target.level());
            if (decoded != null && decoded.getPrimaryOutput() != null) {
                outId = decoded.getPrimaryOutput().what().getId().toString();
            }
        }
        return Optional.of(new Ae2MachineReads.AssemblerMenuView(
                menu.getCurrentProgress(), !pat.isEmpty(), outId, upgradeIds(menu)));
    }

    Optional<Ae2MachineReads.InscriberMenuView> openInscriberMenu(Player player) {
        if (!(openMenu(player) instanceof InscriberMenu menu)) return Optional.empty();
        syncIfServer(player, menu);
        InscriberInputCapacity cap = menu.getBufferSize();
        String capText = cap == null ? "64" : Integer.toString(cap.capacity);
        return Optional.of(new Ae2MachineReads.InscriberMenuView(
                yesNoName(menu.getSeparateSides()),
                yesNoName(menu.getAutoExport()),
                capText,
                menu.getCurrentProgress(), menu.getMaxProgress(),
                upgradeIds(menu)));
    }

    Optional<Ae2MachineReads.CraftingCpuMenuView> openCraftingCpuMenu(Player player) {
        AbstractContainerMenu raw = openMenu(player);
        if (!(raw instanceof CraftingCPUMenu cpuMenu)) return Optional.empty();
        syncIfServer(player, cpuMenu);
        boolean isStatus = raw instanceof CraftingStatusMenu;
        int selected = -1;
        List<Ae2MachineReads.CpuEntryView> list = List.of();
        if (raw instanceof CraftingStatusMenu statusMenu) {
            selected = statusMenu.getSelectedCpuSerial();
            if (statusMenu.cpuList != null && statusMenu.cpuList.cpus() != null) {
                List<Ae2MachineReads.CpuEntryView> entries = new ArrayList<>();
                for (CraftingStatusMenu.CraftingCpuListEntry e : statusMenu.cpuList.cpus()) {
                    String job = e.currentJob() == null ? ""
                            : e.currentJob().what().getId() + " ×" + e.currentJob().amount();
                    String name = e.name() == null ? "" : e.name().getString();
                    entries.add(new Ae2MachineReads.CpuEntryView(e.serial(), e.storage(), e.coProcessors(),
                            name, cpuModeName(e.mode()), job, e.progress(), e.elapsedTimeNanos()));
                }
                list = List.copyOf(entries);
            }
        }
        return Optional.of(new Ae2MachineReads.CraftingCpuMenuView(
                cpuModeName(cpuMenu.getSchedulingMode()),
                cpuMenu.isCantStoreItems(), isStatus, selected, list));
    }

    boolean sendCpuCancel(Player player) {
        if (!(openMenu(player) instanceof CraftingCPUMenu menu)) return false;
        menu.cancelCrafting();
        return true;
    }

    boolean sendCpuTogglePause(Player player) {
        if (!(openMenu(player) instanceof CraftingCPUMenu menu)) return false;
        menu.toggleScheduling();
        return true;
    }

    boolean sendCpuSelect(Player player, int serial) {
        if (!(openMenu(player) instanceof CraftingStatusMenu menu)) return false;
        menu.selectCpu(serial);
        return true;
    }

    Optional<Ae2MachineReads.PatternEncodingMenuView> openPatternEncodingMenu(Player player) {
        Player target = AppliedEnergisticsPackets.resolvePlayer(player);
        if (target == null || !(target.containerMenu instanceof PatternEncodingTermMenu menu)) return Optional.empty();
        syncIfServer(target, menu);
        ItemStack craftResult = firstSlotStack(menu, SlotSemantics.CRAFTING_RESULT);
        ItemStack blank = firstSlotStack(menu, SlotSemantics.BLANK_PATTERN);
        ItemStack encoded = firstSlotStack(menu, SlotSemantics.ENCODED_PATTERN);
        String encodedOut = "";
        if (!encoded.isEmpty() && PatternDetailsHelper.isEncodedPattern(encoded)) {
            IPatternDetails decoded = PatternDetailsHelper.decodePattern(encoded, target.level());
            if (decoded != null && decoded.getPrimaryOutput() != null) {
                encodedOut = decoded.getPrimaryOutput().what().getId().toString();
            }
        }
        List<String> stoneRecipes = new ArrayList<>();
        for (RecipeHolder<StonecutterRecipe> holder : menu.getStonecuttingRecipes()) {
            stoneRecipes.add(holder.id().toString());
        }
        boolean procIn = menu.getSlots(SlotSemantics.PROCESSING_INPUTS).stream().anyMatch(s -> !s.getItem().isEmpty());
        List<Slot> procOutSlots = menu.getSlots(SlotSemantics.PROCESSING_OUTPUTS);
        boolean procPrimaryOut = !procOutSlots.isEmpty() && !procOutSlots.getFirst().getItem().isEmpty();
        boolean smithingValid = isSmithingValid(menu, target.level());
        return Optional.of(new Ae2MachineReads.PatternEncodingMenuView(
                encodingModeName(menu.getMode()),
                menu.isSubstitute(), menu.isSubstituteFluids(),
                menu.getStonecuttingRecipeId() == null ? "" : menu.getStonecuttingRecipeId().toString(),
                List.copyOf(stoneRecipes),
                craftResult.isEmpty() ? "" : itemId(craftResult),
                // 样板格属于终端自己的操作区，通用背包布局看不到它。保留完整配方组件供取回核对。
                blank.getCount(), encodedOut, encoded.copy(),
                procIn, procPrimaryOut, smithingValid));
    }

    // 核对锻造台三槽是否匹配真实锻造配方，防止无效配方调 encode() 洗掉旧样板。
    private static boolean isSmithingValid(PatternEncodingTermMenu menu, Level level) {
        ItemStack template = firstSlotStack(menu, SlotSemantics.SMITHING_TABLE_TEMPLATE);
        ItemStack base = firstSlotStack(menu, SlotSemantics.SMITHING_TABLE_BASE);
        ItemStack addition = firstSlotStack(menu, SlotSemantics.SMITHING_TABLE_ADDITION);
        if (template.isEmpty() || base.isEmpty() || addition.isEmpty() || level == null) return false;
        SmithingRecipeInput input = new SmithingRecipeInput(template, base, addition);
        return level.getRecipeManager().getRecipeFor(RecipeType.SMITHING, input, level).isPresent();
    }

    boolean sendEncodeMode(Player player, String mode) {
        if (!(openMenu(player) instanceof PatternEncodingTermMenu menu)) return false;
        EncodingMode parsed = parseEncodingMode(mode);
        if (parsed == null) return false;
        menu.setMode(parsed);
        return true;
    }

    boolean sendEncodeSubstitute(Player player, boolean substitute) {
        if (!(openMenu(player) instanceof PatternEncodingTermMenu menu)) return false;
        menu.setSubstitute(substitute);
        return true;
    }

    boolean sendEncodeSubstituteFluids(Player player, boolean substituteFluids) {
        if (!(openMenu(player) instanceof PatternEncodingTermMenu menu)) return false;
        menu.setSubstituteFluids(substituteFluids);
        return true;
    }

    // 经 AE2 公开 menu.setStonecuttingRecipeId(ResourceLocation) 调用，双端原生支持。
    boolean sendEncodeStonecuttingRecipe(Player player, String recipeId) {
        if (!(openMenu(player) instanceof PatternEncodingTermMenu menu)) return false;
        ResourceLocation rl = ResourceLocation.tryParse(recipeId);
        if (rl == null) return false;
        menu.setStonecuttingRecipeId(rl);
        return true;
    }

    boolean sendEncodeClear(Player player) {
        if (!(openMenu(player) instanceof PatternEncodingTermMenu menu)) return false;
        menu.clear();
        return true;
    }

    boolean sendEncodeCommit(Player player) {
        if (!(openMenu(player) instanceof PatternEncodingTermMenu menu)) return false;
        menu.encode();
        return true;
    }

    // PROCESSING 模式支持流体、外部扩展键（如化学品）与大于 64 的数量，使用 GenericStack.wrapInItemStack 包装后发 SET_FILTER。
    ItemStack wrapGenericStack(String kind, String id, long amount) {
        if (id == null || id.isBlank() || amount <= 0) return ItemStack.EMPTY;
        if ("chemical".equalsIgnoreCase(kind)) {
            return externalKeys.wrap(CHEMICAL_KEY_TYPE_ID, id.trim(), amount).orElse(ItemStack.EMPTY);
        }
        ResourceLocation key = ResourceLocation.tryParse(id);
        if (key == null) return ItemStack.EMPTY;
        if ("fluid".equalsIgnoreCase(kind)) {
            Fluid fluid = BuiltInRegistries.FLUID.getOptional(key).orElse(Fluids.EMPTY);
            if (fluid == Fluids.EMPTY) return ItemStack.EMPTY;
            return GenericStack.wrapInItemStack(new GenericStack(AEFluidKey.of(fluid), amount));
        }
        Item item = BuiltInRegistries.ITEM.getOptional(key).orElse(Items.AIR);
        if (item == Items.AIR) return ItemStack.EMPTY;
        return GenericStack.wrapInItemStack(new GenericStack(AEItemKey.of(item), amount));
    }

    // 客户端经惰性隔离类读公开 PatternSlot；服务端直接读连接态与筛选设置，容器列表安全降级为空且不触碰客户端类。
    Optional<Ae2MachineReads.PatternAccessMenuView> openPatternAccessMenu(Player player) {
        Player target = AppliedEnergisticsPackets.resolvePlayer(player);
        if (target == null || !(target.containerMenu instanceof PatternAccessTermMenu menu)) return Optional.empty();
        syncIfServer(target, menu);
        List<Ae2MachineReads.VisiblePatternContainer> visible = target.level().isClientSide
                && FMLEnvironment.dist.isClient()
                ? AppliedEnergisticsClientOnly.readPatternAccessContainers(menu)
                : List.of();
        return Optional.of(new Ae2MachineReads.PatternAccessMenuView(
                menu.containerId, showProvidersName(menu.getShownProviders()),
                menu.getLinkStatus().connected(), visible));
    }

    boolean sendQuickMovePattern(Player player, int containerId, int playerSlotIndex, List<Long> allowedServerIds) {
        Player target = AppliedEnergisticsPackets.resolvePlayer(player);
        if (target == null || !(target.containerMenu instanceof PatternAccessTermMenu menu)) return false;
        if (menu.containerId != containerId || allowedServerIds == null || allowedServerIds.isEmpty()) return false;
        return AppliedEnergisticsPackets.dispatch(target,
                new QuickMovePatternPacket(containerId, playerSlotIndex, allowedServerIds));
    }

    Optional<Ae2MachineReads.CraftingTermMenuView> openCraftingTermMenu(Player player) {
        if (!(openMenu(player) instanceof CraftingTermMenu menu)) return Optional.empty();
        syncIfServer(player, menu);
        ItemStack result = firstSlotStack(menu, SlotSemantics.CRAFTING_RESULT);
        boolean gridOccupied = menu.getSlots(SlotSemantics.CRAFTING_GRID).stream().anyMatch(s -> !s.getItem().isEmpty());
        return Optional.of(new Ae2MachineReads.CraftingTermMenuView(
                menu.getLinkStatus().connected(),
                result.isEmpty() ? "" : itemId(result),
                result.getCount(), gridOccupied));
    }

    // 严格传 craftMissing = false，防止缺料时服务端强行切页到 CraftConfirmMenu 触发意外自动合成下单。
    boolean sendFillCraftingGrid(Player player, String recipeId, List<ItemStack> templates9) {
        Player target = AppliedEnergisticsPackets.resolvePlayer(player);
        if (target == null || !(target.containerMenu instanceof CraftingTermMenu)) return false;
        NonNullList<ItemStack> list = NonNullList.withSize(9, ItemStack.EMPTY);
        if (templates9 != null) {
            for (int i = 0; i < Math.min(9, templates9.size()); i++) {
                ItemStack stack = templates9.get(i);
                list.set(i, stack == null ? ItemStack.EMPTY : stack.copy());
            }
        }
        ResourceLocation rl = recipeId == null || recipeId.isBlank() ? null : ResourceLocation.tryParse(recipeId);
        return AppliedEnergisticsPackets.dispatch(target, new FillCraftingGridFromRecipePacket(rl, list, false));
    }

    // CraftingTermSlot.mayPickup 恒为 false，必须经 InventoryActionPacket(CRAFT_SHIFT/CRAFT_ITEM) 取产物。
    boolean sendCraftResult(Player player, int outputSlotIndex, boolean shift) {
        Player target = AppliedEnergisticsPackets.resolvePlayer(player);
        if (target == null || !(target.containerMenu instanceof CraftingTermMenu menu)) return false;
        if (outputSlotIndex < 0 || outputSlotIndex >= menu.slots.size()) return false;
        InventoryAction action = shift ? InventoryAction.CRAFT_SHIFT : InventoryAction.CRAFT_ITEM;
        return AppliedEnergisticsPackets.dispatch(target, new InventoryActionPacket(action, outputSlotIndex, 0));
    }

    boolean sendClearCraftingGrid(Player player, boolean toPlayerInventory) {
        if (!(openMenu(player) instanceof CraftingTermMenu menu)) return false;
        if (toPlayerInventory) menu.clearToPlayerInventory();
        else menu.clearCraftingGrid();
        return true;
    }

    private static AbstractContainerMenu openMenu(Player player) {
        Player target = AppliedEnergisticsPackets.resolvePlayer(player);
        return target == null ? null : target.containerMenu;
    }

    private static void syncIfServer(Player player, AbstractContainerMenu menu) {
        Player target = AppliedEnergisticsPackets.resolvePlayer(player);
        if (target instanceof ServerPlayer) menu.broadcastChanges();
    }

    private static ItemStack firstSlotStack(AEBaseMenu menu, SlotSemantic semantic) {
        List<Slot> slots = menu.getSlots(semantic);
        return slots.isEmpty() ? ItemStack.EMPTY : slots.getFirst().getItem();
    }

    private static List<String> upgradeIds(AEBaseMenu menu) {
        List<Slot> slots = menu.getSlots(SlotSemantics.UPGRADE);
        List<String> list = new ArrayList<>(slots.size());
        for (Slot slot : slots) {
            ItemStack stack = slot.getItem();
            list.add(stack.isEmpty() ? "empty" : itemId(stack));
        }
        return List.copyOf(list);
    }

    private static String itemId(ItemStack stack) {
        return BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
    }

    private static String yesNoName(YesNo v) { return v == YesNo.YES ? "yes" : "no"; }

    private static String condenserModeName(CondenserOutput output) {
        if (output == null) return "trash";
        return switch (output) {
            case TRASH -> "trash";
            case MATTER_BALLS -> "matter_balls";
            case SINGULARITY -> "singularity";
        };
    }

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

    private static String cpuModeName(CpuSelectionMode mode) {
        return mode == null ? "any" : mode.name().toLowerCase(Locale.ROOT);
    }

    private static String showProvidersName(ShowPatternProviders shown) {
        return shown == null ? "visible" : shown.name().toLowerCase(Locale.ROOT);
    }

    private static String encodingModeName(EncodingMode mode) {
        if (mode == null) return "crafting";
        return switch (mode) {
            case CRAFTING -> "crafting";
            case PROCESSING -> "processing";
            case SMITHING_TABLE -> "smithing";
            case STONECUTTING -> "stonecutting";
        };
    }

    private static EncodingMode parseEncodingMode(String raw) {
        if (raw == null) return null;
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "crafting" -> EncodingMode.CRAFTING;
            case "processing" -> EncodingMode.PROCESSING;
            case "smithing", "smithing_table" -> EncodingMode.SMITHING_TABLE;
            case "stonecutting" -> EncodingMode.STONECUTTING;
            default -> null;
        };
    }
}
