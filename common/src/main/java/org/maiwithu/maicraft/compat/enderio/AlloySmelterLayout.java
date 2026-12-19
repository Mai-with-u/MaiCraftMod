// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.enderio;

import java.util.List;
import java.util.Set;

import org.maiwithu.maicraft.behavior.menu.layout.MenuLayout;
import org.maiwithu.maicraft.behavior.menu.MenuSlots;
import org.maiwithu.maicraft.behavior.menu.spi.MenuLayoutProof;

/**
 * 合金炉界面的布局证明：角色背包那一侧是普通的 36 格；机器那一侧固定五格——电容格（机器库存序号 0）、
 * 输入三格（序号 1～3）、输出格（序号 4，只出不进）。是原版容器界面那一系，点格走普通容器交互；
 * 模式切换是界面控件不是格子。输入格与输出格按机器槽核对（源格确切减少才算数）：机器随时会吃料、出产物。
 */
final class AlloySmelterLayout implements MenuLayoutProof {

    /** 合金炉点开的界面。这里是菜单类型的注册 ID，不是方块 ID。类别：游戏事实（EIOMenus）。 */
    static final String ALLOY_SMELTER_MENU = "enderio:alloy_smelter";

    /** 机器侧五格：0 电容、1～3 输入、4 输出（库存绝对序号，槽就是按它加进界面的）。类别：游戏事实（AlloySmelterMenu）。 */
    private static final List<Integer> MACHINE_SLOTS = List.of(0, 1, 2, 3, 4);
    /** 机器会吃料或出产物的格：输入三格与输出格；电容放进去不消耗，按普通格核对。 */
    private static final Set<Integer> CONSUMING_SLOTS = Set.of(1, 2, 3, 4);

    @Override public Set<String> menuTypes() {
        return Set.of(ALLOY_SMELTER_MENU);
    }

    @Override public MenuLayout.Layout classify(MenuSlots slots, List<Integer> playerSlots, List<Integer> otherSlots) {
        // 机器侧恰好五格、顺序与已知布局一致：多出来或对不上都说明界面的样子变了，不冒充认得出。
        if (!otherSlots.equals(MACHINE_SLOTS)) {
            return new MenuLayout.Unsupported("合金炉界面的机器侧是 " + otherSlots + " 而不是五格"
                    + MACHINE_SLOTS + "（0 电容、1～3 输入、4 只出不进的输出），证明不了布局");
        }
        return new MenuLayout.Supported(List.copyOf(playerSlots), List.copyOf(otherSlots), CONSUMING_SLOTS);
    }
}
