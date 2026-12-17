# 联动规格：ExtendedAE 三件特殊存储元件

> 依据：ExtendedAE 字节码核查（实装 `ExtendedAE-1.21-2.2.33-neoforge.jar`，与编译依赖 `maven.modrinth:extended-ae:1.21-2.2.35-neoforge` 逐类 ABI 一致；本分册行为均经反编译 `ItemVoidCell`、`ItemInfinityCell`、`VoidCellInventory`、`InfinityCellInventory`、`ContainerVoidCell`、`VoidMode` 核实）、[机器联动模组事实清单](../../机器联动模组事实清单.md)第 14 节、[联动模组需求总表](../../联动模组需求总表.md)第 3.10 节、宿主规格 [ExtendedAE](ExtendedAE.md)。
> 范围：补齐宿主规格没覆盖的三件存储元件——虚空元件（`extendedae:void_cell`）、无限水元件（`extendedae:infinity_water_cell`）、无限圆石元件（`extendedae:infinity_cobblestone_cell`）——的认领、读数、配置与知识页。
> 边界：三件都是**网络驱动元件**（插进 ME 驱动器或 ME 箱子用的存储元件），都不是便携元件，不新增顶层 MCP 工具、不新增能力、不加服务端只读操作；全部挂接回既有能力（`machine_inspect` / `machine_configure` / `obtain` / `deposit` / `lookup`）。宿主规格与 compat.extendedae 已落地的机器、设施、界面布局证明、`extendedae.device` 均不改。

## 0 形态结论（先查清的三件事）

| 物品 | 注册 ID | 类与接口 | 形态 |
| --- | --- | --- | --- |
| 虚空元件 | `extendedae:void_cell` | `ItemVoidCell extends AEBaseItem implements ICellWorkbenchItem, IMenuItem` | 网络驱动元件；手持普通右键打开它自己的配置界面（切销毁模式），过滤清单在元件工作台配 |
| 无限水元件 | `extendedae:infinity_water_cell` | `ItemInfinityCell extends AEBaseItem` | 纯网络驱动元件；无界面、无配置，固定认水（流体键） |
| 无限圆石元件 | `extendedae:infinity_cobblestone_cell` | `ItemInfinityCell extends AEBaseItem` | 纯网络驱动元件；无界面、无配置，固定认圆石（物品键） |

三件都不继承 AE2 便携元件的 `PortableCellItem`：手持虚空元件右键开的是配置界面不是存储终端，无限元件手持没有任何行为。因此它们**不是便携元件**——与 AE2 本体 10 种、appmek 5 档那两批已落地的便携元件是两回事。

## 1 范围

| 对象 | 挂接能力 | 是否依赖服务端只读 |
| --- | --- | :---: |
| 虚空元件（`extendedae:void_cell`） | `machine_inspect`（`ItemSettings`）、`machine_configure`（`ItemSettings`：切销毁模式）、元件工作台既有过滤配置复用、`machine_configure`（`ItemSettings`：放取反相卡/模糊卡） | 否 |
| 无限水元件、无限圆石元件（`extendedae:infinity_water_cell`、`extendedae:infinity_cobblestone_cell`） | `machine_inspect`（`ItemSettings`）、`obtain` / `deposit`（走 ME 网络既有通路，不另写代码）、`observe`（`network_stock` 无限供应哨兵复用） | 否 |
| 中文知识页补条目（既有 `maicraft://knowledge/machine/extendedae/index` 加三件的说法） | `lookup` | 否 |

**不做清单**：

- **不进 `CarriedBackpack`**：三件不是便携元件，不能随身开存储终端取存货——虚空元件存的产物只从 ME 网络取，无限元件的存货只从 ME 网络取。参照 appmek 便携化学品元件"刻意不登记"的先例：登记进随身背包会让腾背包与随身取货按不存在的存储语义动作。
- **不进 `ItemSource`（`via=carried`）**：同上，没有随身可开的存储界面。
- **不加服务端只读操作**：三件的可读事实（物品组件、配置界面同步、网络汇总）客户端都读得到；`extendedae.device` 与 `ae2.network` 维持现状。
- **不给虚空元件另做一套过滤配置通路**：它是 `ICellWorkbenchItem`，过滤与分区模式配置走 `compat.ae2` 元件工作台（`CellWorkbenchOps`）既有能力，不复制。
- **不预判拦截销毁**：虚空元件配好清单就会销毁匹配物品，这是它的用途；不做"预测会销毁贵重物品"的拦截，靠知识页写清与配置后的读数核对。

## 2 真人怎么做

网络里老堆满圆石和挖出来的烂石头，真人在元件工作台上给一块虚空元件分区上要销毁的东西（或装一张反相卡反过来"除这些以外全销毁"），插进驱动器，网络再来这些物品就直接被它吃掉；界面右手三个按钮选销毁模式——只销毁、攒物质球、攒奇点，攒物质球和奇点时被吃掉的东西按 AE2 聚合器同一套门槛折算，产物就存在这块元件里，终端上能看到、能取出来。水和圆石永远不缺的时候，真人不想再为它们占存储空间：合成一块无限水元件插进驱动器，网络里水永远显示 21.4 亿，装多少取多少都行；圆石同理。两块无限元件挂着会持续吃电（默认每块 8 AE/刻），网里电不够时真人知道要拔掉一块或多发电。

## 3 新逻辑

### 3.1 虚空元件（`extendedae:void_cell`）

- **怎么用**：插进任意 ME 驱动器（含 `extendedae:ex_drive` 20 槽）或 ME 箱子的元件槽即生效。**过滤清单为空时它一件东西也不销毁**（插入直接不收），配了清单才开始销毁清单内物品。
- **过滤与升级卡（复用元件工作台）**：
  - 它是 `ICellWorkbenchItem`：在 `ae2:cell_workbench` 界面配 63 格过滤清单（`CellConfig`），写法与分区元件一致，走 `CellWorkbenchOps` 既有通路；
  - 2 个升级槽：反相卡（`ae2:inverter_card`）把清单从白名单切黑名单（"除清单外全销毁"），模糊卡（`ae2:fuzzy_card`）按耐久与物品标签匹配；放取走元件工作台既有升级槽操作；
  - 装了 appmek 时，化学品键一律不销毁（模组自带 `ChemBlacklist` 拦截），如实报游戏拒绝。
- **销毁模式（`machine_configure`，`ItemSettings`）**：
  - `machine_configure(item="extendedae:void_cell", settings={"mode": ...})`，取值 `trash`（只销毁，不攒产物）/ `matter_balls`（每攒满 256 点销毁量折 1 个物质球）/ `singularity`（每 256000 点折 1 个奇点）——三个门槛与 AE2 物质聚合器同一套（`VoidMode.getPower()` 直接读 `CondenserOutput.requiredPower`）；
  - 动作：把元件换到主手普通右键打开配置界面 `extendedae:void_cell`（121×60 小窗，三个模式按钮），经 `OpenedMenu.submitModAction` 发 glodium 动作包 `"set"`（模式序号），确认读回菜单 `mode` 字段与物品 `VOID_MODE` 组件一致后关窗；
  - 界面无任何物品槽：登记一份无机器槽的布局证明（校验 36 格角色背包槽、容器侧空集合），保证 `use` / `machine_configure` 开窗不报"不认识界面"。
- **读数（`machine_inspect`，`ItemSettings`）**：客户端从物品组件直读，不用开界面：
  - `mode`（`trash` / `matter_balls` / `singularity`，缺省 `trash`）；
  - `void_energy`（已攒的销毁量，小数）；
  - `stored`（元件里存着的产物清单：`ae2:matter_ball` ×n 或 `ae2:singularity` ×n；没有就空着）；
  - `filter_summary`（是否已分区、白名单还是黑名单，从升级卡与 `CellConfig` 判断；具体清单内容看元件工作台读数，不在这里抄一遍）；
  - `idle_drain`（1 AE/刻）。
- **取产物**：元件存的产物进了 ME 网络的可用存货（`getAvailableStacks` 照实汇报），`obtain` 从网络照常取，不用点名元件本身。

### 3.2 无限水元件与无限圆石元件（`extendedae:infinity_water_cell`、`extendedae:infinity_cobblestone_cell`）

- **怎么用**：插进驱动器即生效。每块只认一种东西：无限水元件认水（流体键），无限圆石元件认圆石（物品键），无法改。网络读数里它把认的东西报成 **2,147,483,647**（21.4 亿个单位）。
- **读数呈现（复用"无限供应"哨兵）**：21.4 亿正是 AE2 创造存储元件那套无限来源哨兵值，`observe` 的 `network_stock`、`SeenNetworkStock`、`NetworkStorage` 的既有 `unlimited` 判定直接命中，条目按"无限"呈现，件数账、总数与摘要不出现这个数——不用新代码，验收里确认命中即可。
- **取与存（不另写代码）**：`obtain` 取水（经装桶）或圆石照既有 ME 网络通路，有多少拿多少；`deposit` 圆石进网时游戏把它标成优先存放（`isPreferredStorageFor` 恒真），圆石自动归它，网络里不占别的元件空间；水按流体照常。
- **读数（`machine_inspect`，`ItemSettings`）**：客户端从物品直读：`record`（`minecraft:water` / `minecraft:cobblestone`）、`idle_drain`（默认 8 AE/刻，模组配置项可调 0.1～64，读数写"默认 8，按服务端配置可能不同"）。
- **电量读数**：两件都不存电、不 `IAEItemPowerStorage`，没有电量可读，是挂在网络上的持续负载，不是可充能物品——不能放进充能器补电，知识页写清。

### 3.3 知识页补条目（`ExtendedAeKnowledge`）

在既有 `maicraft://knowledge/machine/extendedae/index` 正文加一节"三件特殊存储元件"，并把 `extendedae:void_cell`、`extendedae:infinity_water_cell`、`extendedae:infinity_cobblestone_cell` 加进挂接物品清单：

1. 虚空元件：网络里的销毁口——先在元件工作台配清单（空清单什么都不销毁），反相卡反过来，模糊卡按耐久匹配；手持普通右键切销毁模式（只销毁 / 攒物质球 / 攒奇点），攒的产物存元件里从终端取；装了应用机械时化学品不会被它销毁。
2. 无限元件：无限水与无限圆石，插驱动器即用，网络里永远显示无限；不占其他元件空间，但每块持续吃电（默认 8 AE/刻）。
3. 边界：三件都不能随身用（不是便携元件）、不能进充能器（不带电）、虚空元件销毁不能撤销。

## 4 能力说明（MCP 形状提案）

- **不新增顶层工具、不新增能力、不新增 `ParamNames` 参数名**。`machine_configure` 与 `machine_inspect` 的 `item=` 指定物品、`settings` 传设置均为既有参数。
- **`machine_configure` 对虚空元件**：`settings.mode` 取值 `trash` / `matter_balls` / `singularity`；`settings.upgrade.0/1` 取值 `ae2:inverter_card` / `ae2:fuzzy_card` / `empty`（升级卡放取经元件工作台，走既有键格式）。
- **`machine_inspect` 对三件的只读结果细节提案**（登记进 `ParamNames` / 07 的时机留实现阶段）：虚空元件 `mode`、`void_energy`、`stored`、`filter_summary`；无限元件 `record`。字段名含义见第 3 节。
- **知识页 URI 不变**：仍是 `maicraft://knowledge/machine/extendedae/index`，只是加条目。

## 5 行为变化清单

| 场景 | 改动前 | 改动后 |
| --- | --- | --- |
| 角色看到虚空元件 | 三件都不在认领清单里，知识页不提，LLM 不认识 | 知识页讲清用法；`machine_inspect(item=...)` 读出模式、已攒销毁量、存着的产物 |
| 切销毁模式 / 放取升级卡 | 做不到 | `machine_configure` 开配置界面点按钮、经元件工作台放取卡片，读回核对 |
| 配虚空元件过滤清单 | 做不到 | 元件工作台既有通路照常可用（本规格只补知识页与读数，不加代码） |
| 网络里有无限元件 | 读数把水/圆石报成 2147483647 的普通数字 | 同一读数按"无限供应"哨兵呈现为无限（既有判定，确认命中即可） |
| 从网络取水、圆石；存圆石 | 照常工作 | 不变；知识页写清存圆石会自动归无限元件 |

## 6 游戏事实归属

| 事实 | 归属 |
| --- | --- |
| 虚空元件过滤清单为空时不接受插入、不销毁任何东西（`insert` 空清单返回 0） | `compat.extendedae` 的虚空元件读数说明与知识页 |
| 销毁量按销毁模式折算产物：物质球 256 点一个、奇点 256000 点一个，与 AE2 物质聚合器同表（`VoidMode.getPower` 读 `CondenserOutput.requiredPower`） | 知识页与 `void_energy` 读数说明 |
| 虚空元件产物存在元件里、经网络可用存货汇报 | `obtain` 既有网络取货通路，不另写代码 |
| 反相卡切黑/白名单、模糊卡切匹配方式；化学品一律不销毁（appmek 的 `ChemBlacklist`） | 元件工作台既有操作的知识页说明；游戏拒绝如实报 |
| 无限元件固定认一种键（水=流体、圆石=物品），上限 2147483647 | "无限供应"哨兵判定（既有），验收确认命中 |
| 三件都不继承 `PortableCellItem`：手持开的是配置界面或无行为，不带电 | 不进 `CarriedBackpack` / `ItemSource` 的取舍依据；知识页边界条目 |
| 无限元件待机耗电默认 8 AE/刻（模组配置 0.1～64），虚空元件 1 AE/刻 | `idle_drain` 读数说明与知识页 |

## 7 验收

**离线场景测试**（判断类用替身，不用 `Unsafe` 与反射）：

1. 虚空元件 `ItemSettings` 替身测试：`mode` / `void_energy` / `stored` / `filter_summary` 从物品组件的替身数据读出；空清单 `filter_summary` 写"未分区（不销毁任何东西）"。
2. 销毁模式配置动作替身测试：`machine_configure mode=matter_balls` 走开窗 → 动作包 `"set"` 序号 1 → 读回核对；读回不一致按未生效收场，不冒充已切换。
3. 布局证明测试：`extendedae:void_cell` 菜单证明返回容器侧空集合、校验 36 格角色背包槽。
4. 无限元件 `ItemSettings` 测试：`record` 按物品两档读对；`unlimited` 哨兵判定对 `2147483647` 命中（既有测试补两件 ID 的用例）。
5. 不登记测试：`ExtendedAeCompat` 不登记任何 `CarriedBackpack` 与 `ItemSource`（仿 appmek 的写法）。
6. 知识页测试：索引正文含"三件特殊存储元件"一节，挂接清单含三个物品 ID。

**实机验收**：

1. 做一块虚空元件，在元件工作台分区圆石与泥土后插进驱动器：向网络存一组圆石 → 网络里圆石不增（被销毁），`machine_inspect(item=...)` 的 `void_energy` 上涨。
2. 切 `matter_balls` 模式再销毁若干组 → 元件攒出物质球，`obtain` 从网络取得；切回 `trash` 后不再攒。
3. 空清单的虚空元件：存一组圆石 → 网络圆石照常 +1 组存进别的元件，读数写明"未分区，不销毁"。
4. 无限水元件插驱动器：终端网络存货里水呈"无限"；`obtain` 连取多组水桶成功；拔掉元件后水读数回到真实存量。
5. 无限圆石元件：`deposit` 一组圆石进网，网络圆石仍显示无限且其他元件用量不涨。
6. `lookup` 读 `maicraft://knowledge/machine/extendedae/index`，三件的说法完整。

## 8 待拍板

1. **配销毁清单要不要多问一句**：虚空元件配错清单会吞东西。本规格按"不预判拦截"起草（知识页写清 + 配置后读数核对）；可选加一条 C 类提示：在元件工作台对虚空元件写完清单时，结果里加一句"这张清单会让网络自动销毁清单内物品，请核对"。加提示不算拦截，但多一层固定文案，请拍板要不要。
2. **虚空元件的过滤清单读数深度**：本规格 `filter_summary` 只报"分没分区、黑名单还是白名单"，具体清单内容引导去看元件工作台读数（避免同一份清单在两处读数里各抄一遍）。若希望 `machine_inspect(item=...)` 直接列出 63 格清单内容，请拍板（会与元件工作台读数重复）。
3. **服务端只读要不要补**：三件状态客户端都读得到，本规格不加 `extendedae.device` 字段；若希望服务器没装 MaiCraft 读数时也能从服务端核对元件模式，可给 `extendedae.device` 补 void_cell 条目，默认不加。
4. **验证版本范围**：沿用宿主规格的 `[1.21-2.2.33, 1.21-2.3)`，编译基线 `1.21-2.2.35-neoforge`（三件相关类已核对 2.2.33 与 2.2.35 签名一致）。
