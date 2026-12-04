// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.extendedae;

import org.maiwithu.maicraft.compat.ServerReplyField;

/**
 * extendedae.device 服务端回答里的字段登记：扩展 AE 设备客户端按名读取的每个键一条，
 * 键名与取值类型写在一处。服务端读设备（neoforge 侧）与客户端读回答都引用同一条，
 * 键名不再以独立字符串散在两延迟层。
 */
public final class ExtendedAeReplyFields {

    /** 晶体组装器储罐当前流体 ID，空罐为 empty。 */
    public static final ServerReplyField TANK_FLUID = ServerReplyField.text("tank_fluid");
    /** 晶体组装器储罐流体存量（毫桶）。 */
    public static final ServerReplyField TANK_AMOUNT_MB = ServerReplyField.integer("tank_amount_mb");
    /** 晶体组装器储罐容量（毫桶）。 */
    public static final ServerReplyField TANK_CAPACITY_MB = ServerReplyField.integer("tank_capacity_mb");
    /** 设备在网络里的投递优先级。 */
    public static final ServerReplyField PRIORITY = ServerReplyField.integer("priority");
    /** 设备缓冲容量说明。 */
    public static final ServerReplyField INPUT_CAPACITY = ServerReplyField.text("input_capacity");
    /** 设备当前运行模式说明。 */
    public static final ServerReplyField MODE = ServerReplyField.text("mode");
    /** 允许输出的相对面名列表。 */
    public static final ServerReplyField OUTPUT_SIDES = ServerReplyField.textList("output_sides");

    /** 设置键：加工完是否自动输出。 */
    public static final String SETTING_AUTO_EXPORT = "auto_export";
    /** 设置键：分子组装室满载时的处理方式。 */
    public static final String SETTING_BLOCKING_MODE = "blocking_mode";
    /** 设置键：配料缓冲满时的处理方式。 */
    public static final String SETTING_FULLNESS_MODE = "fullness_mode";
    /** 设置键：压印器各面是否分开进出。 */
    public static final String SETTING_INSCRIBER_SEPARATE_SIDES = "inscriber_separate_sides";
    /** 设置键：样板供应器的合成锁定模式。 */
    public static final String SETTING_LOCK_CRAFTING_MODE = "lock_crafting_mode";
    /** 设置键：设备运行模式。 */
    public static final String SETTING_OPERATION_MODE = "operation_mode";
    /** 设置键：是否在样板访问终端里显示。 */
    public static final String SETTING_PATTERN_ACCESS_TERMINAL = "pattern_access_terminal";

    private ExtendedAeReplyFields() {
    }
}
