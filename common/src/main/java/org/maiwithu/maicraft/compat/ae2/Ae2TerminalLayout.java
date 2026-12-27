// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.ae2;

import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.maiwithu.maicraft.behavior.menu.layout.MenuLayout;
import org.maiwithu.maicraft.behavior.menu.MenuSlots;
import org.maiwithu.maicraft.behavior.menu.spi.MenuLayoutProof;

/**
 * ME 终端界面的布局证明：角色背包那一侧是普通的 36 格；网络里的货不在格子里，
 * 是 AE2 自己同步过来的一份存货表，所以容器那一侧一格都没有。
 * 界面里另外的格子（视图元件格、合成终端的合成格、样板编码终端的样板格）不是存取用的，一格都不点。
 */
public final class Ae2TerminalLayout implements MenuLayoutProof {

    /**
     * 下单自动合成时由服务端切换出来的两页：填数量页（ae2:craftamount，1 个不可交互展示槽、0 个玩家槽）
     * 与确认页（ae2:craftconfirm，0 个槽位、0 个玩家槽）。类别：游戏事实（AE2 菜单类型注册）。
     */
    private static final Set<String> CRAFT_PAGES = Set.of("ae2:craftamount", "ae2:craftconfirm");

    /**
     * 证明的菜单类型：ME 终端、合成终端、样板编码终端、无线终端、无线合成终端，
     * ae2wtlib 模组给无线合成终端注册的同功能界面（角色侧同样是 36 格背包、网络存货不在格子里），
     * 以及下单自动合成时由服务端切换出来的填数量页与合成确认页。
     * 这里是菜单类型的注册 ID，不是方块或物品 ID。类别：游戏事实（AE2 与 ae2wtlib 菜单类型注册）。
     */
    private static final Set<String> TERMINAL_MENUS = Set.of("ae2:item_terminal", "ae2:craftingterm", "ae2:patternterm",
            "ae2:wirelessterm", "ae2:wirelesscraftingterm", "ae2wtlib:wireless_crafting_terminal",
            "ae2:craftamount", "ae2:craftconfirm");

    /** 填数量和确认页也由终端打开，但没有存货表。 */
    static boolean showsStock(String menuType) {
        return menuType != null && TERMINAL_MENUS.contains(menuType) && !CRAFT_PAGES.contains(menuType);
    }

    @Override public Set<String> menuTypes() {
        return TERMINAL_MENUS;
    }

    @Override public boolean allowsSlotlessPlayerSide(String menuTypeId) {
        return menuTypeId != null && CRAFT_PAGES.contains(menuTypeId.toLowerCase(Locale.ROOT));
    }

    @Override public MenuLayout.Layout classify(MenuSlots slots, List<Integer> playerSlots, List<Integer> otherSlots) {
        // 下单填数量页与确认页本身不挂载玩家背包槽，也没有可点击容器格，两侧均为空列表即可正常通过同步与关窗流程。
        String typeId = slots.menuTypeId() == null ? "" : slots.menuTypeId().toLowerCase(Locale.ROOT);
        if (CRAFT_PAGES.contains(typeId)) {
            return playerSlots.isEmpty()
                    ? new MenuLayout.Supported(List.of(), List.of(), Set.of())
                    : new MenuLayout.Unsupported("AE2 下单子页不应挂载角色侧槽位");
        }
        return new MenuLayout.Supported(List.copyOf(playerSlots), List.of(), Set.of());
    }
}
