// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.neoforge.compat.advancedae;

import java.util.Locale;

import appeng.api.config.Settings;
import appeng.api.orientation.RelativeSide;
import appeng.core.network.ServerboundPacket;
import appeng.core.network.serverbound.ConfigButtonPacket;
import appeng.core.network.serverbound.SwitchGuisPacket;
import appeng.menu.ISubMenu;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.network.PacketDistributor;
import net.pedroksl.advanced_ae.gui.ReactionChamberMenu;
import net.pedroksl.ae2addonlib.gui.OutputDirectionMenu;

/**
 * 高级 AE 反应仓与输出方向子菜单的双端操作派发端：
 * 全部调用 AdvancedAE、ae2addonlib 与 AE2 的公开菜单动作和网络包，零反射。
 * 当调用方传入 {@link ServerPlayer} 时直接走服务端权威包/菜单处理入口；客户端维持原网络发包逻辑不变。
 */
public final class AdvancedAeMenuActions {

    /** 向当前打开的反应仓主菜单发送 AE2 自动输出配置切换（客户端无参兜底）。 */
    public boolean sendAutoExportToggle() {
        return sendAutoExportToggle(fallbackClientPlayer());
    }

    /** 为指定角色在反应仓主菜单切换自动输出开关（双端通用）。 */
    public boolean sendAutoExportToggle(Player player) {
        Player target = resolvePlayer(player);
        if (target == null || !(target.containerMenu instanceof ReactionChamberMenu)) return false;
        return dispatchPacket(target, new ConfigButtonPacket(Settings.AUTO_EXPORT, false));
    }

    /** 在反应仓主菜单调用 clearFluid 清空输入流体槽 1（客户端无参兜底）。 */
    public boolean sendClearFluidIn() {
        return sendClearFluidIn(fallbackClientPlayer());
    }

    /** 为指定角色在反应仓主菜单清空输入流体槽 1（双端原生菜单方法）。 */
    public boolean sendClearFluidIn(Player player) {
        Player target = resolvePlayer(player);
        if (target == null || !(target.containerMenu instanceof ReactionChamberMenu menu)) return false;
        // ReactionChamberMenu.clearFluid() 在客户端自动发包、在服务端直接清空 host 输入流体槽。
        menu.clearFluid();
        return true;
    }

    /** 在反应仓主菜单调用 clearFluidOut 清空输出流体槽 0（客户端无参兜底）。 */
    public boolean sendClearFluidOut() {
        return sendClearFluidOut(fallbackClientPlayer());
    }

    /** 为指定角色在反应仓主菜单清空输出流体槽 0（双端原生菜单方法）。 */
    public boolean sendClearFluidOut(Player player) {
        Player target = resolvePlayer(player);
        if (target == null || !(target.containerMenu instanceof ReactionChamberMenu menu)) return false;
        // ReactionChamberMenu.clearFluidOut() 在客户端自动发包、在服务端直接清空 host 输出流体槽。
        menu.clearFluidOut();
        return true;
    }

    /** 在反应仓主菜单调用 configureOutput 打开输出方向子菜单（客户端无参兜底）。 */
    public boolean sendOpenOutputDirection() {
        return sendOpenOutputDirection(fallbackClientPlayer());
    }

    /** 为指定角色在反应仓主菜单打开输出方向子菜单（双端原生菜单方法）。 */
    public boolean sendOpenOutputDirection(Player player) {
        Player target = resolvePlayer(player);
        if (target == null || !(target.containerMenu instanceof ReactionChamberMenu menu)) return false;
        // ReactionChamberMenu.configureOutput() 在客户端发包、在服务端经 locator 直接打开 OutputDirectionMenu。
        menu.configureOutput();
        return true;
    }

    /** 在输出方向子菜单调用 updateSideStatus 切换指定相对输出面（客户端无参兜底）。 */
    public boolean sendToggleOutputSide(String relativeSide) {
        return sendToggleOutputSide(fallbackClientPlayer(), relativeSide);
    }

    /** 为指定角色在输出方向子菜单切换指定相对输出面（双端原生菜单方法）。 */
    public boolean sendToggleOutputSide(Player player, String relativeSide) {
        Player target = resolvePlayer(player);
        if (target == null || relativeSide == null || !(target.containerMenu instanceof OutputDirectionMenu menu)) {
            return false;
        }
        RelativeSide side = parseRelativeSide(relativeSide);
        if (side == null) return false;
        // OutputDirectionMenu.updateSideStatus() 在客户端发包、在服务端直接更新 allowedOutputs 并写回 host。
        menu.updateSideStatus(side);
        return true;
    }

    /** 当输出方向子菜单打开时发返回上级菜单包（客户端无参兜底）。 */
    public boolean sendReturnToParentMenu() {
        return sendReturnToParentMenu(fallbackClientPlayer());
    }

    /** 为指定角色在输出方向子菜单返回上级主菜单（双端通用）。 */
    public boolean sendReturnToParentMenu(Player player) {
        Player target = resolvePlayer(player);
        if (target == null) return false;
        AbstractContainerMenu menu = target.containerMenu;
        if (!(menu instanceof OutputDirectionMenu) || !(menu instanceof ISubMenu)) return false;
        return dispatchPacket(target, SwitchGuisPacket.returnToParentMenu());
    }

    // 统一双端 AE2 上行包派发：服务端角色直调公开服务端处理入口，客户端保持原发包逻辑。
    private static boolean dispatchPacket(Player player, ServerboundPacket packet) {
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

    private static RelativeSide parseRelativeSide(String raw) {
        try {
            return RelativeSide.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private static Player resolvePlayer(Player explicit) {
        return explicit != null ? explicit : fallbackClientPlayer();
    }

    private static Player fallbackClientPlayer() {
        return FMLEnvironment.dist.isClient() ? AdvancedAeClientOnly.currentPlayer() : null;
    }
}
