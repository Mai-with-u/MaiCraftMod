// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.advancedae;

import org.maiwithu.maicraft.compat.ServerReplyField;

/**
 * advanced_ae.device 服务端回答里的字段登记：反应仓的每个权威读数键一条，键名与取值类型写在一处。
 * 服务端读反应仓（neoforge 侧）与客户端读回答都引用同一条，键名不再以独立字符串散在两延迟层。
 */
public final class AdvancedAeReplyFields {

    /** 反应仓是否正在加工。 */
    public static final ServerReplyField WORKING = ServerReplyField.flag("working");
    /** 反应仓是否供电。 */
    public static final ServerReplyField POWERED = ServerReplyField.flag("powered");
    /** 反应仓网络节点是否在线。 */
    public static final ServerReplyField ACTIVE = ServerReplyField.flag("active");
    /** 输入槽（槽 1）当前流体 ID，空槽为 empty。 */
    public static final ServerReplyField INPUT_FLUID = ServerReplyField.text("input_fluid");
    /** 输出槽（槽 0）当前流体 ID，空槽为 empty。 */
    public static final ServerReplyField OUTPUT_FLUID = ServerReplyField.text("output_fluid");
    /** 输入槽流体存量（毫桶）。 */
    public static final ServerReplyField INPUT_FLUID_MB = ServerReplyField.integer("input_fluid_mb");
    /** 输出槽流体存量（毫桶）。 */
    public static final ServerReplyField OUTPUT_FLUID_MB = ServerReplyField.integer("output_fluid_mb");
    /** 输入槽流体容量（毫桶）。 */
    public static final ServerReplyField INPUT_FLUID_CAPACITY_MB = ServerReplyField.integer("input_fluid_capacity_mb");
    /** 输出槽流体容量（毫桶）。 */
    public static final ServerReplyField OUTPUT_FLUID_CAPACITY_MB = ServerReplyField.integer("output_fluid_capacity_mb");
    /** 当前加工已经过的刻数。 */
    public static final ServerReplyField PROCESSING_TIME = ServerReplyField.integer("processing_time");
    /** 当前配方总共要加工的刻数。 */
    public static final ServerReplyField MAX_PROCESSING_TIME = ServerReplyField.integer("max_processing_time");
    /** 缓冲电量（AE）。 */
    public static final ServerReplyField ENERGY_STORED = ServerReplyField.decimal("energy_stored");
    /** 缓冲电量上限（AE）。 */
    public static final ServerReplyField ENERGY_CAPACITY = ServerReplyField.decimal("energy_capacity");
    /** 是否缺电或输出阻塞告警。 */
    public static final ServerReplyField SHOW_WARNING = ServerReplyField.flag("show_warning");
    /** 输入物品槽快照（"物品 x数量"文本）。 */
    public static final ServerReplyField INPUT_ITEMS = ServerReplyField.textList("input_items");
    /** 输出物品槽快照（"物品 x数量"文本）。 */
    public static final ServerReplyField OUTPUT_ITEMS = ServerReplyField.textList("output_items");
    /** 允许输出的相对面名列表。 */
    public static final ServerReplyField OUTPUT_SIDES = ServerReplyField.textList("output_sides");

    /** 设置键：加工完是否自动输出。 */
    public static final String SETTING_AUTO_EXPORT = "auto_export";

    private AdvancedAeReplyFields() {
    }
}
