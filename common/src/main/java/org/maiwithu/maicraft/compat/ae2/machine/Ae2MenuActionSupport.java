// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.ae2.machine;

import java.util.Objects;
import java.util.Optional;
import java.util.function.BiPredicate;
import java.util.function.IntConsumer;
import java.util.function.Supplier;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.AABB;

import org.maiwithu.maicraft.behavior.menu.client.ClientMenuOpening;
import org.maiwithu.maicraft.behavior.menu.action.ConfigCycleAction;
import org.maiwithu.maicraft.behavior.menu.MenuOpening;
import org.maiwithu.maicraft.behavior.menu.action.SemanticSlotSwapAction;
import org.maiwithu.maicraft.behavior.menu.SlotSnapshot;
import org.maiwithu.maicraft.behavior.menu.action.SubMenuRoundTripAction;
import org.maiwithu.maicraft.behavior.menu.spi.MenuConfigSetting;
import org.maiwithu.maicraft.behavior.menu.spi.SubMenu;
import org.maiwithu.maicraft.behavior.spi.PlayerServices;
import org.maiwithu.maicraft.compat.ae2.Ae2Compat;
import org.maiwithu.maicraft.behavior.menu.action.MenuWork;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.goal.Permissions;

/**
 * AE2 工作方块与部件的界面动作工厂：提供方块或部件菜单的通用打开器，
 * 并把 AE2 自家的读法与发包（ConfigButtonPacket、语义槽位表、PriorityMenu 子界面）
 * 包成 behavior.menu 通用界面动作要的小接口。循环切换、槽位放取、子界面往返的公共流程都在 behavior.menu。
 */
final class Ae2MenuActionSupport {

    /** 每次界面操作或同步的等待上限（刻）。数值定在 {@link MenuWork} 一处。 */
    static final int SYNC_WAIT_TICKS = MenuWork.SYNC_WAIT_TICKS;

    private Ae2MenuActionSupport() {
    }

    /** 打开整格方块或线缆某一面部件的通用菜单打开器。 */
    static MenuOpening openBlockOrPart(BlockPos host, Direction side, Ae2MachineReads reads,
            PlayerServices services, Permissions permissions) {
        if (side == null) {
            return new ClientMenuOpening(host, permissions, services.menuLayouts(), services.approach(),
                    services.interactions(), services.context());
        }
        PlayerContext current = services.context().get();
        AABB box = current == null || current.gameLevel() == null ? null
                : reads.partBox(current.gameLevel(), host, side).orElse(null);
        return new ClientMenuOpening(host, box, permissions, services.menuLayouts(), services.approach(),
                services.interactions(), services.context());
    }

    /** 构造"发 ConfigButtonPacket 循环切至目标值"的通用配置切换动作。 */
    static ConfigCycleAction configCycle(MenuOpening opening, Ae2Compat compat, String settingName,
            String wantedValue, int maxCycles, Supplier<Optional<String>> currentReader,
            Runnable cacheRecorder, String label) {
        return new ConfigCycleAction(opening, new ConfigButtonSetting(compat, settingName, currentReader),
                wantedValue, maxCycles, cacheRecorder, label);
    }

    /** 构造"按语义槽位放入或取出物品"的通用槽位动作；语义槽位表由 AE2 兼容层给出。 */
    static SemanticSlotSwapAction slotSwap(MenuOpening opening, Ae2Compat compat, String semanticId,
            int semanticIndex, BiPredicate<SlotSnapshot, PlayerContext> wantedMatcher, String wantedLabel,
            Runnable cacheRecorder, String label) {
        return new SemanticSlotSwapAction(opening, compat::menuSlotsOf, semanticId, semanticIndex,
                wantedMatcher, wantedLabel, cacheRecorder, label);
    }

    /** 构造"切入 ae2:priority 子界面写优先级再返回"的通用子界面动作。 */
    static SubMenuRoundTripAction<Integer> prioritySubMenu(MenuOpening opening, Ae2Compat compat,
            Ae2MachineReads reads, int wantedPriority, IntConsumer cacheRecorder, String label) {
        return new SubMenuRoundTripAction<>(opening, new PrioritySubMenu(compat, reads),
                wantedPriority, cacheRecorder::accept, label);
    }

    /** AE2 配置按钮包这一个配置项：读当前值走调用方给的视图读法，发包走 AE2 兼容层。 */
    private record ConfigButtonSetting(Ae2Compat compat, String settingName,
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

    /** AE2 优先级子界面的往返控制：读数与写数经界面读法，开子界面与返回经 AE2 兼容层。 */
    private static final class PrioritySubMenu implements SubMenu<Integer> {
        private final Ae2Compat compat;
        private final Ae2MachineReads reads;

        PrioritySubMenu(Ae2Compat compat, Ae2MachineReads reads) {
            this.compat = Objects.requireNonNull(compat, "compat");
            this.reads = Objects.requireNonNull(reads, "reads");
        }

        // 优先级子界面（PriorityMenu）不含 36 格玩家背包，切页期间直接经 reads 读回，不走界面布局。
        @Override public boolean open() {
            return compat.openSubMenu("ae2:priority");
        }

        @Override public Optional<Integer> showing() {
            return reads.openPriorityMenu();
        }

        @Override public boolean reached(Integer current, Integer wanted) {
            return current == wanted;
        }

        @Override public boolean sendChange(Integer wanted) {
            return reads.sendSetPriority(wanted);
        }

        @Override public void returnToParent() {
            compat.returnToParentMenu();
        }
    }
}
