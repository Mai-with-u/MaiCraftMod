// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.ae2;

import org.maiwithu.maicraft.compat.ServerReplyField;

/**
 * ae2.device 服务端回答里的字段登记：客户端按名读取的每个键一条，键名与取值类型写在一处。
 * 服务端写读数（neoforge 侧）与客户端读回答都引用同一条，键名不再以独立字符串散在两延迟层。
 * 没登记的键是客户端不按名读、随回答整体透传的值。
 */
public final class Ae2DeviceReplyFields {

    /** 线缆部件或机器在网络里的投递优先级。 */
    public static final ServerReplyField PRIORITY = ServerReplyField.integer("priority");
    /** 红石发信器当前发出去的比较器值。 */
    public static final ServerReplyField REPORTING_VALUE = ServerReplyField.integer("reporting_value");
    /** 无线访问点上装的增幅卡张数。 */
    public static final ServerReplyField BOOSTERS = ServerReplyField.integer("boosters");
    /** 存储总线当前连着的容器说明。 */
    public static final ServerReplyField CONNECTED_TO = ServerReplyField.text("connected_to");
    /** ME IO 传输站有没有装红石卡。 */
    public static final ServerReplyField HAS_REDSTONE_CARD = ServerReplyField.flag("has_redstone_card");
    /** 元件工作台的复制模式。 */
    public static final ServerReplyField COPY_MODE = ServerReplyField.text("copy_mode");
    /** 元件工作台的模糊匹配模式。 */
    public static final ServerReplyField FUZZY_MODE = ServerReplyField.text("fuzzy_mode");
    /** P2P 通道当前是输出端还是输入端（服务端以 p2p_output 给出）。 */
    public static final ServerReplyField P2P_OUTPUT = ServerReplyField.flag("p2p_output");
    /** P2P 通道出入端的旧别名键。 */
    public static final ServerReplyField P2P_IS_OUTPUT = ServerReplyField.flag("p2p_is_output");
    /** P2P 通道出入端的另一别名键。 */
    public static final ServerReplyField IS_OUTPUT = ServerReplyField.flag("is_output");
    /** P2P 通道的 16 位无符号频率。 */
    public static final ServerReplyField P2P_FREQUENCY = ServerReplyField.integer("p2p_frequency");
    /** 元件工作台槽 0 里的元件物品 ID。 */
    public static final ServerReplyField CELL_ITEM = ServerReplyField.text("cell_item");
    /** 元件工作台元件槽的扁平别名键。 */
    public static final ServerReplyField CELL = ServerReplyField.text("cell");
    /** 存储总线的过滤物品列表。 */
    public static final ServerReplyField FILTERS = ServerReplyField.textList("filters");
    /** 升级卡物品 ID 列表（空槽为空串）。 */
    public static final ServerReplyField UPGRADES = ServerReplyField.textList("upgrades");
    /** 存储总线备料槽里的物品列表。 */
    public static final ServerReplyField STOCK = ServerReplyField.textList("stock");
    /** 通用配置槽：槽位号到"物品 x数量"文本的映射。 */
    public static final ServerReplyField CONFIG_SLOTS = ServerReplyField.any("config_slots");
    /** 通用配置槽的介质类型映射（item / fluid / chemical）。 */
    public static final ServerReplyField CONFIG_SLOT_TYPES = ServerReplyField.any("config_slot_types");
    /** 破坏面板附魔：附魔 ID 到等级的映射。 */
    public static final ServerReplyField ENCHANTMENTS = ServerReplyField.any("enchantments");

    /** 空间锚当前加载的区块数。 */
    public static final ServerReplyField LOADED_CHUNKS = ServerReplyField.integer("loaded_chunks");
    /** 空间锚按区块数算出的实时能耗。 */
    public static final ServerReplyField POWER_CONSUMPTION = ServerReplyField.integer("power_consumption");
    /** 空间锚的覆盖层模式。 */
    public static final ServerReplyField OVERLAY_MODE = ServerReplyField.text("overlay_mode");
    /** 全网各维度里空间锚加载区块数取最大之和。 */
    public static final ServerReplyField ALL_LOADED_WORLDS = ServerReplyField.integer("all_loaded_worlds");
    /** 全网空间锚加载区块总数。 */
    public static final ServerReplyField ALL_LOADED_CHUNKS = ServerReplyField.integer("all_loaded_chunks");
    /** 空间服务已占用的维度数。 */
    public static final ServerReplyField ALL_WORLDS = ServerReplyField.integer("all_worlds");
    /** 空间服务已占用的区块总数。 */
    public static final ServerReplyField ALL_CHUNKS = ServerReplyField.integer("all_chunks");
    /** 空间区域 X 向尺寸。 */
    public static final ServerReplyField X_SIZE = ServerReplyField.integer("x_size");
    /** 空间区域 Y 向尺寸。 */
    public static final ServerReplyField Y_SIZE = ServerReplyField.integer("y_size");
    /** 空间区域 Z 向尺寸。 */
    public static final ServerReplyField Z_SIZE = ServerReplyField.integer("z_size");
    /** 空间区域当前效率。 */
    public static final ServerReplyField EFFICIENCY = ServerReplyField.decimal("efficiency");
    /** 空间传输站网络当前存电。 */
    public static final ServerReplyField CURRENT_POWER = ServerReplyField.decimal("current_power");
    /** 空间传输站网络最大存电。 */
    public static final ServerReplyField MAX_POWER = ServerReplyField.decimal("max_power");
    /** 空间区域稳定所需能量。 */
    public static final ServerReplyField REQUIRED_POWER = ServerReplyField.integer("required_power");
    /** 空间传输站旁边有没有红石信号。 */
    public static final ServerReplyField REDSTONE_POWERED = ServerReplyField.flag("redstone_powered");
    /** 空间塔合围的区域是否有效。 */
    public static final ServerReplyField VALID_REGION = ServerReplyField.flag("valid_region");
    /** 空间塔当前在线的塔块数。 */
    public static final ServerReplyField PYLON_BLOCKS = ServerReplyField.integer("pylon_blocks");
    /** 空间塔稳定这个区域需要的塔块数。 */
    public static final ServerReplyField REQUIRED_PYLON_BLOCKS = ServerReplyField.integer("required_pylon_blocks");
    /** 量子环对端是否连通。 */
    public static final ServerReplyField PEER_CONNECTED = ServerReplyField.flag("peer_connected");
    /** 量子环对端是否跨维度。 */
    public static final ServerReplyField PEER_CROSS_DIMENSION = ServerReplyField.flag("peer_cross_dimension");
    /** 量子环对端所在维度 ID。 */
    public static final ServerReplyField PEER_DIMENSION = ServerReplyField.text("peer_dimension");
    /** 量子环的奇点频率。 */
    public static final ServerReplyField FREQUENCY = ServerReplyField.integer("frequency");
    /** 空间传输站输入槽的空间元件物品 ID。 */
    public static final ServerReplyField INPUT_CELL = ServerReplyField.text("input_cell");
    /** 空间传输站输出槽的空间元件物品 ID。 */
    public static final ServerReplyField OUTPUT_CELL = ServerReplyField.text("output_cell");
    /** 空间传输站输入元件最多存几个维度。 */
    public static final ServerReplyField INPUT_CELL_MAX_DIM = ServerReplyField.integer("input_cell_max_dim");
    /** 空间传输站输出元件最多存几个维度。 */
    public static final ServerReplyField OUTPUT_CELL_MAX_DIM = ServerReplyField.integer("output_cell_max_dim");
    /** 空间传输站输入元件分配的地块编号。 */
    public static final ServerReplyField INPUT_PLOT_ID = ServerReplyField.integer("input_plot_id");
    /** 空间传输站输出元件分配的地块编号。 */
    public static final ServerReplyField OUTPUT_PLOT_ID = ServerReplyField.integer("output_plot_id");
    /** 空间传输站输入元件锁定的地块尺寸。 */
    public static final ServerReplyField INPUT_PLOT_SIZE = ServerReplyField.text("input_plot_size");
    /** 空间传输站输出元件锁定的地块尺寸。 */
    public static final ServerReplyField OUTPUT_PLOT_SIZE = ServerReplyField.text("output_plot_size");

    private Ae2DeviceReplyFields() {
    }
}
