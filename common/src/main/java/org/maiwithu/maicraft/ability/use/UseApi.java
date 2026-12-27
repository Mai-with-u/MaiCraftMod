// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.use;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;

import org.maiwithu.maicraft.behavior.approach.ApproachTarget;
import org.maiwithu.maicraft.behavior.interaction.InteractionResult;
import org.maiwithu.maicraft.behavior.interaction.ItemUseAim;
import org.maiwithu.maicraft.behavior.interaction.SignEditor;
import org.maiwithu.maicraft.behavior.inventory.containers.RareLootNotice;
import org.maiwithu.maicraft.behavior.menu.MenuContent;
import org.maiwithu.maicraft.behavior.permission.ContainerWhose;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;

/**
 * 用东西能力的执行接口。任务只经这些窄接口读世界、拿动作，游戏对象全留在生产实现里，
 * 任务因此能离线测试。可选的接口没接（传 null）时，能力按"这条路还没通"如实处理，不假装做过。
 */
final class UseApi {

    private UseApi() {}

    /** 手上拿什么：看身上有没有、在不在主手，给出这一刻该怎么办。 */
    interface PreparesHand {
        /** item 为 null 表示要空手；标签（# 开头）表示其中任意一种。 */
        HandPlan hold(String item);
    }

    /** 备手的打算。 */
    sealed interface HandPlan {
        /** 已经拿好（或已经空手）。 */
        record Ready() implements HandPlan {}

        /** 东西在身上，按这个动作分刻换到主手（或切到空快捷栏格）。 */
        record Move(Action action) implements HandPlan {}

        /** 身上没有要拿的东西：缺的去拿是拿到物品引擎的事。 */
        record NotCarried() implements HandPlan {}

        /** 在身上也换不过来（穿在盔甲格、快捷栏没有空格），带原因。 */
        record Cannot(Problem problem) implements HandPlan {}
    }

    /** 用东西要读的世界事实：都按这一刻的现场回答，没加载的格子不冒充读到了。 */
    interface ReadsWorld {
        /** 角色此刻所在维度的 ID；不在世界里为 null。 */
        String dimension();

        /** 角色脚下那一格；不在世界里为 null。 */
        BlockPos feet();

        /** 角色此刻的精确坐标（用于检测原地连点期间的意外瞬移或位置跳变）；离线替身默认按脚位中心回退。 */
        default Vec3 position() {
            BlockPos at = feet();
            return at == null ? null : Vec3.atBottomCenterOf(at);
        }

        /** 那一格所在的区块加载了没有。 */
        boolean loaded(BlockPos cell);

        /** 那一格方块的注册 ID；没加载为空。 */
        Optional<String> blockId(BlockPos cell);

        /** 读取已落实方块目标此刻的真实方块 ID；子世界目标从对应物理结构地块读取，避免误读主世界空气。 */
        default Optional<String> blockId(ResolvedTarget target) {
            return blockId(target.cell());
        }

        /** 按主世界坐标反查挂载在此处的子世界方块（主世界该格是空气或未命中指定方块/标签时调用）。 */
        default Optional<SearchesNearby.SubWorldHit> subWorldBlockAt(BlockPos cell, String blockOrTag) {
            return Optional.empty();
        }

        /** 为物理结构子世界目标提供专用靠近动作（走上甲板或船边够得着的位置）；主世界目标或无联动时为空。 */
        default Optional<Action> subWorldApproach(ResolvedTarget target, Permissions permissions) {
            return Optional.empty();
        }

        /** 那一格是不是空气（含洞穴空气、虚空空气）；没加载按真算。 */
        default boolean air(BlockPos cell) {
            return blockId(cell).map(id -> id.equals("minecraft:air")
                    || id.equals("minecraft:cave_air") || id.equals("minecraft:void_air")).orElse(true);
        }

        /** 那一格是不是空气或可被直接顶替的方块（短草、蕨、薄雪、流体）；没加载按真算。 */
        default boolean replaceable(BlockPos cell) {
            return air(cell);
        }

        /** 那一格是不是给定的方块，或在给定的标签里（# 开头）；没加载为假。 */
        boolean blockIs(BlockPos cell, String blockOrTag);

        /** 那一格有没有方块实体（模组厨锅、砧板、坩埚、营火这类能塞东西的方块都有方块实体）；没加载或普通方块为假。 */
        default boolean hasBlockEntity(BlockPos cell) {
            return false;
        }

        /** 那一格是门、活板门或栅栏门时此刻开着没有；不是这几样、或没加载为空。 */
        default Optional<Boolean> doorOpen(BlockPos cell) {
            return Optional.empty();
        }

        /** 那一格是原版营火时此刻的点燃状态与烤位占用数；不是营火或没加载为空。 */
        default Optional<CampfireStatus> campfire(BlockPos cell) {
            return Optional.empty();
        }

        /** 那一格是不是原版炉类（熔炉、烟熏炉、高炉及其子类）：用于区分开炉查看与持物企图直接投料。 */
        default boolean isVanillaFurnace(BlockPos cell) {
            return blockId(cell).map(UseDecider::isVanillaFurnaceId).orElse(false);
        }

        /**
         * 那一格方块右键交互时优先瞄准的方块面（例如机械动力合成器必须点正面 HORIZONTAL_FACING 才能投料、取料或改向）；
         * 不限定交互面时为空。
         */
        default Optional<Direction> preferredInteractFace(BlockPos cell) {
            return Optional.empty();
        }

        /** 那一格正上方的方块有没有把整格底面封死：没封死（空气、溜槽、漏斗）时能点到工作盆顶面盆口边沿。 */
        default boolean topRimOpen(BlockPos cell) {
            return air(cell.above());
        }

        /** 那一格正下方的方块有没有把整格顶面封死：上方被整格封死时看底面露不露得出来。 */
        default boolean bottomOpen(BlockPos cell) {
            return air(cell.below());
        }

        /** 手持这件物品（或标签）对工作盆右键是不是倒装流体、海绵吸水或扳手旋转这类有效交互；普通固体为假。 */
        default boolean interactsWithBasin(String itemOrTag) {
            return UseDecider.interactsWithBasinById(itemOrTag);
        }

        /** x、z 那一列最上面一块挡得住身体或有流体的方块；那一列没加载为空。 */
        Optional<BlockPos> ground(int x, int z);

        /** 那一格的流体：不是流体、源格还是流动的。 */
        Fluid fluid(BlockPos cell);

        /** 该格是否新出现与手持桶对应的源流体，空桶或其他流体不算。 */
        default boolean sourceOf(BlockPos cell, String bucket) {
            return fluid(cell) == Fluid.SOURCE;
        }

        /** 目标里与手持桶同种的流体量，读不到用负数，不能当作空罐。 */
        default long storedFluid(BlockPos cell, String bucket) {
            return -1;
        }

        /** 离 near 最近、和它同种流体的源格（radius 格以内）；没有为空。 */
        Optional<BlockPos> nearestSource(BlockPos near, int radius);

        /** 那一格是不是告示牌、上没上过蜡。 */
        Sign sign(BlockPos cell);

        /** 一只还在世界里的实体此刻的样子；不在了为空。 */
        Optional<SeenEntity> entity(int entityId);

        /** 角色此刻是不是正骑着这只实体。 */
        boolean riding(int entityId);

        /** 角色主手上拿着什么；空手为空。 */
        Optional<Held> heldItem();

        /**
         * 角色主手拿着的物品若是方块物品（BlockItem），返回放下后会出现在世界里的方块注册 ID；
         * 空手或拿着非方块物品时为空。离线测试替身默认按主手物品 ID 回退。
         */
        default Optional<String> heldBlockId() {
            return heldItem().map(Held::itemId);
        }

        /** 角色身上（主背包加副手）各物品 ID 的合计件数；用于识别潜行右键拆解或转化出的新增物品。 */
        default Map<String, Integer> backpackCounts() {
            return Map.of();
        }

        /**
         * 靠近目标的形态：方块用格子，实体用它此刻的包围盒；实体不在了为空。
         * writesSign 为真（写告示牌）时方块目标只站正面那一侧：从哪一面点就编辑哪一面，
         * 那一格不是告示牌了给空，任务按目标没了收场。
         */
        Optional<ApproachTarget> approachTarget(ResolvedTarget target, boolean writesSign);

        /** 同上，带上本次是否潜行右键：空手且不潜行点线缆格上的终端时，站位按终端面板框判。 */
        default Optional<ApproachTarget> approachTarget(ResolvedTarget target, boolean writesSign, boolean sneak) {
            return approachTarget(target, writesSign);
        }

        /** 流体格的三种样子。 */
        enum Fluid { NONE, SOURCE, FLOWING }

        /** 告示牌的三种情形：不是告示牌、上过蜡（打不开编辑界面）、能写。 */
        enum Sign { NOT_A_SIGN, WAXED, WRITABLE }

        /**
         * 一只实体此刻的样子。
         *
         * @param typeId   实体类型的注册 ID
         * @param cell     它所在的格
         * @param pickable 准星能不能选中它；掉落物、经验球、射出去的箭选不中
         */
        record SeenEntity(String typeId, BlockPos cell, boolean pickable) {}

        /**
         * 手上拿着的一堆东西。
         *
         * @param itemId 物品的注册 ID
         * @param count  这一堆有几个
         */
        record Held(String itemId, int count) {}

        /**
         * 原版营火此刻的实时状态：是否点燃、当前架上已占几格、总烤位数。
         *
         * @param lit      是否点燃
         * @param occupied 当前已放置食物的烤位数
         * @param capacity 总烤位数（原版营火固定为 4）
         */
        record CampfireStatus(boolean lit, int occupied, int capacity) {}
    }

    /**
     * 组装这一下交互：出手前的现场（手上的东西、界面编号、目标格）在组装时冻结，
     * 手势按手上实际拿着的东西定，确认条件随手势取。target 为 null 表示只对手上的东西用。
     */
    interface BuildsInteraction {
        Built build(ResolvedTarget target, boolean writesSign);

        /** 同上，带上本次是否潜行右键：空手且不潜行点线缆格上的终端时，右键对准终端面板框而不是线缆芯。 */
        default Built build(ResolvedTarget target, boolean writesSign, boolean sneak) {
            return build(target, writesSign);
        }
    }

    /** 组装的结论。 */
    sealed interface Built {
        /**
         * 组装好了。
         *
         * @param action     逐刻推进的交互动作
         * @param result     动作结束后的结论；瞄不准、目标没了这类没出手的失败给 null
         * @param gesture    按手上实际拿着的东西归出的手势
         * @param heldBefore 出手前主手上拿着的东西；空手为 null
         * @param menuBefore 出手前的界面编号；用它认"点开了新界面"
         * @param effectCell 效果落下的那一格（倒流体、点火）；对实体或只对手上的东西用时为 null
         */
        record Ready(Action action, Supplier<InteractionResult> result, ItemUseAim.Gesture gesture,
                ReadsWorld.Held heldBefore, int menuBefore, BlockPos effectCell) implements Built {}

        /** 组装不出来：从这里瞄不准、这样用不了、或目标已经不在了。 */
        record CannotAim(Problem problem) implements Built {}

        /**
         * 锄、锹被压在目标上面的野生草木挡着（短草、蕨、花）：先打掉那一格再出手。
         *
         * @param cell    压着的那一格
         * @param blockId 压着的是什么
         */
        record ClearAbove(BlockPos cell, String blockId) implements Built {}
    }

    /** 锄地、压土径前打掉压在目标上面的野生草木：先过挖方块的许可，再用挖一格的动作打掉。 */
    interface ClearsAbove {
        /** 为了锄地、压土径打掉这一格行不行：别人的、受保护的、change_blocks 不到 natural 的给拒绝。 */
        Optional<Problem> allowed(Permissions permissions, BlockPos cell, String blockId);

        /** 打掉这一格的动作：那一格不再是原来的东西就算做完。 */
        Action clear(BlockPos cell, String blockId);
    }

    /** 告示牌编辑界面：右键提交后界面的读取入口；界面没开着给空。 */
    interface ReadsSignEditor {
        Optional<SignEditor> current();
    }

    /** 游戏的回应：动作栏此刻显示的提示语（"箱子已上锁"、领地保护），与聊天栏里的服务端系统消息。 */
    interface ReadsGameRefusal {
        /** 动作栏此刻显示的提示语；没有在显示为空。 */
        Optional<String> latestMessage();

        /** 出手前记一下聊天栏读到哪了；没接聊天栏为 0。 */
        default long chatMark() {
            return 0;
        }

        /** 记号之后聊天栏收到的服务端系统消息原话，按收到先后；没接聊天栏为空。 */
        default List<String> systemMessagesSince(long mark) {
            return List.of();
        }

        /** 记号之后聊天栏收到的、已排除成就进度与公共播报的可能拒绝消息原话；默认沿用全部系统消息。 */
        default List<String> refusalMessagesSince(long mark) {
            return systemMessagesSince(mark);
        }
    }

    /** 走到没加载的坐标：一直走到那一片加载出来；给不出走法时为空。 */
    interface TravelsTo {
        /**
         * @param where       要去的位置
         * @param heightKnown 高度核实过没有；没核实只走到那一柱列
         * @param permissions 这次任务的许可：路上能动多少地形按它来
         */
        Optional<Action> toward(WorldPosition where, boolean heightKnown, Permissions permissions);
    }

    /**
     * 别人的东西：会改动世界的用法（倒流体、点火、耕地、剪毛、挤奶这类）碰到角色自己挑的目标时，
     * 别人的不碰；开门、开箱看看、按按钮、骑乘不改动世界，别人的也可以。LLM 用观察编号点名的不问这里。
     */
    interface OthersThings {
        /** 拿着这件东西（空手为 null）对这个目标用一下，算不算改动世界；拿不准算。 */
        boolean changesWorld(String heldItem, ResolvedTarget target);

        /**
         * 这个目标是不是别人的：方块按保护判断，生物按有主（有名字、驯服、拴绳、圈养、玩家）判断；拿不准算别人的。
         * 按类型自己找的目标问这一份，家里别人放的照旧算别人的。
         */
        boolean someoneElses(ResolvedTarget target, Set<String> protectedLandmarks);

        /**
         * 同上，给调用方指着的那一格（坐标、地点）用：在角色自己的家里，别人放的方块也算她能用的；
         * 记住的区域、额外保护的地标照旧算别人的。
         */
        default boolean someoneElsesPointedAt(ResolvedTarget target, Set<String> protectedLandmarks) {
            return someoneElses(target, protectedLandmarks);
        }

        /**
         * 为什么算别人的，说成一小句，例如"服务端归属记录写着是 玩家甲 放的"：拒绝时照它说清是哪一路挡的。
         * 说不清的给一句笼统的。
         */
        default String whyOthers(ResolvedTarget target, Set<String> protectedLandmarks) {
            return "玩家放的或在玩家的地盘里";
        }

        /**
         * 目标是否落入「结构保护区」（已登记建筑、在役机器、耕地非无限灌溉水源）且本次持物操作属于破坏性或舀取流体：
         * 非破坏性普通交互（开门、按按钮、开箱、往营火放食物、点燃营火或蜡烛等）返回空；命中时返回结构保护说明。
         */
        default Optional<String> structureGuardReason(String heldItem, ResolvedTarget target) {
            return Optional.empty();
        }

        /**
         * 这一格最后由谁放下，说成名字（在线写玩家名，不在线写"一位不在线的玩家"）：
         * 打开容器看内容时结果里带一句，宿主与主播看得出动的是谁的东西。归属没问到、角色自己放的给 null。
         */
        default String lastModifiedBy(ResolvedTarget target) {
            return null;
        }

        /**
         * 点开一只方块容器时，断定它是谁的以及这一次点开之前开没开过。
         * 默认按 {@link #lastModifiedBy} 与战利品标签兜底，方便离线测试替身不另写归属表也能工作。
         */
        default ContainerWhose containerWhose(ResolvedTarget target, boolean naturalLoot, boolean openedBefore) {
            if (naturalLoot) {
                return new ContainerWhose(ContainerWhose.Kind.NATURAL_LOOT, null, openedBefore);
            }
            String modifier = lastModifiedBy(target);
            if (modifier != null) {
                return new ContainerWhose(ContainerWhose.Kind.PLAYER, modifier, openedBefore);
            }
            return new ContainerWhose(ContainerWhose.Kind.UNKNOWN, null, openedBefore);
        }

        /**
         * 出手前目标方块还在原位时，若这一下属于会改动方块的用法，就先抄下它是不是其他玩家放的；
         * 交互确认生效时调用返回的回调发出一条 others_things_touched（action=changed）事件。
         */
        default Runnable prepareWorldChangeNotice(String heldItem, ResolvedTarget target) {
            return () -> {};
        }

        /** 打开方块容器看到内容后（写进世界记忆前），若里面有稀罕贵重物品且属于战利品容器，按上回记忆去重通报。 */
        default void reportRareLoot(ResolvedTarget target, ContainerWhose origin, WorldPosition spot,
                List<RareLootNotice.SeenPrecious> precious) {
        }
    }

    /** 看看点开的界面：等内容同步完、列出里面有什么、再关上；打开者负责关闭。 */
    interface LooksInMenus {
        /** 出手后点开了新界面（编号和出手前不同）时给看界面的动作；没点开界面给空。 */
        Optional<MenuLook> opened(int menuBefore);

        /** 同上，附上本次点击的方块格与面，用于认领线缆格某面上的终端界面。 */
        default Optional<MenuLook> opened(int menuBefore, BlockPos clickedCell, Direction clickedFace) {
            return opened(menuBefore);
        }

        /** 同上，额外传入希望顺手放进已支持模组界面的物品 ID（为 null 表示只查看内容、不放入）。 */
        default Optional<MenuLook> opened(int menuBefore, BlockPos clickedCell, Direction clickedFace,
                String insertItem) {
            return opened(menuBefore, clickedCell, clickedFace);
        }
    }

    /** 看一次界面的动作：做完后给出界面里有什么，以及有没有把手中物品顺手放进界面。 */
    interface MenuLook extends Action {
        /** 顺手把手中物品放进已支持模组界面的结果：没尝试、放进去了、槽满或拒收。 */
        enum Insertion { NONE, INSERTED, REJECTED }

        /** 界面里有什么：物品 ID 到件数，按界面里的先后；内容没同步完或界面认不出时为空。 */
        Optional<Map<String, Integer>> contents();

        /** 这次点开界面时有没有把手中物品放进容器空槽。 */
        default Insertion insertion() {
            return Insertion.NONE;
        }

        /**
         * 这次顺手放入实际搬过去的件数：按动手前后背包里该物品的减少量记账。
         * 快速移动整份都过去时就是手上那份的件数，不能把一次快速移动当成一件；
         * 已确认放进去了（INSERTED）而给不出减少量时按一件记。
         */
        default int insertedCount() {
            return 1;
        }

        /** 容器那一侧看到的稀罕贵重物品（taken=0，只打开查看不取物）；测试替身默认为空。 */
        default List<RareLootNotice.SeenPrecious> preciousItems() {
            return List.of();
        }

        /** 点开的界面是不是不在已支持的容器布局里（例如未专门联动的模组厨锅界面）。 */
        default boolean unrecognizedLayout() {
            return false;
        }

        /**
         * 认不出布局时关窗前抓下的只读现场：菜单类型加上不是角色背包的槽里可能有什么。
         * 没抓到（槽位一直没同步完、界面先一步没了）或认得出布局时为空。
         */
        default Optional<MenuContent.UnrecognizedMenuSnapshot> unrecognizedSnapshot() {
            return Optional.empty();
        }

        /** 未识别界面关窗前抓的那张连界面截图保存到了哪；没接画面取帧通道或没拍到时为空。 */
        default Optional<Path> unrecognizedSnapshotImage() {
            return Optional.empty();
        }

        /** 点开的是不是物流网络终端界面（不是普通箱子容器，不写进世界记忆容器表）。 */
        default boolean isNetworkTerminal() {
            return false;
        }

        /** 点开的是物流网络终端界面时，同步完成后给出的真实网络状态与存货摘要；超时未同步完时为空。 */
        default Optional<String> networkTerminalSummary() {
            return Optional.empty();
        }
    }
}
