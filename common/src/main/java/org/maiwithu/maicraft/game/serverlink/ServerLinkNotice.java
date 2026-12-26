// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.serverlink;

/**
 * 服务端 MaiCraft 白名单变动后发给玩家本人的本地聊天栏提示：只在这台客户端显示，不发聊天包，
 * 别人看不到。加进白名单后重新握手成功、在线被移出白名单，各提示一句；正常入服一次握手成功不提示。
 */
public enum ServerLinkNotice {
    /** 服主把这个号加进 MaiCraft 白名单，客户端当场重新握手成功，MaiCraft 功能接入。 */
    ADMITTED("已加入 MaiCraft 白名单，MaiCraft 已接入。"),
    /** 服主把这个号移出 MaiCraft 白名单，MaiCraft 功能停用。 */
    REMOVED("该账号已移出 MaiCraft 白名单，MaiCraft 功能已停用。");

    private final String message;

    ServerLinkNotice(String message) { this.message = message; }

    /** 聊天栏显示的提示句。 */
    public String message() { return message; }
}
