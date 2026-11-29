// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.kernel.event;

/**
 * 角色本次会话所处的运行模式：区分直播客户端执行端与纯服务端角色执行端，
 * 作为跨端归档锚点的一部分随生命周期与世界记忆事件输出。
 */
public enum RuntimeMode {
    /** 真实游戏客户端登录运行的模式。 */
    CLIENT,
    /** 无需启动客户端、在服务端内模拟角色运行的模式。 */
    SERVER_BOT
}
