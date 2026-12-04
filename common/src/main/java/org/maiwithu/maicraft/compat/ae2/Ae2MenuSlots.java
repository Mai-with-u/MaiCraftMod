// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.ae2;

import java.util.List;

import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;

/**
 * AE2 界面的槽位语义查询与通用发包接口：按 AE2 的 SlotSemantic 名称查当前打开菜单的槽位编号
 * （彻底规避携带网络工具箱时动态插入 9 个 TOOLBOX 槽造成的格号偏移），并统一发送配置按钮、
 * 幽灵过滤槽、界面动作与子界面切换包。实现类在 NeoForge 读写实现，直接调 AE2 公开接口。
 */
public interface Ae2MenuSlots {

    /** 没接读写实现时的空实现：查不到任何语义槽位，也不向服务端发包。 */
    Ae2MenuSlots NONE = new Ae2MenuSlots() {
        @Override public boolean isAe2MenuOpen() { return false; }
        @Override public List<Integer> slotsOf(String semanticId) { return List.of(); }
        @Override public boolean sendConfigButton(String settingName, boolean backwards) { return false; }
        @Override public boolean sendSetFilter(int slotIndex, ItemStack stack) { return false; }
        @Override public boolean sendNoArgAction(String actionName) { return false; }
        @Override public boolean sendIntAction(String actionName, int value) { return false; }
        @Override public boolean sendLongAction(String actionName, long value) { return false; }
        @Override public boolean sendBooleanAction(String actionName, boolean value) { return false; }
        @Override public boolean sendStringAction(String actionName, String value) { return false; }
        @Override public boolean sendRawJsonAction(String actionName, String jsonPayload) { return false; }
        @Override public boolean openSubMenu(String menuTypeId) { return false; }
        @Override public boolean returnToParentMenu() { return false; }
    };

    /** 当前角色打开的界面是不是 AE2 的菜单（客户端无参兜底）。 */
    boolean isAe2MenuOpen();

    /** 指定角色打开的界面是不是 AE2 的菜单（双端通用）。 */
    default boolean isAe2MenuOpen(Player player) { return isAe2MenuOpen(); }

    /**
     * 查询当前打开的 AE2 菜单里指定语义名称对应的槽位编号列表（客户端无参兜底）。
     */
    List<Integer> slotsOf(String semanticId);

    /** 查询指定角色当前打开的 AE2 菜单里指定语义名称对应的槽位编号列表（双端通用）。 */
    default List<Integer> slotsOf(Player player, String semanticId) { return slotsOf(semanticId); }

    /** 发送配置按钮包（循环切换当前界面目标对象的枚举设置）；未打开 AE2 菜单或设置名未知返回 false。 */
    boolean sendConfigButton(String settingName, boolean backwards);

    /** 为指定角色切换 AE2 界面配置按钮（客户端发包，服务端直调权威包处理）。 */
    default boolean sendConfigButton(Player player, String settingName, boolean backwards) {
        return sendConfigButton(settingName, backwards);
    }

    /** 给指定幽灵过滤槽写入过滤物品（传空堆叠即清空）。 */
    boolean sendSetFilter(int slotIndex, ItemStack stack);

    /** 为指定角色向幽灵过滤槽写入过滤物品（客户端发包，服务端直调权威包处理）。 */
    default boolean sendSetFilter(Player player, int slotIndex, ItemStack stack) {
        return sendSetFilter(slotIndex, stack);
    }

    /** 向当前打开的 AE2 菜单发送无参界面动作（例如 clear、partition、encode、cancelCrafting）。 */
    boolean sendNoArgAction(String actionName);

    /** 为指定角色发送无参 AE2 界面动作（客户端发包，服务端直调权威包处理）。 */
    default boolean sendNoArgAction(Player player, String actionName) { return sendNoArgAction(actionName); }

    /** 向当前打开的 AE2 菜单发送整数参数的界面动作（例如 setPriority、setAmount、selectCpu）。 */
    boolean sendIntAction(String actionName, int value);

    /** 为指定角色发送整数参数的 AE2 界面动作（双端通用）。 */
    default boolean sendIntAction(Player player, String actionName, int value) {
        return sendIntAction(actionName, value);
    }

    /** 向当前打开的 AE2 菜单发送长整型参数的界面动作（例如 setReportingValue）。 */
    boolean sendLongAction(String actionName, long value);

    /** 为指定角色发送长整型参数的 AE2 界面动作（双端通用）。 */
    default boolean sendLongAction(Player player, String actionName, long value) {
        return sendLongAction(actionName, value);
    }

    /** 向当前打开的 AE2 菜单发送布尔参数的界面动作（例如 setSubstitution、setFluidSubstitution）。 */
    boolean sendBooleanAction(String actionName, boolean value);

    /** 为指定角色发送布尔参数的 AE2 界面动作（双端通用）。 */
    default boolean sendBooleanAction(Player player, String actionName, boolean value) {
        return sendBooleanAction(actionName, value);
    }

    /** 向当前打开的 AE2 菜单发送字符串参数的界面动作（例如 setName 等服务端注册为 String 的动作）。 */
    boolean sendStringAction(String actionName, String value);

    /** 为指定角色发送字符串参数的 AE2 界面动作（双端通用）。 */
    default boolean sendStringAction(Player player, String actionName, String value) {
        return sendStringAction(actionName, value);
    }

    /**
     * 向当前打开的 AE2 菜单发送已序列化 JSON 载荷的界面动作（用于枚举或 ResourceLocation 等对象参数）。
     */
    boolean sendRawJsonAction(String actionName, String jsonPayload);

    /** 为指定角色发送 JSON 载荷的 AE2 界面动作（客户端发包，服务端直调权威包处理）。 */
    default boolean sendRawJsonAction(Player player, String actionName, String jsonPayload) {
        return sendRawJsonAction(actionName, jsonPayload);
    }

    /** 从当前打开的 AE2 菜单切到指定注册 ID 的子界面（例如 ae2:priority、ae2:craftingstatus）。 */
    boolean openSubMenu(String menuTypeId);

    /** 为指定角色切到指定注册 ID 的 AE2 子界面（客户端发包，服务端直调权威包处理）。 */
    default boolean openSubMenu(Player player, String menuTypeId) { return openSubMenu(menuTypeId); }

    /** 从当前打开的 AE2 子界面返回上一级主界面。 */
    boolean returnToParentMenu();

    /** 为指定角色从当前打开的 AE2 子界面返回上一级主界面（客户端发包，服务端直调权威包处理）。 */
    default boolean returnToParentMenu(Player player) { return returnToParentMenu(); }
}
