// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.touhoulittlemaid;

import net.minecraft.world.entity.player.Player;

/**
 * 车万女仆的写端（双端通用）：客户端经车万女仆网络包与界面操作执行；
 * 服务端角色直接调用车万女仆服务端公开 API 完成皮肤、工作与设置修改，强依赖客户端屏幕的对话框操作安全跳过。
 * 只翻译，不判断；站位、对准、等确认由调用方负责。实现在 NeoForge 一侧。
 */
public interface MaidActions {

    /** 发打开对话框的包（真人对着自己的女仆按聊天键时车万女仆发的那一个）；服务端核对过才回话开框。 */
    void openDialog(int entityId);

    /** 带角色上下文打开对话框：纯服务端模式无客户端对话框界面时安全跳过。 */
    default void openDialog(Player player, int entityId) {
        openDialog(entityId);
    }

    /** 往眼前的对话框里一个字一个字打进去（照真人按键的字符事件）。 */
    void typeIntoDialog(String text);

    /** 在眼前的对话框里按回车：对话框自己把话发出去并关上。 */
    void pressEnterInDialog();

    /** 关掉眼前的对话框（和按 Esc 一样，里面的字不发）。 */
    void closeDialog();

    /** 发换皮肤的包（真人在她的皮肤界面里点一个皮肤时发的那一个）。 */
    void setSkin(int entityId, String skinId);

    /** 带角色上下文修改女仆皮肤：服务端角色直接改模型并触发进度，客户端发换皮肤包。 */
    default void setSkin(Player player, int entityId, String skinId) {
        setSkin(entityId, skinId);
    }

    /** 发换工作的包（真人在她界面的工作列表里点一项时发的那一个）。 */
    void setWork(int entityId, String workId);

    /** 带角色上下文切换女仆工作：服务端角色校验事件与条件后直接切换，客户端发换工作包。 */
    default void setWork(Player player, int entityId, String workId) {
        setWork(entityId, workId);
    }

    /**
     * 发她的设置包（真人在她界面里点驻守、拾取、骑乘、班次按钮时发的那一个）：四项一起发，不改的照她此刻的值带上。
     *
     * @param stayInArea 驻守为 true，跟着主人为 false
     */
    void setConfig(int entityId, boolean stayInArea, boolean pickup, boolean rideable, MaidState.Shift shift);

    /** 带角色上下文修改女仆驻守、拾取、骑乘与班次：服务端角色校验维度与距离后直接生效，客户端发设置包。 */
    default void setConfig(Player player, int entityId, boolean stayInArea, boolean pickup, boolean rideable,
            MaidState.Shift shift) {
        setConfig(entityId, stayInArea, pickup, rideable, shift);
    }

    /** 关掉日程点确认屏。 */
    void closeSchedulePosScreen();
}
