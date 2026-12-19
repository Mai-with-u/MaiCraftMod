// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.backpack;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import net.minecraft.world.inventory.AbstractContainerMenu;

import org.maiwithu.maicraft.behavior.menu.layout.MenuLayout;
import org.maiwithu.maicraft.behavior.menu.MenuSlots;
import org.maiwithu.maicraft.behavior.menu.spi.MenuLayoutProof;

/**
 * 精妙背包界面的布局证明：区分出真正可存取物品的主存储槽位与左侧升级槽、被升级占掉变灰的无效槽。
 * 升级槽与无效槽绝不放进容器侧读数，避免顺手列出内容或翻找时把升级卡当成容器存放物品；
 * 若带无限格升级或拿不到原生菜单对象则保守回答不支持。
 */
public final class BackpackMenuLayout implements MenuLayoutProof {

    /** 精妙背包注册的容器菜单类型 ID（随身包与摆放包共用同一菜单类型）。类别：游戏事实（模组菜单类型注册）。 */
    public static final String BACKPACK_MENU_TYPE = "sophisticatedbackpacks:backpack";

    private final BackpackMenus menus;

    public BackpackMenuLayout(BackpackMenus menus) {
        this.menus = Objects.requireNonNull(menus, "menus");
    }

    @Override public Set<String> menuTypes() {
        return Set.of(BACKPACK_MENU_TYPE);
    }

    @Override public MenuLayout.Layout classify(MenuSlots slots, List<Integer> playerSlots, List<Integer> otherSlots) {
        Optional<AbstractContainerMenu> raw = slots.rawMenu();
        if (raw.isEmpty()) {
            return new MenuLayout.Unsupported("拿不到精妙背包的原生界面，区分不出主存储与升级槽");
        }
        Optional<List<Integer>> mainSlots = menus.mainStorageSlotIds(raw.get());
        if (mainSlots.isEmpty()) {
            return new MenuLayout.Unsupported("精妙背包主存储异常或带无限格升级，暂不按普通格读写");
        }
        Set<Integer> allowedOther = Set.copyOf(otherSlots);
        List<Integer> storage = mainSlots.get().stream()
                .filter(allowedOther::contains)
                .toList();
        return new MenuLayout.Supported(List.copyOf(playerSlots), List.copyOf(storage), Set.of());
    }
}
