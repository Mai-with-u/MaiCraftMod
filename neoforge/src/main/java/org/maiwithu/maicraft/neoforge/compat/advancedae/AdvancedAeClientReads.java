// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.neoforge.compat.advancedae;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

import appeng.api.config.Settings;
import appeng.api.config.YesNo;
import appeng.api.inventories.InternalInventory;
import appeng.api.orientation.RelativeSide;
import appeng.api.stacks.AEFluidKey;
import appeng.api.stacks.GenericStack;
import appeng.helpers.externalstorage.GenericStackInv;
import appeng.menu.AEBaseMenu;
import appeng.menu.SlotSemantic;
import appeng.menu.SlotSemantics;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.neoforged.fml.loading.FMLEnvironment;
import net.pedroksl.advanced_ae.common.blocks.ReactionChamberBlock;
import net.pedroksl.advanced_ae.common.entities.ReactionChamberEntity;
import net.pedroksl.advanced_ae.gui.ReactionChamberMenu;
import net.pedroksl.ae2addonlib.api.IDirectionalOutputHost;
import net.pedroksl.ae2addonlib.gui.OutputDirectionMenu;

import org.maiwithu.maicraft.ability.machine.spi.MachineState;
import org.maiwithu.maicraft.compat.advancedae.AdvancedAeReads;

/**
 * 高级 AE（AdvancedAE）双端读写实现（NeoForge）：
 * 零反射直接读取反应仓方块实体（工作态、供电态、双流体槽与输入输出物品槽）、
 * 按 AE2 公开槽位语义表读取当前菜单槽位、读取反应仓主菜单与输出方向子菜单状态，
 * 并将发包/直调动作委托给 {@link AdvancedAeMenuActions}。
 *
 * <p>纯服务端路径直接读取 {@code ReactionChamberEntity} 与 {@code IDirectionalOutputHost} 权威状态，
 * 仅客户端视觉读取惰性委托给 {@link AdvancedAeClientOnly}，避免专用服加载客户端类。
 */
public final class AdvancedAeClientReads implements AdvancedAeReads {

    private final AdvancedAeMenuActions menuActions;

    public AdvancedAeClientReads() {
        this(new AdvancedAeMenuActions());
    }

    public AdvancedAeClientReads(AdvancedAeMenuActions menuActions) {
        this.menuActions = menuActions;
    }

    @Override public Optional<ChamberView> chamberAt(Level level, BlockPos at) {
        if (level == null || at == null || !level.isLoaded(at)) return Optional.empty();
        BlockEntity entity = level.getBlockEntity(at);
        if (!(entity instanceof ReactionChamberEntity chamber)) return Optional.empty();
        // 服务端停工时客户端方块实体内部 working 标志不复位，仅方块状态 WORKING 随 setBlock 同步回 false，故客户端优先读方块状态。
        boolean working = !level.isClientSide
                ? chamber.isWorking()
                : (chamber.getBlockState().hasProperty(ReactionChamberBlock.WORKING)
                        ? chamber.getBlockState().getValue(ReactionChamberBlock.WORKING)
                        : chamber.isWorking());
        GenericStackInv tank = chamber.getTank();
        // 反应仓双储罐约定：槽 1 为输入流体槽，槽 0 为输出流体槽。
        TankSlot inputFluid = readTankSlot(tank, 1);
        TankSlot outputFluid = readTankSlot(tank, 0);
        // 服务端拥有真实 ME 节点，直接读权威供电与在线态；客户端仅正在工作时能确知通电在线，其余情形返回 null 保持未知。
        Boolean powered = !level.isClientSide
                ? Boolean.valueOf(chamber.getMainNode().isPowered())
                : (working ? Boolean.TRUE : null);
        Boolean active = !level.isClientSide
                ? Boolean.valueOf(chamber.getMainNode().isActive())
                : (working ? Boolean.TRUE : null);
        return Optional.of(new ChamberView(
                working,
                powered,
                active,
                chamber.getFront(),
                inputFluid,
                outputFluid,
                readInventory(chamber.getInput()),
                readInventory(chamber.getOutput())));
    }

    @Override public List<Integer> menuSlotsOf(String semanticId) {
        return menuSlotsOf(fallbackClientPlayer(), semanticId);
    }

    @Override public List<Integer> menuSlotsOf(Player player, String semanticId) {
        if (semanticId == null || semanticId.isEmpty()) return List.of();
        Player target = player != null ? player : fallbackClientPlayer();
        if (target == null || !(target.containerMenu instanceof AEBaseMenu menu)) return List.of();
        SlotSemantic semantic = SlotSemantics.get(semanticId);
        if (semantic == null) return List.of();
        List<Slot> slots = menu.getSlots(semantic);
        if (slots.isEmpty()) return List.of();
        List<Integer> indices = new ArrayList<>(slots.size());
        for (Slot slot : slots) indices.add(slot.index);
        return List.copyOf(indices);
    }

    @Override public Optional<ChamberMenuView> openChamberMenu() {
        return openChamberMenu(fallbackClientPlayer());
    }

    @Override public Optional<ChamberMenuView> openChamberMenu(Player player) {
        Player target = player != null ? player : fallbackClientPlayer();
        if (target == null || !(target.containerMenu instanceof ReactionChamberMenu menu)) {
            return Optional.empty();
        }
        // 纯服务端角色直接读 ReactionChamberEntity 权威状态，不等待客户端 @GuiSync 首包同步。
        if (target instanceof ServerPlayer) {
            ReactionChamberEntity host = menu.getHost();
            String autoExport = host.getConfigManager().getSetting(Settings.AUTO_EXPORT) == YesNo.YES ? "yes" : "no";
            GenericStackInv tank = host.getTank();
            int maxProc = host.getMaxProcessingTime() > 0 ? host.getMaxProcessingTime() : MAX_PROCESSING_STEPS;
            return Optional.of(new ChamberMenuView(
                    autoExport,
                    host.getProcessingTime(),
                    maxProc,
                    host.showWarning(),
                    readTankSlot(tank, 1),
                    readTankSlot(tank, 0),
                    readUpgradeSlots(menu)));
        }
        // 客户端反应仓菜单构造默认 maxProcessingTime=-1、autoExport=NO，需等服务端 @GuiSync 首包把总刻数同步为正数后才算就绪。
        if (menu.getMaxProgress() <= 0) {
            return Optional.empty();
        }
        String autoExport = menu.getAutoExport() == YesNo.YES ? "yes" : "no";
        GenericStackInv tank = menu.getTank();
        return Optional.of(new ChamberMenuView(
                autoExport,
                menu.getCurrentProgress(),
                menu.getMaxProgress(),
                menu.getShowWarning(),
                readTankSlot(tank, 1),
                readTankSlot(tank, 0),
                readUpgradeSlots(menu)));
    }

    @Override public Optional<Set<String>> openOutputDirections() {
        return openOutputDirections(fallbackClientPlayer());
    }

    @Override public Optional<Set<String>> openOutputDirections(Player player) {
        Player target = player != null ? player : fallbackClientPlayer();
        if (target == null || !(target.containerMenu instanceof OutputDirectionMenu menu)) return Optional.empty();
        // 服务端直接从 IDirectionalOutputHost 读权威允许输出面集合，不碰任何客户端 Screen 或 Tooltip。
        if (target instanceof ServerPlayer || !target.level().isClientSide) {
            IDirectionalOutputHost host = menu.getHost();
            if (host == null) return Optional.empty();
            EnumSet<RelativeSide> allowed = host.getAllowedOutputs();
            Set<String> enabled = new LinkedHashSet<>();
            if (allowed != null) {
                for (RelativeSide side : allowed) {
                    enabled.add(side.name().toLowerCase(Locale.ROOT));
                }
            }
            return Optional.of(Set.copyOf(enabled));
        }
        return FMLEnvironment.dist.isClient()
                ? AdvancedAeClientOnly.openOutputDirections(target)
                : Optional.empty();
    }

    @Override public boolean sendAutoExportToggle() {
        return menuActions.sendAutoExportToggle();
    }

    @Override public boolean sendAutoExportToggle(Player player) {
        return menuActions.sendAutoExportToggle(player);
    }

    @Override public boolean sendClearFluidIn() {
        return menuActions.sendClearFluidIn();
    }

    @Override public boolean sendClearFluidIn(Player player) {
        return menuActions.sendClearFluidIn(player);
    }

    @Override public boolean sendClearFluidOut() {
        return menuActions.sendClearFluidOut();
    }

    @Override public boolean sendClearFluidOut(Player player) {
        return menuActions.sendClearFluidOut(player);
    }

    @Override public boolean sendOpenOutputDirection() {
        return menuActions.sendOpenOutputDirection();
    }

    @Override public boolean sendOpenOutputDirection(Player player) {
        return menuActions.sendOpenOutputDirection(player);
    }

    @Override public boolean sendToggleOutputSide(String relativeSide) {
        return menuActions.sendToggleOutputSide(relativeSide);
    }

    @Override public boolean sendToggleOutputSide(Player player, String relativeSide) {
        return menuActions.sendToggleOutputSide(player, relativeSide);
    }

    @Override public boolean sendReturnToParentMenu() {
        return menuActions.sendReturnToParentMenu();
    }

    @Override public boolean sendReturnToParentMenu(Player player) {
        return menuActions.sendReturnToParentMenu(player);
    }

    private static Player fallbackClientPlayer() {
        return FMLEnvironment.dist.isClient() ? AdvancedAeClientOnly.currentPlayer() : null;
    }

    private static TankSlot readTankSlot(GenericStackInv tank, int slot) {
        if (tank == null || slot < 0 || slot >= tank.size()) return TankSlot.EMPTY;
        GenericStack stack = tank.getStack(slot);
        if (stack == null || !(stack.what() instanceof AEFluidKey fluidKey) || stack.amount() <= 0L) {
            return TankSlot.EMPTY;
        }
        String fluidId = BuiltInRegistries.FLUID.getKey(fluidKey.getFluid()).toString();
        return new TankSlot(fluidId, stack.amount(), TANK_CAPACITY_MB);
    }

    private static List<MachineState.Shown> readInventory(InternalInventory inv) {
        if (inv == null) return List.of();
        List<MachineState.Shown> out = new ArrayList<>();
        for (int i = 0; i < inv.size(); i++) {
            ItemStack stack = inv.getStackInSlot(i);
            if (!stack.isEmpty()) {
                out.add(new MachineState.Shown(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(),
                        stack.getCount()));
            }
        }
        return List.copyOf(out);
    }

    private static List<String> readUpgradeSlots(AEBaseMenu menu) {
        List<Slot> slots = menu.getSlots(SlotSemantics.UPGRADE);
        List<String> out = new ArrayList<>(slots.size());
        for (Slot slot : slots) {
            ItemStack stack = slot.getItem();
            out.add(stack.isEmpty() ? "empty" : BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
        }
        return List.copyOf(out);
    }
}
