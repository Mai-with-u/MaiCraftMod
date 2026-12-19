// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.extendedae;

import java.util.Objects;
import java.util.Optional;
import java.util.function.IntConsumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

import net.minecraft.core.BlockPos;

import org.maiwithu.maicraft.behavior.menu.client.ClientMenuOpening;
import org.maiwithu.maicraft.behavior.menu.action.ConfigCycleAction;
import org.maiwithu.maicraft.behavior.menu.MenuOpening;
import org.maiwithu.maicraft.behavior.menu.action.MenuWork;
import org.maiwithu.maicraft.behavior.menu.action.SemanticSlotSwapAction;
import org.maiwithu.maicraft.behavior.menu.SlotSnapshot;
import org.maiwithu.maicraft.behavior.menu.action.SubMenuRoundTripAction;
import org.maiwithu.maicraft.behavior.menu.spi.MenuConfigSetting;
import org.maiwithu.maicraft.behavior.menu.spi.SubMenu;
import org.maiwithu.maicraft.behavior.spi.PlayerServices;
import org.maiwithu.maicraft.kernel.goal.Permissions;

/**
 * ExtendedAE 设备的界面动作工厂：提供机器菜单的通用打开器与升级槽设置键解析，
 * 并把 ExtendedAE 自家的读法与发包（ConfigButtonPacket、启用的语义槽位表、优先级子界面）
 * 包成 behavior.menu 通用界面动作要的小接口。循环切换、槽位放取、子界面往返的公共流程都在 behavior.menu。
 */
final class ExtendedAeMenuActionSupport {

    /** 界面状态同步与包回传的等待上限（刻）。数值定在 {@link MenuWork} 一处。 */
    static final int SYNC_WAIT_TICKS = MenuWork.SYNC_WAIT_TICKS;

    private ExtendedAeMenuActionSupport() {}

    /** 打开整格机器方块的通用菜单打开器。 */
    static MenuOpening openBlock(BlockPos target, PlayerServices services, Permissions permissions) {
        return new ClientMenuOpening(target.immutable(), permissions, services.menuLayouts(),
                services.approach(), services.interactions(), services.context());
    }

    /** 解析 {@code upgrade.<index>} 设置键；不合法或越界时返回 -1。 */
    static int parseUpgradeSlot(String key, int maxSlots) {
        if (key == null || !key.startsWith("upgrade.")) return -1;
        try {
            int index = Integer.parseInt(key.substring("upgrade.".length()));
            return index >= 0 && index < maxSlots ? index : -1;
        } catch (NumberFormatException ignored) {
            return -1;
        }
    }

    /** 构造"发 ConfigButtonPacket 循环切至目标值"的通用配置切换动作。 */
    static ConfigCycleAction configCycle(MenuOpening opening, ExtendedAeCompat compat, String settingName,
            String wantedValue, int maxCycles, Supplier<Optional<String>> currentReader,
            Runnable cacheRecorder, String label) {
        return new ConfigCycleAction(opening, new ConfigButtonSetting(compat, settingName, currentReader),
                wantedValue, maxCycles, cacheRecorder, label);
    }

    /**
     * 构造"按语义槽位放入或取出物品"的通用槽位动作；语义槽位表取 ExtendedAE 启用的槽位。
     * 匹配器收成只看槽位快照的形状，ExtendedAE 的匹配不需要玩家上下文。
     */
    static SemanticSlotSwapAction slotSwap(MenuOpening opening, ExtendedAeCompat compat, String semanticId,
            int semanticIndex, Predicate<SlotSnapshot> wantedMatcher, String wantedLabel,
            Runnable cacheRecorder, String label) {
        return new SemanticSlotSwapAction(opening, compat::enabledMenuSlotsOf, semanticId, semanticIndex,
                wantedMatcher == null ? null : (snap, player) -> wantedMatcher.test(snap),
                wantedLabel, cacheRecorder, label);
    }

    /** 构造"切入 ae2:priority 子界面写优先级再返回"的通用子界面动作。 */
    static SubMenuRoundTripAction<Integer> prioritySubMenu(MenuOpening opening, ExtendedAeCompat compat,
            int wantedPriority, IntConsumer cacheRecorder, String label) {
        return new SubMenuRoundTripAction<>(opening, new PrioritySubMenu(compat), wantedPriority,
                cacheRecorder::accept, label);
    }

    /** AE2 配置按钮包这一个配置项：读当前值走调用方给的视图读法，发包走 ExtendedAE 兼容层。 */
    private record ConfigButtonSetting(ExtendedAeCompat compat, String settingName,
            Supplier<Optional<String>> currentReader) implements MenuConfigSetting {
        private ConfigButtonSetting {
            Objects.requireNonNull(compat, "compat");
            Objects.requireNonNull(settingName, "settingName");
            Objects.requireNonNull(currentReader, "currentReader");
        }

        @Override public Optional<String> currentValue() {
            return currentReader.get();
        }

        @Override public boolean sendCycleButton() {
            return compat.sendConfigButton(settingName, false);
        }
    }

    /** AE2 优先级子界面的往返控制：读数、写数、开子界面与返回都走 ExtendedAE 兼容层。 */
    private static final class PrioritySubMenu implements SubMenu<Integer> {
        private final ExtendedAeCompat compat;

        PrioritySubMenu(ExtendedAeCompat compat) {
            this.compat = Objects.requireNonNull(compat, "compat");
        }

        @Override public boolean open() {
            return compat.openSubMenu("ae2:priority");
        }

        @Override public Optional<Integer> showing() {
            return compat.openPriorityMenu();
        }

        @Override public boolean reached(Integer current, Integer wanted) {
            return current == wanted;
        }

        @Override public boolean sendChange(Integer wanted) {
            return compat.sendSetPriority(wanted);
        }

        @Override public void returnToParent() {
            compat.returnToParentMenu();
        }
    }
}
