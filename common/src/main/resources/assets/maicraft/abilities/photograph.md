# 拍照（maicraft:photograph）

按自然语义构图并拍摄一张**干净无标注**的游戏截图保存到本地截图目录（`screenshots/maicraft/`）。本能力只负责找角度、必要时打开容器界面、快切视角拍摄、立即还原原视角并把图片落盘，不负责将图片发送到聊天软件或其他外部平台。

与 `observe(what="picture")` 的区别：`observe` 只读不走路、不切 F5 或载具视角、不开箱子界面，适合自己看清环境找编号；`photograph` 会主动构图（必要时退步装全建筑、点开目标箱子界面、切进第三人称或物理载具外视角），并在拍完后立刻切回原来的视角与关闭自己打开的界面。

## 怎么用

- **拍摄主体（`target`，可选）**：
  - 不给或给 `here`：拍当前视野；配合 `camera`、`side`、`elevation` 可以快速拍第三人称自拍、环景或载具外观。
  - `seen`（`e#` / `b#` / `f#` / `s#`）：对准场景中看到的实体、设施方块、地形特征或物理结构。
  - `landmark`：对准本维度的在役建筑档案（按整栋建筑包围盒构图）或世界记忆里记住的地点名；目标距离太远（那一带还没进入画面加载范围）时直接拒绝并提示先走近。
  - `position`：对准本维度的指定方块坐标；同样拒绝拍摄画面加载范围之外的目标。
  - `player`：对准附近的指定玩家合影或特写。
- **`with_menu`（布尔，默认 `false`）**：是否连同开着的游戏界面一起拍。
  - 指向箱子、工作台、机器或储物生物且设为 `true` 时，会先走近点开并等界面内容同步完成再拍，拍完后自动关闭自己打开的界面。
  - 不给 `target`（或 `here`）且屏幕上本来就开着界面、设为 `true` 时，直接连同当前界面拍下，拍完不替你关闭它。
- **`camera`（视角档位，默认 `auto`）**：
  - `auto`：连同界面拍摄时用 `first_person`；不拍界面且正乘坐已接入载具镜头的物理载具时优先用 `vehicle`；其余用 `first_person`。
  - `first_person`：第一人称。
  - `third_person_back`：原版 F5 第三人称后背视角。
  - `third_person_front`：原版 F5 第三人称正面视角（自拍、与建筑或玩家同框）。
  - `vehicle`：物理载具外视角（如 Sable 航空学子世界镜头，带 `side` 或 `elevation` 时切进可自由转头的载具视角）；若角色当前未坐物理载具或未接入该载具视角，自动退回 `third_person_back` 并在结果里说明原因。
- **`framing`（构图走位，默认 `auto`）**：
  - `auto`：建筑档案或物理结构自动退步尽量装全，其余原地拍。
  - `stay`：原地不动，只调视角和朝向。
  - `whole`：估算装全主体所需距离并纯步行向后退（单次最多退 12 格、不破坏方块）；乘骑载具时不自动下车。地形挡住退不动时记一条尝试并在当前位置尽力拍完。
  - `close`：目标偏远时尝试走近到约 3.5 格拍近景特写（乘骑时不自动下车）。
- **`elevation`（可选语义俯仰角）**：`level` 平视 / `slightly_down` 略俯拍 / `high_angle` 高角俯拍 / `slightly_up` 略仰拍 / `low_angle` 低角仰拍。
- **`side`（可选语义机位方位）**：`front` / `back` / `left` / `right` / `front_left` / `front_right` / `back_left` / `back_right`。拍载具外景时常用 `camera="vehicle"` 配 `side="front_right"` 与 `elevation="slightly_down"` 从斜上方拍全车。

## 视角与安全约定

- 仅客户端运行模式可用（纯服务端无渲染画面）。
- 切换外部视角后只停留数刻待相机插值稳定即拍帧，取到画面当刻立即还原原视角；无论失败、被生存需求打断、取消还是离开世界都会自动还原视角并关掉自己打开的界面。
- 玩家按 F8 手动操作角色时以 `WRONG_TIME` 结束，不抢夺视角控制权。

## 结果怎么读

- `details.saved_path`：本地保存的干净无标注 JPEG 文件绝对路径。
- `details.width`、`details.height`：图片宽高（像素）。
- `details.camera_used`：实际拍摄时采用的视角代号。
- `details.degraded_reason`：请求视角因条件不满足而降级时的中文原因（未降级时不出现）。
- `details.framed`：指定主体时的入画评价（`whole` / `partly` / `hidden` / `outside`；`whole` 表示主体整个在画面里且足够显眼，远到只剩几个像素时算 `partly`）；拍当前视野时不出现。
- `details.menu_included`：这一张是否连同界面一起拍下。
- `details.target_label`：拍摄主体的名称（拍当前视野时不出现）。
