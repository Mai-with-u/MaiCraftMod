// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.serverlink;

/**
 * 握手确认迟迟没完成时的处置判断：服务器没装 MaiCraft 就断开连接、断线画面让服主安装；
 * 服务器装了只是这个号没进 MaiCraft 白名单，就留在服里照常游玩，等服主加名单后自动接入。
 * 判断只按握手处境给结论，断线与提示由会话按结论动手，输入输出都是普通值，离线可直接测。
 */
public enum ConfirmationTimeoutDecision {
    /** 服务器没装兼容的 MaiCraft：断开连接，断线画面写清找服主安装。 */
    DISCONNECT_TO_ASK_INSTALL("未能确认服务器的 MaiCraft 支持，已断开连接。\n请让服主安装兼容的 MaiCraft；普通玩家客户端无需安装。"),
    /** 服务器装了，这个号没进 MaiCraft 白名单：不断线，聊天栏提示一句等准入，此后 MaiCraft 功能保持停用。 */
    STAY_TO_WAIT_ADMISSION("服务器没有将该账号加入 MaiCraft 白名单，MaiCraft 功能已停用。"
            + "请服主执行 /mai <玩家名> 加入白名单；加入后会自动接入，不用重进服务器。");

    private final String message;

    ConfirmationTimeoutDecision(String message) { this.message = message; }

    /** 结论携带的说明：断线画面的文字，或聊天栏里的一次提示句。 */
    public String message() { return message; }

    /** 握手被拒的原因是没进 MaiCraft 白名单时留在服务器等准入；其余按服务器没装 MaiCraft 断开。 */
    public static ConfirmationTimeoutDecision of(boolean deniedBecauseNotWhitelisted) {
        return deniedBecauseNotWhitelisted ? STAY_TO_WAIT_ADMISSION : DISCONNECT_TO_ASK_INSTALL;
    }
}
