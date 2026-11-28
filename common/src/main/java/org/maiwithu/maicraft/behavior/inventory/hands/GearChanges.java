// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.inventory.hands;

import java.util.Optional;
import java.util.OptionalInt;

import org.maiwithu.maicraft.game.player.GearSlotName;
import org.maiwithu.maicraft.kernel.task.Action;

/**
 * 穿卸装备的执行接缝：把一件东西穿上某个栏位、或从某个栏位取下放包。
 *
 * <p>穿戴与卸下的每一步都是原生交互：护甲要"换到主手 + 对自己使用一次"，副手是交换，
 * 主手是选中，取下要经背包界面点击。这些界面与手上的执行接在容器界面与交互轨上；
 * 没接上传 {@code Optional.empty()}，任务如实交代做不了，不装作穿过或卸过。
 */
public interface GearChanges {

    /** 把这件东西穿上指定栏位的动作；接缝没接上或现场做不了时为 empty。 */
    Optional<Action> wear(String itemId, GearSlotName slot);

    /** 从指定栏位取下放背包的动作；接缝没接上或现场做不了时为 empty。 */
    Optional<Action> takeOff(GearSlotName slot);

    /**
     * 把背包第几格（主背包与快捷栏，0~35）上的那一件穿上指定栏位：同种的东西有好几件（附魔、耐久不一样）时，
     * 穿的就是这一格的那件，不按物品种类随手拿一件。接缝没接上、那一格空着或现场做不了时为 empty。
     */
    default Optional<Action> wearFrom(int inventorySlot, GearSlotName slot) {
        return Optional.empty();
    }

    /**
     * 在当前允许作为来源的格位里挑出指定物品中剩余耐久最高的那一格格号（同耐久取靠前格）：
     * 目标为主手时排除当前主手自身并纳入副手（40）；目标为护甲四格时纳入主背包（0~35）与副手（40）；
     * 目标为副手时仅看主背包（0~35）。没有该物品或接缝读不到具体格号时为空。
     */
    default OptionalInt bestInventorySlotOf(String itemId, GearSlotName targetSlot) {
        return OptionalInt.empty();
    }
}
