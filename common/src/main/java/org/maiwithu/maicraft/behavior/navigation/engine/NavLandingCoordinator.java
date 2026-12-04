// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation.engine;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.function.Supplier;

import it.unimi.dsi.fastutil.longs.LongSet;
import it.unimi.dsi.fastutil.longs.LongSets;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

import org.maiwithu.maicraft.behavior.landing.BoatOptions;
import org.maiwithu.maicraft.behavior.landing.BoatPlan;
import org.maiwithu.maicraft.behavior.landing.BoatRescue;
import org.maiwithu.maicraft.behavior.landing.CatchesFall;
import org.maiwithu.maicraft.behavior.landing.EmergencyLanding;
import org.maiwithu.maicraft.behavior.landing.LandingAid;
import org.maiwithu.maicraft.behavior.landing.LandingGeometry;
import org.maiwithu.maicraft.behavior.landing.LandingOptions;
import org.maiwithu.maicraft.behavior.landing.LandingPlan;
import org.maiwithu.maicraft.behavior.landing.LandingRescue;
import org.maiwithu.maicraft.behavior.landing.WaterLandingWindow;
import org.maiwithu.maicraft.behavior.landing.spi.FallBrake;
import org.maiwithu.maicraft.behavior.navigation.util.BlockPassability;
import org.maiwithu.maicraft.game.player.FallDamage;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.player.PlayerInput;
import org.maiwithu.maicraft.game.world.InteractionRange;

/**
 * 寻路落地救援与空中刹车协调件：负责计划内高空下落的出发前备料、空中刹车与转向接管、
 * 落地后收回所放物品并记账，以及意外坠落时的就地救援兜底。
 *
 * <p>计划内需救援下落时按“空中刹车（如喷气背包）→ 落地物品（水桶、蛛网、干草等）→ 船落”顺序选择；
 * 若当前均不可用则返回 {@link Step#BLOCKED} 触发重算，绝不盲目跳崖。
 */
final class NavLandingCoordinator {

    /** 意外坠落扫不到落点时的节流间隔（刻），避免每刻重复扫周围地形。 */
    static final long EMERGENCY_SEARCH_INTERVAL_TICKS = 5L;

    /** 本刻对寻路步进器的调度决定。 */
    enum Step {
        /** 照常推进步进器。 */
        ENGINE,
        /** 救援占用角色控制（出发点备料或落地后站稳收回），本刻不推进步进器。 */
        HOLD,
        /** 计划内高空下落缺少可用救援或出发前备料失败，禁止起跳并触发重算。 */
        BLOCKED
    }

    /** 现场感知与救援构造接口：生产走真实世界读法，离线单测可注入轻量替身。 */
    interface LandingProbe {
        boolean onGround(PlayerContext context);
        boolean isPassenger(PlayerContext context);
        float yaw(PlayerContext context);
        boolean standsAt(PlayerContext context, BlockPos cell);
        Optional<CatchesFall> planAidedFall(PlayerContext context, BlockPos from, BlockPos to,
                                            boolean mayUseLandingAids, Predicate<BlockPos> protectedCell,
                                            LongSet noEntryCells);
        boolean emergencyNeeded(PlayerContext context);
        Optional<CatchesFall> findEmergencyRescue(PlayerContext context, Predicate<BlockPos> protectedCell,
                                                  LongSet noEntryCells);
    }

    private static final LandingProbe LIVE_PROBE = new LiveLandingProbe();

    private final Supplier<List<FallBrake>> fallBrakes;
    private final LandingProbe probe;
    private Predicate<BlockPos> protectedCell;
    private CatchesFall rescue;
    private BlockPos activePlannedFrom;
    private BlockPos activePlannedTo;
    private boolean departureReady;
    private boolean leftGround;
    private long emergencySearchedTick = Long.MIN_VALUE;
    private String blockedReason;
    private final List<String> notes = new ArrayList<>();
    private final List<BlockPos> leftInPlace = new ArrayList<>();

    NavLandingCoordinator(Supplier<List<FallBrake>> fallBrakes, Predicate<BlockPos> protectedCell) {
        this(fallBrakes, protectedCell, LIVE_PROBE);
    }

    /** 包级离线测试构造器：允许注入可控的现场感知与方案挑选策略。 */
    NavLandingCoordinator(Supplier<List<FallBrake>> fallBrakes, Predicate<BlockPos> protectedCell,
                          LandingProbe probe) {
        this.fallBrakes = fallBrakes == null ? List::of : fallBrakes;
        this.protectedCell = protectedCell == null ? cell -> false : protectedCell;
        this.probe = Objects.requireNonNull(probe, "probe");
    }

    /** 切换世界或刷新保护规则时更新落点保护判断回调。 */
    void updateProtectedCell(Predicate<BlockPos> protectedCell) {
        this.protectedCell = protectedCell == null ? cell -> false : protectedCell;
    }

    /**
     * 只读探测当前是否存在可用空中刹车（如穿着且有气的喷气背包）：
     * {@link FallBrake#brake} 仅返回待命刹车对象而不触发开关或发包，直接丢弃探测结果无副作用。
     */
    boolean hasFallBrakeAvailable(PlayerContext context) {
        return queryFallBrake(context).isPresent();
    }

    /** 当前是否正在进行落地救援或空中刹车；供生存需求的坠落防护判断互斥让行。 */
    boolean inProgress() {
        return rescue != null && !rescue.complete();
    }

    /** 离地后的空中阶段是否由救援接管视角、潜行与空中水平转向。 */
    boolean steersAirborne() {
        return rescue != null && departureReady && leftGround && !rescue.complete();
    }

    /** 本趟走路期间全部已收尾落地救援的中文经过记录。 */
    List<String> notes() {
        return List.copyOf(notes);
    }

    /** 本趟走路期间落地救援放下后未能收回、留在原地的方块格列表。 */
    List<BlockPos> leftInPlace() {
        return List.copyOf(leftInPlace);
    }

    /** 最近一次返回 {@link Step#BLOCKED} 的中文原因说明。 */
    String blockedReason() {
        return blockedReason;
    }

    /**
     * 每刻在步进器推进前调用一次，协调计划内高空下落准备、空中救援推进、落地收回与意外坠落兜底。
     */
    Step beforeStep(PlayerContext context, BlockPos plannedFallFrom, BlockPos plannedFallTo,
                    boolean currentIsRescueFall, boolean mayUseLandingAids, LongSet sacred) {
        if (context == null) return Step.ENGINE;
        LongSet noEntry = sacred == null ? LongSets.emptySet() : sacred;
        if (rescue == null) {
            Step startStep = tryStart(context, plannedFallFrom, plannedFallTo,
                    currentIsRescueFall, mayUseLandingAids, noEntry);
            if (startStep != null) return startStep;
        }
        if (!departureReady) {
            return prepareAtEdge(context, plannedFallFrom, plannedFallTo, currentIsRescueFall);
        }
        return tickActiveRescue(context, plannedFallFrom, plannedFallTo, currentIsRescueFall);
    }

    /** 空中阶段委托当前救援计算本刻水平转向与潜行按键。 */
    PlayerInput.Movement airborneMovement(PlayerContext context, float yaw) {
        if (rescue == null) return PlayerInput.Movement.STOPPED;
        return rescue.steering(context, yaw);
    }

    /** 走路被取消、人工接管或切换世界时安全结束进行中的救援并完成经过与方块记账。 */
    void stop(PlayerContext context, String reason) {
        if (rescue == null) return;
        if (context != null) rescue.stop(context, reason);
        conclude();
    }

    /** 包级测试接口：直接挂入一份救援替身，用于离线验证收场记账、进行态与中止语义。 */
    void attachForTest(CatchesFall rescue) {
        this.rescue = rescue;
        this.departureReady = true;
    }

    /**
     * 按寻路统一脚位口径判断角色此刻是否站在指定出发格上，兼容灵魂沙、下半砖、耕地等矮支撑面。
     */
    static boolean standsAt(BlockGetter level, Vec3 position, BlockPos cell) {
        if (level == null || position == null || cell == null) return false;
        return BlockPassability.playerFeet(level, position.x, position.y, position.z).equals(cell);
    }

    // 尝试启动一次计划内高空救援或意外坠落兜底；成功挂上 rescue 时返回 null 让调用方继续本刻推进。
    private Step tryStart(PlayerContext context, BlockPos plannedFallFrom, BlockPos plannedFallTo,
                          boolean currentIsRescueFall, boolean mayUseLandingAids, LongSet noEntry) {
        if (currentIsRescueFall && plannedFallFrom != null && plannedFallTo != null
                && probe.onGround(context) && probe.standsAt(context, plannedFallFrom)) {
            Optional<CatchesFall> chosen = queryFallBrake(context);
            if (chosen.isEmpty()) {
                chosen = probe.planAidedFall(context, plannedFallFrom, plannedFallTo,
                        mayUseLandingAids, protectedCell, noEntry);
            }
            if (chosen.isEmpty()) {
                blockedReason = "这一跳会摔伤，但当前没有可用的落地救援办法（空中刹车、落地物品与船均不可用）";
                return Step.BLOCKED;
            }
            blockedReason = null;
            rescue = chosen.get();
            activePlannedFrom = plannedFallFrom.immutable();
            activePlannedTo = plannedFallTo.immutable();
            departureReady = false;
            leftGround = false;
            return null;
        }
        if (!probe.emergencyNeeded(context)) return Step.ENGINE;
        long tick = context.gameTick();
        if (emergencySearchedTick != Long.MIN_VALUE
                && tick - emergencySearchedTick < EMERGENCY_SEARCH_INTERVAL_TICKS) {
            return Step.ENGINE;
        }
        // 意外坠落同样优先问空中刹车，刹不住再就地扫落点放水、方块或船。
        Optional<CatchesFall> emergency = queryFallBrake(context);
        if (emergency.isEmpty()) {
            emergency = probe.findEmergencyRescue(context, protectedCell, noEntry);
        }
        if (emergency.isEmpty()) {
            emergencySearchedTick = tick;
            return Step.ENGINE;
        }
        blockedReason = null;
        rescue = emergency.get();
        activePlannedFrom = null;
        activePlannedTo = null;
        departureReady = true;
        leftGround = true;
        emergencySearchedTick = Long.MIN_VALUE;
        return null;
    }

    // 站在高台出发点备料：站定并由救援掌舵；路线变了立即放弃，备好放行起跳，备料失败则阻断起跳触发重算。
    private Step prepareAtEdge(PlayerContext context, BlockPos plannedFallFrom, BlockPos plannedFallTo,
                               boolean currentIsRescueFall) {
        boolean seated = probe.isPassenger(context);
        if (!probe.onGround(context) && !seated) {
            // 备料途中被推下或提前离地：立即切入空中救援阶段，不再等待地面备料。
            departureReady = true;
            leftGround = true;
            return tickActiveRescue(context, plannedFallFrom, plannedFallTo, currentIsRescueFall);
        }
        if (!seated && !matchesPlannedFall(currentIsRescueFall, plannedFallFrom, plannedFallTo)) {
            rescue.stop(context, "路线换了，不从这里跳");
            clear();
            return Step.ENGINE;
        }
        applySteering(context);
        if (rescue.prepare(context)) {
            departureReady = true;
            if (!rescue.touchedDown(context)) return Step.ENGINE;
            // 站在高台边缘直接坐进下面船里的情况无需再起跳，转入坐稳下船收船的 HOLD 阶段。
            leftGround = true;
            return Step.HOLD;
        }
        if (!rescue.failed()) return Step.HOLD;
        blockedReason = "这一跳会摔伤，要靠" + rescue.itemId() + "接住，但出发前没备好：" + rescue.detail();
        rescue.stop(context, blockedReason);
        conclude();
        return Step.BLOCKED;
    }

    private Step tickActiveRescue(PlayerContext context, BlockPos plannedFallFrom, BlockPos plannedFallTo,
                                  boolean currentIsRescueFall) {
        leftGround |= !probe.onGround(context);
        // 已经备好但尚未离地时路线发生变化：收手放弃这一跳，避免误放物品。
        if (!leftGround && activePlannedFrom != null
                && !matchesPlannedFall(currentIsRescueFall, plannedFallFrom, plannedFallTo)) {
            rescue.stop(context, "路线换了，不从这里跳");
            clear();
            return Step.ENGINE;
        }
        rescue.tick(context);
        if (rescue.complete()) {
            conclude();
            return Step.ENGINE;
        }
        if (leftGround && rescue.touchedDown(context)) {
            applySteering(context);
            return Step.HOLD;
        }
        return Step.ENGINE;
    }

    private Optional<CatchesFall> queryFallBrake(PlayerContext context) {
        if (context == null) return Optional.empty();
        List<FallBrake> brakes = fallBrakes.get();
        if (brakes == null || brakes.isEmpty()) return Optional.empty();
        for (FallBrake brake : brakes) {
            if (brake == null) continue;
            Optional<CatchesFall> candidate = brake.brake(context);
            if (candidate.isPresent()) return candidate;
        }
        return Optional.empty();
    }

    private boolean matchesPlannedFall(boolean currentIsRescueFall, BlockPos from, BlockPos to) {
        return currentIsRescueFall
                && Objects.equals(activePlannedFrom, from)
                && Objects.equals(activePlannedTo, to);
    }

    private void applySteering(PlayerContext context) {
        if (context.input() != null) {
            context.input().applySteering(yaw -> rescue.steering(context, yaw), probe.yaw(context), context.gameTick());
        }
    }

    private void conclude() {
        String rescueResult = rescue.failed() ? "落地救援没成" : "落地救援";
        BlockPos feet = rescue.landingFeet();
        String where = feet == null ? "未知" : feet.toShortString();
        notes.add(rescueResult + "（" + rescue.itemId() + "，落点 " + where + "）：" + rescue.detail());
        // 同一格先放后收：第二次出现表示已收回，从留在原地的清单中抵消。
        List<BlockPos> placed = new ArrayList<>();
        for (CatchesFall.Change change : rescue.drainChanges()) {
            if (!placed.remove(change.position())) placed.add(change.position());
        }
        leftInPlace.addAll(placed);
        clear();
    }

    /**
     * 校验能否在指定落点执行放船兜底救援：须允许使用落地办法，且落点不得位于保护区或目标神圣格内。
     */
    static boolean mayPlaceBoatAt(boolean mayUseLandingAids, BlockPos cell,
                                  Predicate<BlockPos> protectedCell, LongSet noEntryCells) {
        if (!mayUseLandingAids || cell == null) return false;
        if (protectedCell != null && protectedCell.test(cell)) return false;
        return noEntryCells == null || !noEntryCells.contains(cell.asLong());
    }

    private void clear() {
        rescue = null;
        activePlannedFrom = null;
        activePlannedTo = null;
        departureReady = false;
        leftGround = false;
    }

    /** 生产环境现场感知实现：仅基于双端公共 {@code Player} 与 {@code Level} 挑选落地物品或船方案。 */
    private static final class LiveLandingProbe implements LandingProbe {

        @Override public boolean onGround(PlayerContext context) {
            Player player = context.player();
            return player != null && player.onGround();
        }

        @Override public boolean isPassenger(PlayerContext context) {
            Player player = context.player();
            return player != null && player.isPassenger();
        }

        @Override public float yaw(PlayerContext context) {
            Player player = context.player();
            return player == null ? 0.0f : player.getYRot();
        }

        @Override public boolean standsAt(PlayerContext context, BlockPos cell) {
            Player player = context.player();
            Level level = context.gameLevel();
            return player != null && level != null && NavLandingCoordinator.standsAt(level, player.position(), cell);
        }

        @Override public Optional<CatchesFall> planAidedFall(PlayerContext context, BlockPos from, BlockPos to,
                                                             boolean mayUseLandingAids,
                                                             Predicate<BlockPos> protectedCell, LongSet noEntryCells) {
            Player player = context.player();
            Level level = context.gameLevel();
            if (player == null || level == null) return Optional.empty();
            int drop = Math.max(0, from.getY() - to.getY());
            FallDamage damage = FallDamage.capture(player);
            List<LandingPlan> usable = selectLandingPlans(player, level, to, drop,
                    mayUseLandingAids, protectedCell, noEntryCells, damage);
            if (!usable.isEmpty()) {
                return Optional.of(LandingRescue.planned(usable, protectedCell, noEntryCells));
            }
            if (!mayPlaceBoatAt(mayUseLandingAids, to, protectedCell, noEntryCells)) return Optional.empty();
            BoatOptions boatOptions = BoatOptions.capture(player);
            BoatPlan fromEdge = boatOptions.fromEdge(level, from, to, level::isLoaded);
            if (fromEdge != null) return Optional.of(BoatRescue.planned(fromEdge));
            BoatPlan midair = boatOptions.midair(level, to, level::isLoaded);
            if (midair != null && boatOptions.airborneWindow(drop, damage.gravity(), 0.0)) {
                return Optional.of(BoatRescue.planned(midair));
            }
            return Optional.empty();
        }

        @Override public boolean emergencyNeeded(PlayerContext context) {
            Player player = context.player();
            return player != null && EmergencyLanding.needed(player);
        }

        @Override public Optional<CatchesFall> findEmergencyRescue(PlayerContext context,
                                                                   Predicate<BlockPos> protectedCell,
                                                                   LongSet noEntryCells) {
            if (context.player() == null || context.gameLevel() == null) return Optional.empty();
            return Optional.ofNullable(EmergencyLanding.find(context, protectedCell, noEntryCells));
        }

        private static List<LandingPlan> selectLandingPlans(Player player, Level level, BlockPos to, int drop,
                                                            boolean mayUseLandingAids,
                                                            Predicate<BlockPos> protectedCell,
                                                            LongSet noEntryCells, FallDamage damage) {
            LandingOptions options = LandingOptions.capture(player, mayUseLandingAids);
            if (!options.allowed()) return List.of();
            WaterLandingWindow waterWindow = new WaterLandingWindow(
                    damage.gravity(),
                    InteractionRange.blockReach(player),
                    player.getEyeHeight(),
                    Math.max(0.0, -player.getDeltaMovement().y));
            List<LandingPlan> usable = new ArrayList<>();
            for (LandingPlan plan : options.plans(level, to, protectedCell)) {
                if (!LandingGeometry.safe(level, level::isLoaded, plan,
                        options.width(), options.height(), noEntryCells)) {
                    continue;
                }
                if (!plan.survives(damage, to.getY() + drop, true)) continue;
                if (!plan.existing() && plan.aid() == LandingAid.WATER
                        && !waterWindow.permits(to.getY() + drop - plan.placementHeight(level))) {
                    continue;
                }
                usable.add(plan);
            }
            return usable;
        }
    }
}
