// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.kernel.param;

import java.util.Map;
import java.util.Set;

/**
 * 参数名表：同一个概念全接口只有一个名字，一个名字也只有一种意思。
 *
 * <p>能力声明参数时，参数名必须先登记在这里，否则创建参数规格时直接报错。
 * 这样 LLM 学会一个名字就能在所有能力里通用，不用逐个能力去猜"范围"叫 radius 还是 search_radius。
 *
 * <p>确实需要新概念时：先确认现有名字表达不了，在这里加一行写清含义，同步更新对外接口文档，再在能力里使用。
 */
public final class ParamNames {
    private static final Map<String, String> MEANINGS = Map.ofEntries(
            Map.entry("survey_only", "只勘查蓝图落地后的影响，不施工"),
            Map.entry("confirm_site", "只同意原蓝图在原位置的这批施工影响"),
            Map.entry("query", "查找文字，查网络存货时可给物品名、物品 ID 片段或完整物品标签"),
            Map.entry("limit", "本次最多列几项，网络存货按每台终端计算"),
            Map.entry("item", "物品 ID，或 # 开头的物品标签"),
            Map.entry("potion", "药水种类（药水注册表 ID，例如 minecraft:fire_resistance、minecraft:long_fire_resistance）：药水瓶的物品 ID 分不出是哪种药水，点名时另写"),
            Map.entry("jobs", "生产单，每项给机器坐标、物品、件数和前置任务编号"),
            Map.entry("items", "一律对象数组，每项 {item, 第二键按能力}：拿东西 obtain=count（再多拿几件）、预留 reserve=at_least（身上各留够几件）、存东西 deposit=count（只存几件，省略即存全部）"),
            Map.entry("block", "方块 ID，或 # 开头的方块标签"),
            Map.entry("blocks", "多个方块 ID 或方块标签"),
            Map.entry("entity", "实体类型 ID，可给一个或几种"),
            Map.entry("structure", "要找的结构 ID（命名空间 id），例如 minecraft:village_plains"),
            Map.entry("count", "这次要多做多少：拿东西就是再多拿几件（不是背包里的总数），做动作就是做几次"),
            Map.entry("radius", "工作或搜索范围，单位格"),
            Map.entry("spar", "fight 用：和点名的一位玩家友好切磋，打到停手线或对方停手为止"),
            Map.entry("stop_at_health", "切磋的停手线，单位血量点（一颗心 2 点）；0 是打到有人倒下"),
            Map.entry("max_distance", "出行或搜索的最远距离，单位格"),
            Map.entry("max_seconds", "最多花多少秒"),
            Map.entry("strict_arrival", "出行要不要严格到达：true 时目的地落在水里等站不住的地方就失败并给建议落点，false（默认）时自动挪到能站的岸格算到达"),
            Map.entry("operation", "一个能力内部的几种操作选哪一种，例如 enable、disable、status"),
            Map.entry("via", "指定途径，例如拿东西时指定合成、烧炼或采掘"),
            Map.entry("prefer", "倾向用的材料（物品 ID 或 # 标签的列表）：几种做法都行时用到它们、且它们还拿得到的排前面，只影响先后"),
            Map.entry("recipe", "点名的配方注册 ID（lookup 查配方时每条给的）：给了就只按这条做，缺料时按它报缺什么，不换别的做法"),
            Map.entry("drops_from", "掉落线索：要的东西从哪些方块挖得到、哪些生物打得到（方块 ID、# 方块标签或实体类型 ID 的列表）"),
            Map.entry("text", "要发送或书写的文字"),
            Map.entry("move", "五子棋这一手下在哪（记谱写法）：列 A–O（站在你这一侧从左到右）加行 1–15（离你最近的是 1），例如 H8"),
            Map.entry("message", "要说的一句话：不给 target 发到游戏聊天、对全体玩家可见；给了 target 是对那只生物说"),
            Map.entry("name", "名字，例如要记住的地点名"),
            Map.entry("book_slot", "铁砧右侧要用的附魔书所在的背包格号（0~35）"),
            Map.entry("max_levels", "这次允许在铁砧上消耗的经验等级上限，省略只预览"),
            Map.entry("distance", "保持的距离，单位格，例如跟随时与目标相隔几格"),
            Map.entry("after_seconds", "从现在起过多少秒（游戏时间）：timer 过了这么久叫你"),
            Map.entry("note", "到点时原样带回给你的一句备注：写清到时要看什么、做什么决定"),
            Map.entry("timer_id", "计时编号：timer 设下时结果里给的数字，取消时用"),
            Map.entry("slot", "装备与卸下的目标栏位：mainhand / offhand / head / chest / legs / feet / armor（armor 只配合卸下）"),
            Map.entry("drawing", "建筑图纸的正文（JSON 对象）：材料表、对象、组件"),
            Map.entry("design_id", "设计编号：design 创建或修改图纸后返回的 UUID"),
            Map.entry("edits", "对图纸按名合并的修改（JSON 对象）：objects、materials、components、remove_objects、remove_components、block_state_axes、overlap_policy、name"),
            Map.entry("page", "分页看结果时的页码，从 0 起"),
            Map.entry("format", "导出文件的格式：json / nbt"),
            Map.entry("rotation", "蓝图落地时绕锚点转多少度：0 / 90 / 180 / 270"),
            Map.entry("cells", "逐格蓝图（JSON 数组）：每项 offset [x,y,z]、block、可选 properties；block 为 minecraft:air 表示清空"),
            Map.entry("file", "schematics 目录下的结构文件名"),
            Map.entry("inventory_slot", "背包里的第几格（0~35，副手 40）：同一种物品有几件时指定哪一件"),
            Map.entry("anchor", "蓝图原点落在哪一格 {x,y,z}：target 指的是别的东西（例如蓝图加农炮）时另给"),
            Map.entry("floor", "坐电梯去哪一层：楼层名，或 top / bottom / up / down"),
            Map.entry("vehicle", "开哪辆载具：物理结构的观察编号 s#"),
            Map.entry("inputs", "试按载具时逐条按的输入：[{control, ticks}]，control 是控制件和键，ticks 按住几刻"),
            Map.entry("cruise_altitude", "飞艇、固定翼的巡航高度（船底的世界 y）"),
            Map.entry("balance", "看载具时要不要受力：forces 两种情况往哪边倒 / ballast 再给配重建议"),
            Map.entry("properties", "只放一格时要求的方块状态属性（JSON 对象），例如 {\"facing\":\"north\"}"),
            Map.entry("quest", "任务书里任务的编号（16 位十六进制，FTB 任务）"),
            Map.entry("requirement", "任务里一条要求的编号（任务书资料的条目页里给的）"),
            Map.entry("reward", "一个任务自己的根奖励编号；奖池里的子奖励不是能单独领的奖励"),
            Map.entry("choice", "领选择奖励时选哪个候选（能力提问时列出的候选编号）"),
            Map.entry("blueprint", "机器蓝图（JSON 对象）：cells 逐格、parts 部件、installations 安装段、settings 装后设置、processes 声明工序"),
            Map.entry("settings", "要改成的设置（JSON 对象）：键是目标认的设置项（机器的、载具操纵表的、女仆的），值写字符串"),
            Map.entry("collect", "做完要不要把出口的东西拿进背包"),
            Map.entry("wait", "投料开机后要不要留在原地等产物出来：true（默认）等出货并按 collect 决定是否收进背包，false 投完料、开机就立刻返回，方便配 timer 回头收货"),
            Map.entry("network", "接哪种网络：取值由已登记的网络读取器自报，例如 kinetic / me / energy"),
            Map.entry("source", "来源位置（写法与 target 相同）：接网络时是另一台机器或那张网里任一格，整理搬运时是要搬出物品的来源容器或区域"),
            Map.entry("tier", "附魔台三档报价里选第几档（1..3）：第 n 档消耗 n 级和 n 个青金石"),
            Map.entry("target", "探索目标：survey 自由跑图 / 群系 ID 或 # 标签 / platform 找平台 / surface 回露天"),
            Map.entry("direction", "扇形朝向：forward / backward / left / right / north / south / east / west；探索用，出发时按当时朝向固定"),
            Map.entry("into", "存进哪里：container 箱子、木桶这类容器（默认），network ME 网络（身上的无线终端或附近装着的 ME 终端）"),
            Map.entry("keep_trying", "点下去没反应时接着点，最多这么多秒（传送带上跑着的东西要连着点才抓得到）；不给就点一下没反应就停"),
            Map.entry("sneak", "按住潜行再右键：潜行右键马、驴打开它的物品栏，潜行右键女仆让她坐下；不给就不潜行"),
            Map.entry("face", "点方块的哪一面：up / down / north / south / east / west；用扳手转机器时点哪一面决定绕哪根轴转"),
            Map.entry("interests", "探索途中留意的东西：地形要素（lava_pool）、结构 ID、方块 ID 或 # 标签、实体类型 ID"),
            Map.entry("angle_degrees", "扇形开口角（度），1..360；配 direction 使用，有方向默认 90"),
            Map.entry("min_distance", "忽略更近的目标匹配，单位格；有方向默认 16"),
            Map.entry("minimum_light", "验收亮度：方块光要达到的等级（1..15）；crops 档默认 9，其余默认 8；随行补光取 1..13"),
            Map.entry("coverage", "验收范围档：all 全部样本达标 / most 九成达标 / crops 只按作物与耕地验收（全部达标）"),
            Map.entry("keep_inventory_confirmed", "调用方确认这个服务器开着死亡不掉落（keepInventory）；游戏读得到真实规则时以规则为准"),
            Map.entry("input", "箱式加工站的投料容器位置（写法与 source 相同：观察编号 b#、坐标 [x,y,z] 或记住的地标名）"),
            Map.entry("output", "箱式加工站的取货容器位置（写法与 input 相同，可与 input 为同一容器）"),
            Map.entry("exclude", "排除的物品 ID 或 # 标签列表：箱式加工站不处理命中的产物或原料"),
            Map.entry("save_archive", "read_site 时是否顺便保存为永久建筑或机器档案：默认 false（纯只读勘查），true 时需给档案名"),
            Map.entry("sections", "要 world_memory 里的哪几节：places（记住的地点）、regions（圈的地盘）、stations（标注的箱式加工站）、records（容器与见过的资源）、network_stock（最近点开终端看到的 ME 网络存货）的列表；不给就五节都给"),
            Map.entry("with_menu", "拍照时是否连同开着的游戏界面一起拍（默认 false）：指向容器方块或储物生物且为 true 时会先走近打开其界面再拍，拍完后关闭"),
            Map.entry("camera", "拍照镜头视角：auto（默认，乘坐物理载具且不拍界面时优先载具视角，其余第一人称）/ first_person / third_person_back / third_person_front / vehicle"),
            Map.entry("framing", "拍照构图走位：auto（默认，建筑档案或物理结构自动退步拍全，其余原地）/ stay 原地不动 / whole 退步尽量装全（最多 12 格）/ close 走近特写"),
            Map.entry("elevation", "拍照语义俯仰角：level 平视 / slightly_down 略俯拍 / high_angle 高角俯拍 / slightly_up 略仰拍 / low_angle 低角仰拍"),
            Map.entry("side", "拍照语义机位方位：front / back / left / right / front_left / front_right / back_left / back_right"),
            Map.entry("entries", "剪贴板的条目清单（JSON 数组）：每项 text 必填，checked、amount、icon 可选；machine_configure 对 create:clipboard 整份替换写"),
            Map.entry("entry", "剪贴板条目的编号（从 1 起，全份顺序数，页与页连着数）：machine_configure 配 checked 勾选或取消第几条"),
            Map.entry("checked", "剪贴板条目的勾选位：true 勾上、false 取消；配 entry 指第几条"));

    private ParamNames() {}

    public static boolean contains(String name) {
        return MEANINGS.containsKey(name);
    }

    /** 参数名的含义；没登记时返回 null。 */
    public static String meaning(String name) {
        return MEANINGS.get(name);
    }

    public static Set<String> names() {
        return MEANINGS.keySet();
    }
}
