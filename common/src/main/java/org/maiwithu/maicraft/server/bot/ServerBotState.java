// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.server.bot;

/**
 * 服务端角色与真人客户端共享同一账号时的在线态枚举。
 *
 * <p>同一角色 UUID 在同一时刻只处于这四种状态之一，用于防止真人客户端与服务端角色同时在线，
 * 并在真人登录抢占时显式表达正在落盘与交接的过渡态。
 */
public enum ServerBotState {
    /** 角色离线：真人客户端与服务端角色均未在线，允许按策略唤醒服务端角色。 */
    OFFLINE("offline"),
    /** 真人客户端在线：禁止唤醒服务端角色，避免踢出真人或产生重影。 */
    CLIENT_ONLINE("client_online"),
    /** 服务端角色在线：由服务端模拟玩家驻留世界并接受控制输入。 */
    SERVER_BOT_ONLINE("server_bot_online"),
    /** 原子交接中：服务端角色正在执行收尾回调、落盘并退出世界，随后放行真人登录。 */
    HANDING_OVER("handing_over");

    private final String wireName;

    ServerBotState(String wireName) {
        this.wireName = wireName;
    }

    /** 对外接口与状态快照使用的小写标识名。 */
    public String wireName() {
        return wireName;
    }

    /** 当前是否正由服务端角色驻留在线。 */
    public boolean isBotOnline() {
        return this == SERVER_BOT_ONLINE;
    }

    /** 当前是否可接收新的服务端角色唤醒请求。 */
    public boolean canWake() {
        return this == OFFLINE;
    }
}
