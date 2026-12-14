// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.ae2;

import java.util.List;

import org.maiwithu.maicraft.compat.ServerReplyField;

/**
 * ae2.network 服务端回答里的字段登记：客户端按名读取的每个键一条，键名与取值类型写在一处。
 * 客户端折读数（ME 网络读取器的汇总折叠）引用这里的登记；服务端写读数（server 侧）目前仍写字面量——
 * server 不引 compat，编译期两端共登记做不到，由对照测试钉住两端一致。
 * 回答分两层：顶层的标量读数客户端逐项收进网络读数表；以数组出现的读数键只有登记过的
 * 才会被逐项折成可读文本（漏登记整个字段会被丢），所以数组键连同它元素里的行键一起登记。
 */
public final class MeNetworkReplyFields {

    /** 这张网的编号：同一张网在这次服务器运行里问几次都一样。 */
    public static final ServerReplyField GRID = ServerReplyField.text("grid");
    /** 网上节点的个数（设备、线缆、部件）。 */
    public static final ServerReplyField NODES = ServerReplyField.integer("nodes");
    /** 控制器的情况：none 没有、online 正常、conflict 摆法不对。 */
    public static final ServerReplyField CONTROLLER = ServerReplyField.text("controller");
    /** 网络是否正在重新分配频道（刚接上、刚改过）。 */
    public static final ServerReplyField BOOTING = ServerReplyField.flag("booting");
    /** 频道模式：default、x2、x3、x4、infinite。 */
    public static final ServerReplyField CHANNEL_MODE = ServerReplyField.text("channel_mode");
    /** 这张网已经用了几个频道。 */
    public static final ServerReplyField CHANNELS_USED = ServerReplyField.integer("channels_used");
    /** 没有控制器时这张网最多几个频道。 */
    public static final ServerReplyField AD_HOC_LIMIT = ServerReplyField.integer("ad_hoc_limit");
    /** 没有控制器的网出的问题：too_many_channels 频道超了、nested_p2p_tunnel；没有为空串。 */
    public static final ServerReplyField AD_HOC_PROBLEM = ServerReplyField.text("ad_hoc_problem");
    /** 网络有没有电。 */
    public static final ServerReplyField POWERED = ServerReplyField.flag("powered");
    /** 网络能量存量（AE）。 */
    public static final ServerReplyField ENERGY_STORED = ServerReplyField.decimal("energy_stored");
    /** 网络能量上限（AE）。 */
    public static final ServerReplyField ENERGY_MAX = ServerReplyField.decimal("energy_max");
    /** 网络存储里有几种东西。 */
    public static final ServerReplyField STORED_TYPES = ServerReplyField.integer("stored_types");
    /** 网络存储里一共多少件（流体按 AE2 的计量）。 */
    public static final ServerReplyField STORED_AMOUNT = ServerReplyField.integer("stored_amount");
    /** 网里有几个合成 CPU。 */
    public static final ServerReplyField CRAFTING_CPUS = ServerReplyField.integer("crafting_cpus");
    /** 其中几个合成 CPU 正忙。 */
    public static final ServerReplyField CRAFTING_BUSY = ServerReplyField.integer("crafting_busy");
    /** 网络平均能量输入（AE/t）。 */
    public static final ServerReplyField POWER_INJECTION = ServerReplyField.decimal("power_injection");
    /** 网络平均能量消耗（AE/t）。 */
    public static final ServerReplyField POWER_USAGE = ServerReplyField.decimal("power_usage");
    /** 频道本身消耗的能量（AE/t）。 */
    public static final ServerReplyField CHANNEL_POWER = ServerReplyField.decimal("channel_power");
    /** 网内存储的化学品种类总数（仅统计 appmek:chemical）。 */
    public static final ServerReplyField CHEMICAL_TYPES = ServerReplyField.integer("chemical_types");

    /** 按设备分组的耗电与发电清单（对象数组，客户端逐组折成一行文本）。 */
    public static final ServerReplyField MACHINES = ServerReplyField.any("machines");
    /** 各台合成 CPU 的状态与作业明细（对象数组，客户端逐台折成一行文本）。 */
    public static final ServerReplyField CPUS = ServerReplyField.any("cpus");
    /** 按样板容器分组的汇总与主产出清单（对象数组，客户端逐组折成一行文本）。 */
    public static final ServerReplyField PATTERN_CONTAINERS = ServerReplyField.any("pattern_containers");
    /** 网内化学品存量清单（对象数组，客户端逐项折成一行文本）。 */
    public static final ServerReplyField STORED_CHEMICALS = ServerReplyField.any("stored_chemicals");

    /** machines 数组元素里客户端按名读取的行键。 */
    public static final ServerReplyField MACHINE_NAME = ServerReplyField.text("name");
    /** machines 数组元素里这一组设备的台数。 */
    public static final ServerReplyField MACHINE_COUNT = ServerReplyField.integer("count");
    /** machines 数组元素里这一组的空载总耗电（AE/t）。 */
    public static final ServerReplyField MACHINE_IDLE_POWER = ServerReplyField.decimal("idle_power");
    /** machines 数组元素里这一组的总发电能力（AE/t）。 */
    public static final ServerReplyField MACHINE_GENERATION_CAPACITY = ServerReplyField.decimal("generation_capacity");
    /** machines 数组元素里这一组是否因缺频道离线。 */
    public static final ServerReplyField MACHINE_MISSING_CHANNEL = ServerReplyField.flag("missing_channel");

    /** cpus 数组元素里 CPU 的网内顺序编号（从 0 起），缺编号的台折不出。 */
    public static final ServerReplyField CPU_SERIAL = ServerReplyField.integer("serial");
    /** cpus 数组元素里 CPU 的自定义名，未命名为空串。 */
    public static final ServerReplyField CPU_NAME = ServerReplyField.text("name");
    /** cpus 数组元素里 CPU 的可用合成存储字节数。 */
    public static final ServerReplyField CPU_STORAGE = ServerReplyField.integer("storage");
    /** cpus 数组元素里 CPU 的协处理器并行线程数。 */
    public static final ServerReplyField CPU_CO_PROCESSORS = ServerReplyField.integer("co_processors");
    /** cpus 数组元素里 CPU 的自动调度模式：any / player_only / machine_only。 */
    public static final ServerReplyField CPU_MODE = ServerReplyField.text("mode");
    /** cpus 数组元素里 CPU 是否正在执行合成作业。 */
    public static final ServerReplyField CPU_BUSY = ServerReplyField.flag("busy");
    /** cpus 数组元素里 CPU 当前最终产物的标识与数量摘要，空闲为空串。 */
    public static final ServerReplyField CPU_CURRENT_JOB = ServerReplyField.text("current_job");
    /** cpus 数组元素里 CPU 本个作业的总计划产出数量。 */
    public static final ServerReplyField CPU_TOTAL_ITEMS = ServerReplyField.integer("total_items");
    /** cpus 数组元素里 CPU 当前作业是否已暂停调度。 */
    public static final ServerReplyField CPU_SUSPENDED = ServerReplyField.flag("suspended");
    /** cpus 数组元素里 CPU 是否因网络存储满溢而退不回物品。 */
    public static final ServerReplyField CPU_CANT_STORE = ServerReplyField.flag("cant_store");

    /** pattern_containers 数组元素里这一组的分组显示名，缺组名的折不出。 */
    public static final ServerReplyField PATTERN_NAME = ServerReplyField.text("name");
    /** pattern_containers 数组元素里这一组已放样板的槽位数。 */
    public static final ServerReplyField PATTERN_USED_SLOTS = ServerReplyField.integer("used_slots");
    /** pattern_containers 数组元素里这一组的样板总槽位数。 */
    public static final ServerReplyField PATTERN_TOTAL_SLOTS = ServerReplyField.integer("total_slots");
    /** pattern_containers 数组元素里各张样板的主产出标识列表。 */
    public static final ServerReplyField PATTERN_OUTPUTS = ServerReplyField.textList("outputs");

    /** stored_chemicals 数组元素里一项化学品的标识。 */
    public static final ServerReplyField STOCK_ID = ServerReplyField.text("id");
    /** stored_chemicals 数组元素里一项化学品的存量（mB）。 */
    public static final ServerReplyField STOCK_AMOUNT = ServerReplyField.integer("amount");

    private MeNetworkReplyFields() {
    }

    /** 顶层的标量读数键：客户端逐项收进网络读数表（元数据键 found 不在此列）。 */
    public static List<ServerReplyField> topLevel() {
        return List.of(GRID, NODES, CONTROLLER, BOOTING, CHANNEL_MODE, CHANNELS_USED,
                AD_HOC_LIMIT, AD_HOC_PROBLEM, POWERED, ENERGY_STORED, ENERGY_MAX,
                STORED_TYPES, STORED_AMOUNT, CRAFTING_CPUS, CRAFTING_BUSY,
                POWER_INJECTION, POWER_USAGE, CHANNEL_POWER, CHEMICAL_TYPES);
    }

    /** 以数组出现的读数键（对象数组，客户端逐项折成一行文本）。 */
    public static List<ServerReplyField> arrays() {
        return List.of(MACHINES, CPUS, PATTERN_CONTAINERS, STORED_CHEMICALS);
    }

    /** machines 数组元素里客户端按名读取的行键。 */
    public static List<ServerReplyField> machineRows() {
        return List.of(MACHINE_NAME, MACHINE_COUNT, MACHINE_IDLE_POWER,
                MACHINE_GENERATION_CAPACITY, MACHINE_MISSING_CHANNEL);
    }

    /** cpus 数组元素里客户端按名读取的行键。 */
    public static List<ServerReplyField> cpuRows() {
        return List.of(CPU_SERIAL, CPU_NAME, CPU_STORAGE, CPU_CO_PROCESSORS, CPU_MODE,
                CPU_BUSY, CPU_CURRENT_JOB, CPU_TOTAL_ITEMS, CPU_SUSPENDED, CPU_CANT_STORE);
    }

    /** pattern_containers 数组元素里客户端按名读取的行键。 */
    public static List<ServerReplyField> patternRows() {
        return List.of(PATTERN_NAME, PATTERN_USED_SLOTS, PATTERN_TOTAL_SLOTS, PATTERN_OUTPUTS);
    }

    /** stored_chemicals 数组元素里客户端按名读取的行键。 */
    public static List<ServerReplyField> stockRows() {
        return List.of(STOCK_ID, STOCK_AMOUNT);
    }
}
