// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.inventory.drops;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.Set;
import java.util.function.Supplier;

import net.minecraft.world.entity.player.Player;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

import org.maiwithu.maicraft.behavior.navigation.TerrainPermit;
import org.maiwithu.maicraft.behavior.navigation.WalkRun;
import org.maiwithu.maicraft.behavior.navigation.WalkTo;
import org.maiwithu.maicraft.behavior.navigation.goal.GoalCompiler;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.world.ArrowPickups;
import org.maiwithu.maicraft.game.world.DropConfirmations;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.Interruptibility;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.game.world.WorldEntities;

/**
 * 捡起掉出来的东西的生产实现：动手后脚边新冒出来的掉落物（挖下的矿、剪下的羊毛），
 * 一件件走过去让原版拾取吸进包。自己射出去插在近处地上的箭也算这一下带出来的，一起捡回来。
 *
 * <p>只捡这一下带出来的：动手前就躺在地上的东西不是这次的，不去碰。走路交给走到（不挖不垫，
 * 不会为捡一团羊毛走下悬崖）；人已经站在原版拾取范围内时不再寻路，原地等它吸进包。
 * 东西进没进包以地上那件消失为准，限时没捡到如实失败，不把"走过去了"当成"捡到了"；
 * 放弃哪一件都把现场（离几格、怎么失败的）留进收场话，不拿一句「走不过去」盖掉矛盾。
 */
public final class ClientDropPickup implements PicksUpDrops {

    /** 只认近处的：挖下、剪下的东西就落在动手的地方附近，走远了的不算这一下带出来的。 */
    private static final double NEARBY_BLOCKS = Scope.DEFAULT_RADIUS_BLOCKS;
    /** 先走到掉落物旁边，格子相邻时仍要按实际距离核对能否吸进包。 */
    private static final double PICKUP_REACH_BLOCKS = 1.0;

    /**
     * 掉落物是否处在给定拾取因果域内（纯函数）：
     * 有固定锚点时圆心锁在被交互方块中心，角色走去捡第一件后圆心不会跟着漂移到邻近运转机器旁。
     */
    static boolean withinScope(double itemX, double itemY, double itemZ,
            double centerX, double centerY, double centerZ, double radiusBlocks) {
        double dx = itemX - centerX;
        double dy = itemY - centerY;
        double dz = itemZ - centerZ;
        return dx * dx + dy * dy + dz * dz <= radiusBlocks * radiusBlocks;
    }

    /**
     * 正在追捡的掉落物是否仍在固定锚点的因果半径内（纯函数）：
     * 未设固定锚点时恒为真；设了固定锚点时，若掉落物被传送带或水流冲出范围则立刻放弃，不中途追出范围。
     */
    static boolean stillInAnchoredScope(double itemX, double itemY, double itemZ, Scope scope) {
        if (scope == null || scope.anchor() == null) return true;
        return withinScope(itemX, itemY, itemZ,
                scope.anchor().getX() + 0.5, scope.anchor().getY() + 0.5, scope.anchor().getZ() + 0.5,
                scope.radiusBlocks());
    }

    /**
     * 单轮顺手拾取是否已触及总耗时上限或最大目标数上限（纯函数）：
     * 到限即收手，防止附近持续吐料的粉碎轮或产线把拾取阶段无限拖长。
     */
    static boolean budgetExhausted(int elapsedTicks, int handledTargets, Scope scope) {
        if (scope == null) return false;
        if (scope.maxTotalTicks() > 0 && elapsedTicks >= scope.maxTotalTicks()) return true;
        return scope.maxTargets() > 0 && handledTargets >= scope.maxTargets();
    }

    // 原版拾取的真实判据（Player.tick）：玩家包围盒向外扩横向 1.0 格、纵向 0.5 格后，与掉落物的
    // 包围盒相交就吸进包。玩家身体半宽 0.3、高一格半多，掉落物是四分之一格的小盒子；按中心距折算，
    // 横向各轴差到 1.425 格以内、纵向比脚低不到 0.625 格（或高到 2.425 格以内）都吸得着。
    private static final double PLAYER_HALF_WIDTH = 0.3;
    private static final double PICKUP_BOX_INFLATE = 1.0;
    private static final double ITEM_HALF_WIDTH = 0.125;
    private static final double PICKUP_HORIZONTAL_REACH = PLAYER_HALF_WIDTH + PICKUP_BOX_INFLATE + ITEM_HALF_WIDTH;
    private static final double PICKUP_VERTICAL_REACH_BELOW = 0.5 + ITEM_HALF_WIDTH;
    private static final double PLAYER_HEIGHT = 1.8;
    private static final double PICKUP_VERTICAL_REACH_ABOVE = PLAYER_HEIGHT + 0.5 + ITEM_HALF_WIDTH;

    /**
     * 角色此刻站着不动、原版会不会把这件掉落物吸进包（纯函数）：横向各轴的中心距都在拾取范围内，
     * 且掉落物不比脚低过半格多、不比头高出半格。挖下的东西就落在旁边时先看这一条，
     * 吸得着就不必为它寻路——走一趟可能按「走不过去」收场，把吸一下就能捡到的贴身东西放弃掉。
     */
    static boolean withinPickupReach(double playerX, double playerFeetY, double playerZ,
            double itemX, double itemY, double itemZ) {
        if (Math.abs(itemX - playerX) > PICKUP_HORIZONTAL_REACH) return false;
        if (Math.abs(itemZ - playerZ) > PICKUP_HORIZONTAL_REACH) return false;
        return withinVerticalPickupReach(playerFeetY, itemY);
    }

    /** 角色此刻脚底高度与掉落物高度差是否处在原版拾取盒纵向范围内（下探 0.625 格、上探 2.425 格）。 */
    static boolean withinVerticalPickupReach(double playerFeetY, double itemY) {
        return itemY >= playerFeetY - PICKUP_VERTICAL_REACH_BELOW
                && itemY <= playerFeetY + PICKUP_VERTICAL_REACH_ABOVE;
    }

    /**
     * 按角色脚底与掉落物的高度关系挑选拾取导航目标：
     * 东西在低一格台阶时要走下台阶。走到旁边仍够不着或需要扒开树叶时，继续走进掉落物所在列。
     */
    static GoalCompiler.Compiled pickupWalkGoal(BlockPos cell, boolean enterCell,
            double playerFeetY, double itemY) {
        double radius = enterCell ? 0.5 : PICKUP_REACH_BLOCKS;
        if (enterCell || !withinVerticalPickupReach(playerFeetY, itemY)) {
            return GoalCompiler.pickup(cell, radius);
        }
        return GoalCompiler.near(cell, radius);
    }

    // 已经按实际坐标排除了站着就能捡到的情况。寻路只看脚下格，抵达邻格后可能还差半步。
    static boolean needsFinalStep(ActionStatus walked, BlockPos feet, BlockPos cell) {
        return walked instanceof ActionStatus.Done && (feet.getX() != cell.getX() || feet.getZ() != cell.getZ());
    }

    /** 动手后等新掉落物冒出来的耐心（刻）；过了还没有就是这一下没掉东西。 */
    private static final int APPEAR_TICKS = 10;
    /** 每件东西的耐心；到点没捡到就放弃这一件，不在一件东西上耗着。 */
    private static final int GIVE_UP_TICKS = 100;
    /** 点名捡的那一件多给些耐心：落在十几格外、还在往下掉，走过去要几秒。 */
    private static final int ONE_GIVE_UP_TICKS = 200;
    /** 改成挖开、扒开走进去以后，一件最多再等这么多刻：挖几格要时间。 */
    private static final int OPEN_UP_GIVE_UP_TICKS = 400;
    /** 走到了旁边、它还躺着这么多刻（刻）：多半钻在树冠底下够不着，扒开树叶走进那一格。 */
    private static final int STUCK_BESIDE_TICKS = 20;

    /**
     * 服务器说收下了、背包里却还没涨上来时最多等几刻：原版先发「捡起」包、背包格子的变化下一刻才同步过来，
     * 不等这一下，上层按背包变化结算会把刚吸进来的那件漏掉。
     */
    private static final int INVENTORY_SYNC_TICKS = 10;

    /**
     * 背包是否已经跟上服务器确认收下的数（纯函数）：每样东西此刻身上的件数都不少于确认那一刻的件数加收下的件数。
     * 捡到的东西要等背包同步过来才算数，上层收场时按背包前后的变化逐样记账。
     *
     * @param expected 每样物品（注册 ID）至少该有几件
     * @param now      每样物品此刻身上有几件，没有的不在表里
     */
    static boolean inventoryCaughtUp(Map<String, Integer> expected, Map<String, Integer> now) {
        for (Map.Entry<String, Integer> entry : expected.entrySet()) {
            if (now.getOrDefault(entry.getKey(), 0) < entry.getValue()) return false;
        }
        return true;
    }

    private final Supplier<PlayerContext> context;
    private final WalkTo walks;
    /** 掉落物的事实确认：服务器说本玩家收了才算捡到，地上那件不见了不等于进了自己的包。 */
    private final DropConfirmations confirmations;

    public ClientDropPickup(Supplier<PlayerContext> context, WalkTo walks, DropConfirmations confirmations) {
        this.context = Objects.requireNonNull(context, "context");
        this.walks = Objects.requireNonNull(walks, "walks");
        this.confirmations = Objects.requireNonNull(confirmations, "confirmations");
    }

    @Override
    public Set<Integer> nearby() {
        return nearbyIn(Scope.DEFAULT);
    }

    @Override
    public Set<Integer> nearby(Scope scope) {
        return nearbyIn(scope == null ? Scope.DEFAULT : scope);
    }

    // 按指定因果域（固定锚点或当前角色、给定半径）扫描可拾取掉落物实体编号。
    private Set<Integer> nearbyIn(Scope scope) {
        Player player = player();
        Set<Integer> ids = new HashSet<>();
        if (player == null) return ids;
        double cx = scope.anchor() != null ? scope.anchor().getX() + 0.5 : player.getX();
        double cy = scope.anchor() != null ? scope.anchor().getY() + 0.5 : player.getY();
        double cz = scope.anchor() != null ? scope.anchor().getZ() + 0.5 : player.getZ();
        double radius = scope.radiusBlocks();
        // 因果域的圆心与半径交给遍历入口按实体坐标过滤；这里只留掉落物与可拾取箭的类型匹配。
        for (Entity entity : WorldEntities.loaded(player.level(), new Vec3(cx, cy, cz), radius)) {
            if (entity instanceof ItemEntity || ArrowPickups.retrievable(entity, player)) {
                ids.add(entity.getId());
            }
        }
        return ids;
    }

    /**
     * 这几件掉落物里，最近一分钟已经被角色收进背包的，按物品 ID 合计几个：走近时原版自动捡起的也算，
     * 只认服务器发给本玩家的拾取包——地上那件不见了不等于进了自己的包，别人捡走的、消失的不在这里。
     *
     * @param landedAt    要看的那几件：实体编号 → 落地那刻（不知道何时落地的给 {@link Long#MIN_VALUE}）
     * @param afterCursor 只认这个序号之后的拾取：上一回捡东西收场时记的那一刻
     */
    public Map<String, Integer> alreadyPickedUp(Map<Integer, Long> landedAt, long afterCursor) {
        Player player = player();
        if (player == null || landedAt.isEmpty()) return new LinkedHashMap<>();
        return pickedUpAmong(confirmations.recentPickups(player), landedAt, afterCursor);
    }

    /**
     * 拾取包里哪些算"这几件进了包"：实体编号对得上、在它落地之后、在上一回收场之后，按物品 ID 合计几个。
     * 同一件上一回已经报过"在背包里了"，这回就不再报一遍。
     */
    static Map<String, Integer> pickedUpAmong(List<DropConfirmations.Pickup> pickups, Map<Integer, Long> landedAt,
            long afterCursor) {
        Map<String, Integer> byItem = new LinkedHashMap<>();
        for (DropConfirmations.Pickup pickup : pickups) {
            Long landed = landedAt.get(pickup.entityId());
            if (landed == null || pickup.cursor() <= afterCursor || pickup.tick() < landed) continue;
            byItem.merge(pickup.itemId(), pickup.amount(), Integer::sum);
        }
        return byItem;
    }

    /** 此刻掉落物确认的序号：一回捡东西收场时记下，下一回只认这之后进包的；没有角色时给空。 */
    public OptionalLong cursor() {
        Player player = player();
        return player == null ? OptionalLong.empty() : OptionalLong.of(confirmations.cursor(player));
    }

    @Override
    public Action pickUpNewSince(Set<Integer> before) {
        return new PickUp(before, null, Scope.DEFAULT);
    }

    @Override
    public Action pickUpNewSince(Set<Integer> before, Scope scope) {
        return new PickUp(before, null, scope == null ? Scope.DEFAULT : scope);
    }

    /**
     * 捡起指定的那一件（扔出去的末影之眼落下的那颗，或点名要捡的地上掉落物）：离得远一点也走过去，别的东西不碰；
     * 那一件没捡到（走不过去、被别人捡走、消失了）如实失败，不把"走过去了"当成"捡到了"。
     */
    @Override
    public Action pickUpOne(int entityId) {
        return new PickUp(Set.of(), entityId, Scope.DEFAULT);
    }

    /**
     * 捡完收场：捡到过（哪怕还差几件，差的由上层按身上的清点后再补）或者压根没有东西要捡，算这一批做完；
     * 一件都没捡到、又有东西确实没进包，就如实说没捡到，不按做完收——做完却零收获的收场让上层对不上账，
     * 拆了方块却报「做完了但一件都没拿到」就是这么来的（实机 10-21 收床与采掘的空手结果）。
     */
    static ActionStatus conclude(int picked, int missed, int vanished, List<String> giveUpReasons) {
        if (picked > 0 || missed == 0) return ActionStatus.done();
        if (missed == vanished) {
            return ActionStatus.failed(Problem.of(Problem.Kind.STUCK, "有 " + vanished
                    + " 件掉出的东西不见了，但服务器没有记到是本玩家收的（被别人捡走、烧毁或消失了），没捡到", null));
        }
        // 放弃时留了现场（离几格、中间怎么失败的）就带上：attempts 只剩一句「走不过去」会跟现场矛盾。
        String evidence = giveUpReasons.isEmpty() ? "" : "当时：" + String.join("；", giveUpReasons) + "。";
        return ActionStatus.failed(Problem.of(Problem.Kind.STUCK,
                "有 " + (missed - vanished) + " 件掉出的东西没捡到（走不过去，或走到了还在地上）"
                        + (vanished > 0 ? "，另有 " + vanished + " 件不见了但不是自己收的" : "")
                        + "，先不捡了" + evidence, null));
    }

    private Player player() {
        PlayerContext current = context.get();
        return current == null ? null : current.player();
    }

    /** 一件件捡起新掉出来的东西：走到它脚下那一格，它从地上消失就是捡到了，下一件接着来。 */
    private final class PickUp implements Action {

        /** 出手前就在地上的，以及捡不到放弃了的：都不再去碰。 */
        private final Set<Integer> skip;
        /** 只捡这一件（游戏实体编号）；为 null 时捡因果域内新冒出来的全部。 */
        private final Integer only;
        /** 本轮拾取的因果域锚点、半径与总耗时/目标数上限。 */
        private final Scope scope;
        /** 本轮拾取累计推进了多少刻：到总耗时上限即收手，防止附近机器持续出料拖住整轮任务。 */
        private int elapsedTicks;
        private Integer current;
        private BlockPos walkingTo;
        private boolean pickupHeightLocked;
        private WalkRun walk;
        /** 这一件已经改成扒开树叶走进它那一格；走到旁边后又等了几刻。 */
        private boolean clearingLeaves;
        private int besideTicks;
        private int waited;
        private int missed;
        private int picked;
        /** 不见了但服务器没说是本玩家收的：被别人捡走、并进了别的堆或消失了。 */
        private int vanished;
        /** 背包装不下、没去捡的那几样（按名字）。 */
        private final LinkedHashSet<String> noRoom = new LinkedHashSet<>();
        /** 放弃每一件时留下的现场（离几格、怎么失败的）；收场话里带给上层。 */
        private final List<String> giveUpReasons = new ArrayList<>();
        /** 开始捡那一刻的确认序号；只认这之后本玩家的拾取。 */
        private Long cursor;
        /** 还没看到新东西冒出来时已经等了几刻：掉落物要过一两刻才同步到客户端。 */
        private int appearWaited;
        /** 正在捡的那一件是什么（物品注册 ID）：它从地上消失后靠这个知道背包里该涨哪样。 */
        private String currentItem;
        /** 服务器确认收下的每样东西，背包里至少该有几件；收场前等背包同步到这个数。 */
        private final Map<String, Integer> expectedCounts = new HashMap<>();
        /** 东西都捡完后，等背包同步已经等了几刻。 */
        private int syncWaited;
        /** 被叫先到安全处再停、走过去的路上悬在半空：只推进这一趟走路到落地站稳；暂停时清掉。 */
        private boolean stopping;

        PickUp(Set<Integer> before, Integer only, Scope scope) {
            this.skip = new HashSet<>(before);
            this.only = only;
            this.scope = Objects.requireNonNull(scope, "scope");
        }

        @Override
        public ActionStatus tick(TickContext tick) {
            // 收尾途中：只把走过去的这一趟推进到落地站稳，落地后原地等着，不换下一件、不扒树叶、不另起一趟走。
            if (stopping) {
                if (walk != null && !walk.stoppedSafely()) walk.tick(tick);
                return ActionStatus.running();
            }
            Player player = player();
            if (player == null) {
                return ActionStatus.failed(Problem.of(Problem.Kind.WRONG_TIME, "这一刻掌握不到角色，捡不了", null));
            }
            if (cursor == null) cursor = confirmations.cursor(player);
            elapsedTicks++;
            Entity drop = current == null ? null : player.level().getEntity(current);
            if (current != null && (drop == null || !drop.isAlive())) {
                // 地上那件不在了：服务器的拾取包说是本玩家收的才算捡到；没说就是别人拿走或消失了，不冒充捡到。
                int amount = confirmations.pickedUpEntity(player, current, cursor);
                if (amount > 0) {
                    picked++;
                    // 记下背包里这样东西至少该有几件：拾取包先到、背包格子后到，收场前要等背包涨上来。
                    if (currentItem != null) {
                        expectedCounts.merge(currentItem, count(player, currentItem) + amount, (was, fresh) -> was + amount);
                    }
                } else {
                    vanished++;
                    missed++;
                }
                current = null;
            } else if (current != null && ++waited > (clearingLeaves ? OPEN_UP_GIVE_UP_TICKS
                    : only != null ? ONE_GIVE_UP_TICKS : GIVE_UP_TICKS)) {
                skip.add(current);
                gaveUp(drop, "等了 " + waited / 20 + " 秒它还在地上，人离它 "
                        + (drop == null ? "?" : round1(drop.distanceTo(player))) + " 格");
                current = null;
            }
            // 非点名拾取触及单轮总耗时上限时立即停止追逐当前目标，避免被持续吐料的机器拖死。
            if (only == null && current != null && scope.maxTotalTicks() > 0 && elapsedTicks >= scope.maxTotalTicks()) {
                skip.add(current);
                if (picked == 0) {
                    gaveUp(drop, "达到单轮拾取时长上限（" + (scope.maxTotalTicks() / 20) + " 秒），先不继续追捡");
                }
                current = null;
            }
            boolean capped = only == null && budgetExhausted(elapsedTicks, picked + missed, scope);
            if (current == null && (capped || !pickNext(player))) {
                // 一件都还没看到且未触及单轮上限：掉落物刚生成要过一两刻才同步过来，先等一等再说没有。
                if (!capped && picked == 0 && missed == 0 && ++appearWaited <= APPEAR_TICKS) {
                    return ActionStatus.running();
                }
                stopWalking();
                // 服务器说收下了、背包还没同步过来：再等几刻，让上层按背包变化结算时记得上刚吸进来的这件。
                if (!expectedCounts.isEmpty() && ++syncWaited <= INVENTORY_SYNC_TICKS
                        && !inventoryCaughtUp(expectedCounts, counts(player, expectedCounts))) {
                    return ActionStatus.running();
                }
                // 点名捡的那一件没进包：走不过去、被别人捡走或消失了，如实说没捡到。
                if (only != null && picked == 0) {
                    return ActionStatus.failed(Problem.of(Problem.Kind.STUCK,
                            "那一件没捡到（走不过去，或被别人捡走、消失了）"
                                    + (giveUpReasons.isEmpty() ? "" : "：" + String.join("；", giveUpReasons)), null));
                }
                if (!noRoom.isEmpty() && picked == 0 && missed == 0) {
                    // 一件都没捡、掉的东西全是背包装不下的：如实说背包满了，不说成走不过去。
                    return ActionStatus.failed(Problem.of(Problem.Kind.INVENTORY_FULL, "背包满了，掉出的 "
                            + String.join("、", noRoom) + " 装不下，没捡", "腾出几格再捡"));
                }
                return conclude(picked, missed, vanished, giveUpReasons);
            }
            return walkToward(player, player.level().getEntity(current), tick);
        }

        // 挑下一件这次新掉出来的、离得最近的东西；点名捡一件时只看那一件还在不在。没有了返回假。
        private boolean pickNext(Player player) {
            Set<Integer> fresh = only == null ? nearbyIn(scope) : stillThere(player, only);
            fresh.removeAll(skip);
            Entity best = null;
            for (int id : fresh) {
                Entity entity = player.level().getEntity(id);
                // 背包装不下的（没有空格、同种的堆也满了）走过去也吸不进来：记下来，不白跑。
                ItemStack stack = entity instanceof ItemEntity item ? item.getItem() : ArrowPickups.item(entity);
                // 单件机器出料只追指定物品，先筛种类再判断背包能否容纳。
                if (scope.itemId() != null && !scope.itemId().equals(itemId(stack))) continue;
                if (!stack.isEmpty() && !fits(player, stack)) {
                    skip.add(id);
                    noRoom.add(stack.getHoverName().getString());
                    continue;
                }
                if (entity != null && (best == null || entity.distanceToSqr(player) < best.distanceToSqr(player))) {
                    best = entity;
                }
            }
            if (best == null) return false;
            current = best.getId();
            currentItem = best instanceof ItemEntity item ? itemId(item.getItem()) : itemId(ArrowPickups.item(best));
            waited = 0;
            clearingLeaves = false;
            return true;
        }

        // 点名的那一件还躺在世界里就只看它，不论离得多远。
        private Set<Integer> stillThere(Player player, int id) {
            Set<Integer> found = new HashSet<>();
            Entity entity = player.level().getEntity(id);
            if (entity != null && entity.isAlive()) found.add(id);
            return found;
        }

        // 东西还在滚动：它换了格子就重新起步走向新的那一格。
        private ActionStatus walkToward(Player player, Entity drop, TickContext tick) {
            // 固定锚点拾取途中重检：若掉落物被水流或传送带冲出因果半径，立即放弃不中途追出或升级挖路许可。
            if (only == null && drop != null && !stillInAnchoredScope(drop.getX(), drop.getY(), drop.getZ(), scope)) {
                skip.add(current);
                stopWalking();
                current = null;
                clearingLeaves = false;
                return ActionStatus.running();
            }
            // 人已经站在原版拾取范围内：不再寻路，原地等它吸进包。挖下的东西就落在旁边时，
            // 走一趟寻路可能按「走不过去」收场，把吸一下就能捡到的贴身东西放弃掉（实机收回临时合成台，
            // 掉落物就在 1-2 格外的平地上，attempts 只说走不过去）。
            if (drop != null && withinPickupReach(player.getX(), player.getY(), player.getZ(),
                    drop.getX(), drop.getY(), drop.getZ())) {
                stopWalking();
                return ActionStatus.progressed();
            }
            BlockPos cell = drop.blockPosition();
            boolean needPickupHeight = clearingLeaves || !withinVerticalPickupReach(player.getY(), drop.getY());
            // 先按水平接近走到台阶唇沿后，若因低一格高度差仍够不着拾取盒，立即切到要求脚底进入可拾取高度的目标走下台阶。
            if (walk == null || !cell.equals(walkingTo) || (needPickupHeight && !pickupHeightLocked)) {
                startWalk(cell, player.getY(), drop.getY(), clearingLeaves);
            }
            ActionStatus walked = walk.tick(tick);
            // 平地上继续走近，不增加挖路许可，也不重置这一件的等待时间。树叶挡路仍按树冠下拾取处理。
            if (!clearingLeaves && needsFinalStep(walked, player.blockPosition(), cell)
                    && !underLeaves(drop.level(), cell)) {
                startWalk(cell, player.getY(), drop.getY(), true);
                return ActionStatus.progressed();
            }
            // 走到了旁边它还躺着、它那一格头顶是树叶：砍树掉下的原木常钻在云杉低垂的树冠底下，人站不进去也吸不到。
            // 像玩家一样扒开树叶走进那一格；只为树冠底下的东西这样做，不为一件东西挖土开路。
            // 掉的是一整堆也一样（连锁挖一条矿脉，掉落物都落在一格、并成一堆，常滚进挖空的矿洞里够不着）：
            // 为一整堆挖开一格天然方块去拿是值得的，真人也会；单件的照旧不为它挖土开路。
            // 实机 10-13 长程挖矿连锁挖了 8 格铁矿，8 个粗铁滚进旁边的空洞，"走过去了还在地上"整趟白干。
            // 箭不为它扒树叶、挖土：够不着就算了。
            if (walked instanceof ActionStatus.Done && !clearingLeaves && ++besideTicks > STUCK_BESIDE_TICKS
                    && drop instanceof ItemEntity && (underLeaves(drop.level(), cell) || wholePile(drop))) {
                clearingLeaves = true;
                waited = 0;
                stopWalking();
                return ActionStatus.progressed();
            }
            if (walked instanceof ActionStatus.Failed && !clearingLeaves && wholePile(drop)) {
                // 一整堆在只走路到不了的地方（掉进脚下几格深的矿洞）：挖开天然方块去拿，只这一回。
                // 实机 10-13 长程挖矿连锁挖出 10 个粗铁，落在脚下四格的洞里，只走路找不到路就放弃了。
                clearingLeaves = true;
                waited = 0;
                stopWalking();
                return ActionStatus.progressed();
            }
            if (walked instanceof ActionStatus.Failed failed) {
                // 寻路说走不过去，但人此刻已经站在拾取范围里：吸一下就捡到了，站着等，不放弃这一件。
                if (withinPickupReach(player.getX(), player.getY(), player.getZ(),
                        drop.getX(), drop.getY(), drop.getZ())) {
                    stopWalking();
                    return ActionStatus.progressed();
                }
                // 走不过去就别指望它自己吸过来了：放弃这一件，挑下一件；把走到给的真实原因与离几格带出去。
                skip.add(current);
                gaveUp(drop, "离它 " + round1(drop.distanceTo(player)) + " 格，走过去失败：" + failed.problem().headline());
                current = null;
                stopWalking();
            }
            return ActionStatus.progressed();
        }

        private void startWalk(BlockPos cell, double feetY, double itemY, boolean enterCell) {
            stopWalking();
            walkingTo = cell;
            pickupHeightLocked = enterCell || !withinVerticalPickupReach(feetY, itemY);
            besideTicks = 0;
            GoalCompiler.Compiled goal = pickupWalkGoal(cell, enterCell, feetY, itemY);
            walk = walks.start(goal, clearingLeaves ? TerrainPermit.NATURAL : TerrainPermit.WALK_ONLY);
        }

        // 放弃这一件：掉落物记成没捡到并留下现场；自己的箭够不着就算了，不让这一批算没捡完。
        private void gaveUp(Entity drop, String why) {
            if (drop == null) missed++;
            if (drop instanceof ItemEntity) {
                missed++;
                giveUpReasons.add(why);
            }
        }

        // 一位小数的距离：写进收场话里的现场证据，不长串小数。
        private static String round1(double value) {
            return String.valueOf(Math.round(value * 10.0) / 10.0);
        }

        // 地上那件是一整堆（两件以上并在一起）。
        private static boolean wholePile(Entity drop) {
            return drop instanceof ItemEntity item && item.getItem().getCount() >= 2;
        }

        // 背包装得下这件：有空格，或同种同组件的那一堆还没满。只看主背包和快捷栏（拾取只往这里放）。
        private static boolean fits(Player player, ItemStack stack) {
            for (ItemStack held : player.getInventory().items) {
                if (held.isEmpty()) return true;
                if (ItemStack.isSameItemSameComponents(held, stack) && held.getCount() < held.getMaxStackSize()) return true;
            }
            return false;
        }

        // 物品注册 ID；空的给 null（不知道该涨哪样就不等背包同步）。
        private static String itemId(ItemStack stack) {
            return stack.isEmpty() ? null : BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
        }

        // 主背包和快捷栏里这样东西一共几件（拾取只往这里放）。
        private static int count(Player player, String id) {
            int total = 0;
            for (ItemStack held : player.getInventory().items) {
                if (!held.isEmpty() && id.equals(itemId(held))) total += held.getCount();
            }
            return total;
        }

        // 只数要等的那几样此刻身上各几件。
        private static Map<String, Integer> counts(Player player, Map<String, Integer> wanted) {
            Map<String, Integer> now = new HashMap<>();
            for (String id : wanted.keySet()) now.put(id, count(player, id));
            return now;
        }

        // 这一格头顶（上面一格）是树叶。
        private static boolean underLeaves(Level level, BlockPos cell) {
            return level.getBlockState(cell.above()).is(BlockTags.LEAVES);
        }

        private void stopWalking() {
            if (walk != null) {
                walk.close();
                walk = null;
                walkingTo = null;
                pickupHeightLocked = false;
            }
        }

        @Override public void pause() {
            stopping = false;
            if (walk != null) walk.pause();
        }

        @Override public void close() {
            stopWalking();
        }

        // 走过去的路上悬在半空停不得；站在旁边等它吸进包、走在地上是正常干活。
        @Override public Interruptibility interruptibility() {
            return walk != null && walk.interruptibility() == Interruptibility.UNSAFE_TO_STOP
                    ? Interruptibility.UNSAFE_TO_STOP : Interruptibility.WORKING;
        }

        // 被叫先到安全处再停：转给走路，悬在半空的先落地、落地才算停稳；站着等、走在地上时现在就能停。
        @Override public boolean stopSafely() {
            stopping = walk != null && walk.stopSafely();
            return stopping;
        }

        @Override public boolean stoppedSafely() {
            return !stopping || walk == null || walk.stoppedSafely();
        }

        @Override
        public String describe() {
            return "捡起脚边新掉出的东西";
        }
    }
}
