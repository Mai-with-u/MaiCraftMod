// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.menu;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * 界面内容的读取接口：打开的容器界面两侧各有什么，读的时候按布局分好侧。
 *
 * <p>实现接在游戏接口层的菜单入口上：界面刚打开、格子还没同步完时给空，
 * 不把没同步的界面当成"空的容器"报出去。测试用替身摆内容。
 */
public interface MenuContent {

    /**
     * 当前打开界面的分侧读数；没有打开的界面、或内容还没同步完时给空。
     * 槽位号与快照一一对应，搬运确认按这些槽位动手前先取快照。
     */
    Optional<Reading> current();

    /** 当前打开的界面是不是不在已支持的布局里（例如未联动的模组厨锅、村民交易界面）；默认按假算。 */
    default boolean unrecognizedLayout() {
        return false;
    }

    /**
     * 未识别界面的只读现场快照：菜单类型加上不是角色背包的槽里各有什么，关窗前留给结果说明用。
     * 界面认得出布局、内容还没同步完、没有打开的界面时给空。快照只读槽位，一格都不点：
     * 认不出的界面一格都不点是安全底线，"读得出槽"不构成任何点击的依据。
     */
    default Optional<UnrecognizedMenuSnapshot> unrecognizedSnapshot() {
        return Optional.empty();
    }

    /**
     * 一次分侧读数。
     *
     * @param channel               界面通道，认领与关闭都经它
     * @param slots                 布局判断的输入
     * @param containerSlotIds      容器那一侧的槽位号
     * @param playerSlotIds         角色背包那一侧的槽位号
     * @param playerInventoryIndices 与 playerSlotIds 对齐的角色背包格号（快捷栏 0-8、主背包 9-35）
     * @param containerSnapshots    与 containerSlotIds 对齐的快照
     * @param playerSnapshots       与 playerSlotIds 对齐的快照
     */
    record Reading(MenuChannel channel, MenuSlots slots,
                   List<Integer> containerSlotIds, List<Integer> playerSlotIds,
                   List<Integer> playerInventoryIndices,
                   List<SlotSnapshot> containerSnapshots, List<SlotSnapshot> playerSnapshots) {
        public Reading {
            if (channel == null || slots == null) throw new IllegalArgumentException("界面读数缺通道或槽位描述");
            if (containerSlotIds.size() != containerSnapshots.size()
                    || playerSlotIds.size() != playerSnapshots.size()
                    || playerSlotIds.size() != playerInventoryIndices.size()) {
                throw new IllegalArgumentException("槽位号与快照数量不一致");
            }
            containerSlotIds = List.copyOf(containerSlotIds);
            playerSlotIds = List.copyOf(playerSlotIds);
            playerInventoryIndices = List.copyOf(playerInventoryIndices);
            containerSnapshots = List.copyOf(containerSnapshots);
            playerSnapshots = List.copyOf(playerSnapshots);
        }

        /**
         * 容器那一侧装着什么、各几件：按带种类的物品写法合并（药水按种类分开），格子顺序在前的先列。
         * 世界记忆记箱子内容、use 列出界面内容、存完东西记一笔都读这一份。
         */
        public Map<String, Integer> containerContents() {
            Map<String, Integer> contents = new LinkedHashMap<>();
            for (SlotSnapshot snapshot : containerSnapshots) {
                if (!snapshot.isEmpty()) contents.merge(snapshot.key(), snapshot.count(), Integer::sum);
            }
            return contents;
        }

        /** 角色背包那一侧第一个装着匹配物品的槽位号，背包里没有匹配物时给 -1。 */
        public int matchingPlayerSlotId(Predicate<SlotSnapshot> wanted) {
            for (int i = 0; i < playerSnapshots.size(); i++) {
                SlotSnapshot snapshot = playerSnapshots.get(i);
                if (!snapshot.isEmpty() && wanted.test(snapshot)) {
                    return playerSlotIds.get(i);
                }
            }
            return -1;
        }

        /** 容器那一侧某个界面槽位号的快照；该槽不在容器那一侧时给空快照。 */
        public SlotSnapshot containerSnapshot(int slotId) {
            for (int i = 0; i < containerSlotIds.size(); i++) {
                if (containerSlotIds.get(i) == slotId) {
                    return containerSnapshots.get(i);
                }
            }
            return SlotSnapshot.empty();
        }
    }

    /**
     * 未识别界面关窗前抓下的只读现场：菜单类型，加上"不是角色背包的槽"里各有什么（按物品合并，槽位在前的先列）。
     * 这份分侧是近似：槽位背后不是角色背包就当容器那一侧，某些模组界面内嵌第二个容器或摆着非储物的格，
     * 会被算进这份清单，所以说"可能有"，不当成事实断言。菜单类型读不到注册 ID 时为空串。
     *
     * @param menuTypeId             菜单类型的注册 ID（不是方块 ID）
     * @param possibleContainerItems 不是角色背包的槽里的东西，按物品 ID 合计件数
     */
    record UnrecognizedMenuSnapshot(String menuTypeId, Map<String, Integer> possibleContainerItems) {
        public UnrecognizedMenuSnapshot {
            possibleContainerItems = Collections.unmodifiableMap(
                    new LinkedHashMap<>(Objects.requireNonNull(possibleContainerItems, "possibleContainerItems")));
        }
    }
}
