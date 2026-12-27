// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.mcp.tool;

import java.util.Locale;

/**
 * MCP 工具调用失败的种类：小而稳定，LLM 和宿主按它决定怎么改请求再试。
 *
 * <p>这是"工具调用失败"，不是"任务失败"：目标已经下达、做着做着没做成，走任务结果，不走这里。
 */
public enum ErrorCode {
    /** 参数不对：缺了、类型不对、取值超出范围、不认识的字段；fields 里逐条写明。 */
    INVALID_PARAMETER,
    /** 没有这个能力；message 里附上相近的能力名。 */
    UNKNOWN_ABILITY,
    /** 编号不存在：目标编号、计划编号、资料地址，或者结束太久已经不保留。 */
    UNKNOWN_ID,
    /** 角色不在世界里（在主菜单、正在进入世界、已断线），这时不能看也不能做。 */
    NOT_IN_WORLD,
    /** 这会儿腾不出手处理这次请求（客户端线程迟迟没轮到它，或者同时在做的联网查询满了），稍后再试。 */
    BUSY,
    /** 手上的目标未获准替换，或角色正在先安全停手。这次没有接手新目标。 */
    MAIN_GOAL_CONFLICT,
    /**
     * 要的东西这一次拿不到：联网查询关着、连不上、超时、站点不让读或改版读不出，或者游戏这一秒没画出新的一帧画面；
     * message 写明是哪一种、接着怎么办。不说明那样东西不存在。
     */
    UNAVAILABLE,
    /**
     * 这个账号没进本服务器的 MaiCraft 白名单：服务端认得出这个号，缺的是名单权限，服务端读数与交互都不可用。
     * 与 {@link #UNAVAILABLE} 分开：等是等不来的，要服主把账号加进白名单才恢复；加名单后自动恢复，不用重进服务器。
     */
    NOT_WHITELISTED("该账号未加入本服务器的 MaiCraft 白名单，服务端读数与交互不可用；"
            + "请让服主执行 /mai <玩家名> 加入白名单，加入后自动恢复，不用重进服务器。"),
    /** 算出来的回答比单次上限还大，这次整体不返回数据：把查询收窄（更具体的关键词或对象、分次问）再试。 */
    TOO_LARGE,
    /** 程序出错，不是请求写错了，也不是游戏里发生了什么。 */
    INTERNAL_ERROR;

    /** 统一固定说法的错误码在这里带默认说明；其余错误码的 message 由调用方按现场给。 */
    private final String defaultMessage;

    ErrorCode() { this.defaultMessage = null; }

    ErrorCode(String defaultMessage) { this.defaultMessage = defaultMessage; }

    /** 这类错误的固定说明；没有固定说法的错误码为 null，message 由调用方给。 */
    public String defaultMessage() {
        return defaultMessage;
    }

    /** 返回给调用方的写法，例如 {@code invalid_parameter}。 */
    public String wireName() {
        return name().toLowerCase(Locale.ROOT);
    }
}
