// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.neoforge.compat.advancedae;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

import appeng.api.orientation.RelativeSide;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.narration.NarratedElementType;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.narration.NarrationThunk;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Player;
import net.pedroksl.ae2addonlib.client.screens.OutputDirectionScreen;
import net.pedroksl.ae2addonlib.client.widgets.OutputDirectionButton;
import net.pedroksl.ae2addonlib.gui.OutputDirectionMenu;

/**
 * 高级 AE 仅客户端路径的惰性隔离类：集中封装对 {@code Minecraft.getInstance()} 与
 * {@code OutputDirectionScreen} 按钮提示文本的访问，仅在客户端分支触发加载，保证专用服务端 JVM 零客户端类引用。
 */
final class AdvancedAeClientOnly {

    /** ae2addonlib 输出方向按钮启用态提示翻译键（避免编译期引入可选依赖 guideme）。 */
    private static final String ENABLED_TOOLTIP_KEY = "gui.tooltips.ae2addonlib.Enabled";

    private AdvancedAeClientOnly() {}

    /** 读取客户端当前本地玩家，未进世界时返回 null。 */
    static Player currentPlayer() {
        return Minecraft.getInstance().player;
    }

    // 输出方向子菜单在客户端由服务端发 OutputDirectionUpdatePacket 更新各方向按钮的启用态提示；
    // 按钮尚未收到任何提示时表示首包同步未到达，返回空以继续等待。
    static Optional<Set<String>> openOutputDirections(Player player) {
        Minecraft mc = Minecraft.getInstance();
        Player target = player != null ? player : mc.player;
        if (target == null || !(target.containerMenu instanceof OutputDirectionMenu)) return Optional.empty();
        if (!(mc.screen instanceof OutputDirectionScreen screen)) return Optional.empty();
        String enabledText = Component.translatable(ENABLED_TOOLTIP_KEY).getString();
        Set<String> enabled = new LinkedHashSet<>();
        int syncedButtons = 0;
        for (GuiEventListener child : screen.children()) {
            if (!(child instanceof OutputDirectionButton button)) continue;
            RelativeSide side = button.getSide();
            if (side == null) continue;
            Tooltip tooltip = button.getTooltip();
            if (tooltip == null) continue;
            syncedButtons++;
            if (enabledText.equals(readTooltipText(tooltip))) {
                enabled.add(side.name().toLowerCase(Locale.ROOT));
            }
        }
        return syncedButtons == 0 ? Optional.empty() : Optional.of(Set.copyOf(enabled));
    }

    private static String readTooltipText(Tooltip tooltip) {
        StringBuilder captured = new StringBuilder();
        NarrationElementOutput sink = new NarrationElementOutput() {
            @Override public void add(NarratedElementType type, Component contents) {
                if (contents != null) captured.append(contents.getString());
            }

            @Override public void add(NarratedElementType type, String contents) {
                if (contents != null) captured.append(contents);
            }

            @Override public void add(NarratedElementType type, Component... contents) {
                for (Component c : contents) {
                    if (c != null) captured.append(c.getString());
                }
            }

            @Override public void add(NarratedElementType type, NarrationThunk<?> contents) {
                contents.getText(captured::append);
            }

            @Override public NarrationElementOutput nest() {
                return this;
            }
        };
        tooltip.updateNarration(sink);
        return captured.toString();
    }
}
