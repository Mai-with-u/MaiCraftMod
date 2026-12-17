// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.enderio;

import org.maiwithu.maicraft.compat.ServerReplyField;

/**
 * enderio.machine 服务端回答里的字段登记：合金炉的每个权威读数键一条，键名与取值类型写在一处。
 * 服务端读合金炉（neoforge 侧）与客户端读回答都引用同一条，键名不再以独立字符串散在两延迟层。
 */
public final class EnderIOReplyFields {

    /** 在不在干活：RUNNING 在干活 / IDLE 停着，与客户端方块 POWERED 一个口径。 */
    public static final ServerReplyField ACTIVITY = ServerReplyField.text("activity");
    /** 加工进度（0 到 1），不在加工为 0。 */
    public static final ServerReplyField PROGRESS = ServerReplyField.decimal("progress");
    /** 储能（µI，1 µI = 1 FE）。 */
    public static final ServerReplyField ENERGY_STORED = ServerReplyField.integer("energy_stored");
    /** 储能上限（µI），随电容等级二次方缩放。 */
    public static final ServerReplyField ENERGY_MAX = ServerReplyField.integer("energy_max");
    /** 熔炼模式：furnace 只熔炼 / all 都做 / alloys 只合金。 */
    public static final ServerReplyField MODE = ServerReplyField.text("mode");
    /** 电容槽现在的电容（"物品 ×数量"）；列表空 = 槽确实空着，与读不到分开。 */
    public static final ServerReplyField SLOTS_CAPACITOR = ServerReplyField.textList("slots_capacitor");
    /** 三个输入格现在的料（"物品 ×数量"）；槽位顺序没有意义，空格不列。 */
    public static final ServerReplyField SLOTS_INPUT = ServerReplyField.textList("slots_input");
    /** 输出格现在的产物（"物品 ×数量"）；列表空 = 格确实空着。 */
    public static final ServerReplyField SLOTS_OUTPUT = ServerReplyField.textList("slots_output");
    /** 机器自己的状态集合（缺电、缺电容这类），按 EnderIO 状态枚举原样给。 */
    public static final ServerReplyField STATES = ServerReplyField.textList("states");

    private EnderIOReplyFields() {
    }
}
