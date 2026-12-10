/*
 * This file is part of Baritone.
 *
 * Baritone is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, version 3 only.
 *
 * Baritone is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with Baritone.  If not, see <https://www.gnu.org/licenses/>.
 */

package baritone.pathing.movement;
import org.maiwithu.maicraft.behavior.navigation.NavigationObstacles;

import baritone.Baritone;
import baritone.api.IBaritone;
import baritone.api.pathing.movement.ActionCosts;
import baritone.cache.WorldData;
import baritone.pathing.precompute.PrecomputedData;
import baritone.utils.BlockStateInterface;
import baritone.utils.ToolSet;
import baritone.utils.pathing.BetterWorldBorder;



import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.enchantment.*;
import net.minecraft.world.item.enchantment.effects.EnchantmentAttributeEffect;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import it.unimi.dsi.fastutil.longs.LongSets;
import net.minecraft.world.level.block.Blocks;
import org.maiwithu.maicraft.behavior.navigation.calc.NavGoal;

import static baritone.api.pathing.movement.ActionCosts.COST_INF;
import org.maiwithu.maicraft.game.player.FallDamage;
import org.maiwithu.maicraft.behavior.landing.WaterLandingWindow;
import org.maiwithu.maicraft.behavior.landing.LandingPlan;
import org.maiwithu.maicraft.behavior.landing.LandingOptions;
import org.maiwithu.maicraft.behavior.navigation.spi.FlyUpGear;
import org.maiwithu.maicraft.behavior.navigation.baritone.BaritoneInternals;
import org.maiwithu.maicraft.behavior.landing.LandingGeometry;
import org.maiwithu.maicraft.behavior.landing.BoatOptions;
import org.maiwithu.maicraft.behavior.landing.BoatPlan;
import org.maiwithu.maicraft.behavior.landing.LandingAid;
import org.maiwithu.maicraft.behavior.navigation.baritone.NavigationProtection;
import org.maiwithu.maicraft.behavior.navigation.baritone.WalkDropPolicy;
import org.maiwithu.maicraft.behavior.navigation.baritone.MaiCraftGoals;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.maiwithu.maicraft.behavior.navigation.baritone.ClearanceWhitelist;
import org.maiwithu.maicraft.behavior.navigation.HazardEscapePolicy;

/**
 * @author Brady
 * @since 8/7/2018
 */
public class CalculationContext {


    public final boolean safeForThreadedUse;
    public final IBaritone baritone;
    public final Level world;
    public final WorldData worldData;
    public final BlockStateInterface bsi;
    public final ToolSet toolSet;
    public final boolean hasThrowaway;
    public final boolean canSprint;
    protected final double placeBlockCost; // protected because you should call the function instead
    public final boolean allowBreak;
    public final List<Block> allowBreakAnyway;
    public final boolean allowParkour;
    public final boolean allowParkourPlace;
    public final boolean allowJumpAtBuildLimit;
    public final boolean allowParkourAscend;
    public final boolean assumeWalkOnWater;
    public boolean allowFallIntoLava;
    public final int frostWalker;
    public final boolean allowDiagonalDescend;
    public final boolean allowDiagonalAscend;
    public final boolean allowDownward;
    public int minFallHeight;
    public final FallDamage fallDamageBudget;
    /** 开算这一刻的最大生命：往下跳摔完要剩它的一半才照跳。 */
    private final float maxHealth;
    private final BlockPos fallOrigin;
    private final double fallOriginY;
    public final double waterWalkSpeed;
    public final double breakBlockAdditionalCost;
    public double backtrackCostFavoringCoefficient;
    public double jumpPenalty;
    public final double walkOnWaterOnePenalty;
    public final boolean allowWalkOnMagmaBlocks;
    public final BetterWorldBorder worldBorder;
    /** Frozen task safety policy; safe for the calculation worker. */
    public final NavigationProtection.Snapshot maicraftPolicy;
    /** 这次算路里查过的树干（键是树干顶）：同一棵树的原木挖不挖只数一次叶子。 */
    private final Map<BlockPos, Boolean> trunksChecked = new ConcurrentHashMap<>();
    /** 这次算路能用的落地办法：出发前取一份，搜索全程一致；会摔伤的一跳只有落点接得住人才收。 */
    public final LandingOptions landingOptions;
    /** 这一趟一次最多能飞上几格（穿着、气够的喷气背包）；不能飞为 0。算路开始时读一次，整趟按它算。 */
    public final int flyUpMaxBlocks;
    /** 往上飞一格大约几刻；不能飞时不用。 */
    public final double flyUpTicksPerBlock;
    /** 开算这一刻角色是否带有跳跃提升效果：无跳跃提升时 1 格正跳上耕地回落高度小于半格不会踩塌，有跳跃提升时仍禁落耕地。 */
    public final boolean hasJumpBoost;
    /** 用船接住的条件：身上带着哪种船、附近停着哪些空船、够得着的距离；不许用落地办法时为 null。 */
    private final BoatOptions boatOptions;
    /** 有计划地往下跳时，留不留得出倒水的那一刻。 */
    private final WaterLandingWindow waterLandingWindow;

    /**
     * 允许脚位进入的下界传送门内格键：只收导航目标本身要求站进的格子（exact 站位、走近类目标的中心格）。
     * 普通途经的门格不在此列——路线会把门内格当不可通行方块绕开，身体不会未经调用方意图就跨维度。
     */
    public final LongSet portalEntryCells;

    /**
     * 目的地自己脚下的地板（只有要恰好站进某一格的目标才有）；身上没有能垫回去的方块时这次算路不挖它，
     * 有能垫的、或目标没有要站进的格时为空。
     */
    private final BlockPos destinationFloor;

    /**
     * Fluid-placement settings are copied into the context for the same reason as the other
     * movement switches: a worker must see one coherent policy for its entire search. A
     * read-only terrain probe may deliberately enable these without mutating global settings.
     */
    private final boolean allowPlaceInFluidsSource;
    private final boolean allowPlaceInFluidsFlow;

    public final PrecomputedData precomputedData;
    public final CollisionGeometry collisionGeometry;

    /**
     * 起点在岩浆致死邻域内时的脱困放行策略；无危险邻域时为 INACTIVE，
     * 常规危险回避原样生效。检测在上下文构造时冻结一次，搜索全程一致。
     */
    public final HazardEscapePolicy hazardEscape;

    public CalculationContext(IBaritone baritone) {
        this(baritone, false);
    }

    public CalculationContext(IBaritone baritone, boolean forUseOnAnotherThread) {
        this(baritone, forUseOnAnotherThread, false, NavigationProtection.snapshot());
    }

    /**
     * Make a frozen, worker-safe context used only to answer "would terrain alteration make a
     * route possible?". This does not change {@link Baritone#settings()} and does not claim the
     * player currently owns throwaway blocks or a water bucket; those are requirements reported
     * by the resulting terrain plan, not actions performed by the probe.
     *
     * <p>The caller supplies the exact protected/body-cell snapshot paired with the failed
     * preserve search. Keeping it explicit prevents a later semantic task from silently changing
     * the question while this A* is running.</p>
     */
    public static CalculationContext forTerrainProbe(
            IBaritone baritone,
            NavigationProtection.Snapshot frozenPolicy) {
        return new CalculationContext(baritone, true, true,
                Objects.requireNonNull(frozenPolicy, "frozenPolicy"));
    }

    private CalculationContext(
            IBaritone baritone,
            boolean forUseOnAnotherThread,
            boolean forceTerrainMutation,
            NavigationProtection.Snapshot frozenPolicy) {
        // 矮平顶模组方块的日志去重跟着这名角色走：每次算路都新建缓存，同一种方块整局只记一次。
        this.precomputedData = new PrecomputedData(baritone instanceof Baritone owner
                ? owner.loggedHalfHighBlocks() : ConcurrentHashMap.newKeySet());
        this.safeForThreadedUse = forUseOnAnotherThread;
        this.baritone = baritone;
        LocalPlayer player = baritone.getPlayerContext().player();
        this.world = baritone.getPlayerContext().world();
        this.worldData = (WorldData) baritone.getPlayerContext().worldData();
        this.bsi = new BlockStateInterface(baritone.getPlayerContext(), forUseOnAnotherThread);
        this.hazardEscape = HazardEscapePolicy.detect(
                bsi.access, baritone.getPlayerContext().playerFeet().immutable(),
                pos -> bsi.worldContainsLoadedChunk(pos.getX(), pos.getZ()));
        this.collisionGeometry = new CollisionGeometry(bsi.access, forUseOnAnotherThread,
                player.position(), baritone.getPlayerContext().playerFeet(),
                // 会动的结构（联动登记的障碍来源）当障碍：后台算路冻结开算这一刻的那份，主线程每刻按当刻的问。
                () -> Baritone.obstaclesOf(baritone).capture(world, player).all(),
                player.getBbWidth(), player.getBbHeight());
        this.fallDamageBudget = FallDamage.capture(player);
        this.hasJumpBoost = player.hasEffect(MobEffects.JUMP);
        this.maxHealth = player.getMaxHealth();
        this.fallOrigin = baritone.getPlayerContext().playerFeet().immutable();
        this.fallOriginY = player.getY();
        this.toolSet = new ToolSet(player);
        this.hasThrowaway = forceTerrainMutation
                || (Baritone.settings().allowPlace.value
                && ((Baritone) baritone).getInventoryBehavior().hasGenericThrowaway());
        this.canSprint = Baritone.settings().allowSprint.value && player.getFoodData().getFoodLevel() > 6;
        this.placeBlockCost = Baritone.settings().blockPlacementPenalty.value;
        this.allowBreak = forceTerrainMutation || Baritone.settings().allowBreak.value;
        this.allowBreakAnyway = forceTerrainMutation
                ? List.of()
                : new ArrayList<>(Baritone.settings().allowBreakAnyway.value);
        this.allowParkour = Baritone.settings().allowParkour.value;
        this.allowParkourPlace = forceTerrainMutation
                || Baritone.settings().allowParkourPlace.value;
        this.allowJumpAtBuildLimit = Baritone.settings().allowJumpAtBuildLimit.value;
        this.allowParkourAscend = Baritone.settings().allowParkourAscend.value;
        this.assumeWalkOnWater = Baritone.settings().assumeWalkOnWater.value;
        this.allowFallIntoLava = false; // Super secret internal setting for ElytraBehavior
        // Vanilla applies Frost Walker from the feet slot. Keep the proven upstream movement
        // behaviour, but do not treat command-enchanted items in unrelated slots as active boots.
        int frostWalkerLevel = 0;
        ItemEnchantments bootEnchantments = baritone.getPlayerContext()
            .player()
            .getItemBySlot(EquipmentSlot.FEET)
            .getEnchantments();
        for (Holder<Enchantment> enchant : bootEnchantments.keySet()) {
            if (enchant.is(Enchantments.FROST_WALKER)) {
                frostWalkerLevel = bootEnchantments.getLevel(enchant);
            }
        }
        // A probe must account only for explicit break/place/bucket movements. Frost Walker would
        // otherwise create an implicit mutation that cannot be represented by its terrain bill.
        this.frostWalker = forceTerrainMutation
                ? 0
                : Baritone.settings().allowPlace.value ? frostWalkerLevel : 0;
        this.allowDiagonalDescend = Baritone.settings().allowDiagonalDescend.value;
        this.allowDiagonalAscend = Baritone.settings().allowDiagonalAscend.value;
        this.allowDownward = forceTerrainMutation || Baritone.settings().allowDownward.value;
        this.minFallHeight = 3; // Minimum fall height used by MovementFall
        // WATER_MOVEMENT_EFFICIENCY is the fraction of the gap from normal water speed to land
        // speed that an enchantment closes. No enchantment therefore starts at 0, not 1; using 1
        // made ordinary surface swimming look as cheap as walking and sent ground searches across
        // large bodies of water for no real travel-time benefit.
        float waterSpeedMultiplier = 0.0f;
        OUTER: for (EquipmentSlot slot : EquipmentSlot.values()) {
            ItemEnchantments itemEnchantments = baritone.getPlayerContext()
                .player()
                .getItemBySlot(slot)
                .getEnchantments();
            for (Holder<Enchantment> enchant : itemEnchantments.keySet()) {
                List<EnchantmentAttributeEffect> effects = enchant.value()
                    .getEffects(EnchantmentEffectComponents.ATTRIBUTES);
                for (EnchantmentAttributeEffect effect : effects) {
                    if (effect.attribute().is(Attributes.WATER_MOVEMENT_EFFICIENCY.unwrapKey().get())) {
                        waterSpeedMultiplier = Math.max(0.0f, Math.min(1.0f,
                                effect.amount().calculate(itemEnchantments.getLevel(enchant))));
                        break OUTER;
                    }
                }
            }
        }
        this.waterWalkSpeed = ActionCosts.WALK_ONE_IN_WATER_COST * (1 - waterSpeedMultiplier) + ActionCosts.WALK_ONE_BLOCK_COST * waterSpeedMultiplier;
        this.breakBlockAdditionalCost = Baritone.settings().blockBreakAdditionalPenalty.value;
        this.backtrackCostFavoringCoefficient = Baritone.settings().backtrackCostFavoringCoefficient.value;
        this.jumpPenalty = Baritone.settings().jumpPenalty.value;
        this.walkOnWaterOnePenalty = Baritone.settings().walkOnWaterOnePenalty.value;
        this.allowWalkOnMagmaBlocks = Baritone.settings().allowWalkOnMagmaBlocks.value;
        this.allowPlaceInFluidsSource = forceTerrainMutation
                || Baritone.settings().allowPlaceInFluidsSource.value;
        this.allowPlaceInFluidsFlow = forceTerrainMutation
                || Baritone.settings().allowPlaceInFluidsFlow.value;
        // why cache these things here, why not let the movements just get directly from settings?
        // because if some movements are calculated one way and others are calculated another way,
        // then you get a wildly inconsistent path that isn't optimal for either scenario.
        this.worldBorder = new BetterWorldBorder(world.getWorldBorder());
        this.maicraftPolicy = Objects.requireNonNull(frozenPolicy, "frozenPolicy");
        this.landingOptions = LandingOptions.capture(player,
                forceTerrainMutation || Baritone.settings().allowWaterBucketFall.value);
        this.boatOptions = landingOptions.allowed() ? BoatOptions.capture(player) : null;
        // 身上能直接飞上高处的装备：有就让"飞上去"和垫方块往上搭比开销，没有这一步就不存在。
        var flyUp = BaritoneInternals.flyUpReach();
        this.flyUpMaxBlocks = flyUp.map(FlyUpGear.Reach::maxBlocks).orElse(0);
        this.flyUpTicksPerBlock = flyUp.map(FlyUpGear.Reach::ticksPerBlock).orElse(0.0);
        this.waterLandingWindow = new WaterLandingWindow(fallDamageBudget.gravity(), player.blockInteractionRange(),
                player.getEyeHeight(), Math.max(0, -player.getDeltaMovement().y));
        NavGoal navGoal = MaiCraftGoals.unwrap(baritone.getPathingBehavior().getGoal());
        this.portalEntryCells = portalEntryCells(navGoal);
        // 挖穿了目的地的地板就站不进去：身上没有能垫回去的方块时这次算路把它当成挖不得的格，
        // 引擎直接去找从隔壁格钻上来之类的进法，而不是算出一条踩着已挖掉的地板进去的路再整条否掉。
        this.destinationFloor = hasThrowaway ? null : destinationFloor(navGoal);
    }

    public final IBaritone getBaritone() {
        return baritone;
    }

    public boolean canLandWithoutDamage(int x, int y, int z, int effectiveStartHeight,
                                       int destX, int supportY, int destZ, BlockState support) {
        return fallDamageBudget.damage(fallDistance(x, y, z, effectiveStartHeight, destX, supportY, destZ),
                FallDamage.Landing.of(support), initialFall(x, y, z, effectiveStartHeight)) == 0;
    }

    /**
     * 会摔伤的一跳折成的代价：摔完还剩一半以上的血就照跳，扣的血按每点约四格路加进去；剩不到一半为 COST_INF，
     * 交给落地办法或绕路。按开算这一刻的身体算，出发前还会按当刻再算一次。
     */
    public double fallInjuryCost(int x, int y, int z, int effectiveStartHeight,
                                 int destX, int supportY, int destZ, BlockState support) {
        return WalkDropPolicy.injuryCost(fallDamageBudget, maxHealth,
                fallDistance(x, y, z, effectiveStartHeight, destX, supportY, destZ),
                FallDamage.Landing.of(support), initialFall(x, y, z, effectiveStartHeight));
    }

    /** Survival estimate; route admission separately requires protecting any predicted injury. */
    public boolean canSurviveFall(int x, int y, int z, int effectiveStartHeight,
                                 int destX, int supportY, int destZ, BlockState support) {
        return fallDamageBudget.survives(fallDistance(x, y, z, effectiveStartHeight, destX, supportY, destZ),
                FallDamage.Landing.of(support), initialFall(x, y, z, effectiveStartHeight));
    }

    private double fallDistance(int x, int y, int z, int effectiveStartHeight, int destX, int supportY, int destZ) {
        if (!bsi.worldContainsLoadedChunk(destX, destZ)) return Double.NaN;
        double supportHeight = CollisionGeometry.supportHeight(bsi.access, new BlockPos(destX, supportY, destZ));
        if (!Double.isFinite(supportHeight) || supportHeight <= 0) return Double.NaN;
        double distance = effectiveStartHeight - supportY - Math.min(1, supportHeight);
        if (initialFall(x, y, z, effectiveStartHeight)) distance += Math.max(0, fallOriginY - y);
        return Math.max(0, distance);
    }

    private boolean initialFall(int x, int y, int z, int effectiveStartHeight) {
        return effectiveStartHeight == y && fallOrigin.getX() == x && fallOrigin.getY() == y && fallOrigin.getZ() == z;
    }

    /** Include a fall already in progress when deciding whether a ladder can actually catch it. */
    public double initialFallDistance(int x, int y, int z) {
        return fallOrigin.getX() == x && fallOrigin.getY() == y && fallOrigin.getZ() == z
                ? fallDamageBudget.accumulatedFallDistance() + Math.max(0, fallOriginY - y) : 0;
    }

    public BlockState get(int x, int y, int z) {
        return bsi.get0(x, y, z); // laughs maniacally
    }

    /** 脱困放行的身体基准格(上下文构造时的脚位)。 */
    public BlockPos escapeBodyOrigin() {
        return fallOrigin.immutable();
    }

    public boolean isLoaded(int x, int z) {
        return bsi.isLoaded(x, z);
    }

    public BlockState get(BlockPos pos) {
        return get(pos.getX(), pos.getY(), pos.getZ());
    }

    public Block getBlock(int x, int y, int z) {
        return get(x, y, z).getBlock();
    }

    public double costOfPlacingAt(int x, int y, int z, BlockState current) {
        // 搭路也不能借覆盖软方块绕过清障名单；只有空气或允许清除的地形可成为落块位置。
        if (!ClearanceWhitelist.allows(current)) return COST_INF;
        if (!hasThrowaway) { // only true if allowPlace is true, see constructor
            return COST_INF;
        }
        if (isPossiblyProtected(x, y, z, current)) {
            return COST_INF;
        }
        if (!worldBorder.canPlaceAt(x, z)) {
            return COST_INF;
        }
        if (!allowPlaceInFluidsSource && current.getFluidState().isSource()) {
            return COST_INF;
        }
        if (!allowPlaceInFluidsFlow && !current.getFluidState().isEmpty() && !current.getFluidState().isSource()) {
            return COST_INF;
        }
        return placeBlockCost;
    }

    public double breakCostMultiplierAt(int x, int y, int z, BlockState current) {
        if (destinationFloor != null && destinationFloor.getX() == x && destinationFloor.getY() == y
                && destinationFloor.getZ() == z) {
            return COST_INF;
        }
        // 被封死在小坑里、这一趟放开了普通方块：能挖，但按很高的倍数算，路线先走空当与天然方块，只挖绕不开的那几格。
        if (allowBreak && NavigationProtection.escapeBreakable(maicraftPolicy, x, y, z, current)) {
            return NavigationProtection.ESCAPE_BREAK_MULTIPLIER;
        }
        // 被困在自己家里、选中要水平拆开出去的那一两格墙：不管是不是天然地形、是谁放的都许挖，家里别的格都在保护格里。
        if (allowBreak && maicraftPolicy.breakable(x, y, z)) {
            return NavigationProtection.ESCAPE_BREAK_MULTIPLIER;
        }
        // 名单外障碍不作为可挖路线候选，让搜索直接选择绕行；地形许可和例外名单不能越过这道限制。
        // 原木要长在天然树上、树叶要自然长的才算地形：房子的原木地板、屋顶不挖，从门走。
        if (!ClearanceWhitelist.allowsAt(current, new BlockPos(x, y, z), bsi.access,
                pos -> bsi.worldContainsLoadedChunk(pos.getX(), pos.getZ()), trunksChecked)) {
            return COST_INF;
        }
        if (!allowBreak && !allowBreakAnyway.contains(current.getBlock())) {
            return COST_INF;
        }
        if (isPossiblyProtected(x, y, z, current)) {
            return COST_INF;
        }
        return 1;
    }

    /**
     * 落在 feet、要掉 drop 格时能用的落地办法：放好后身体放得下、干草减完伤还活着、
     * 新放的水留得出倒水的那一刻。没有就是这一跳会摔伤又没东西接，不走。
     */
    public List<LandingPlan> landingPlans(BlockPos feet, int drop) {
        if (!landingOptions.allowed()) return List.of();
        Predicate<BlockPos> loaded = pos -> bsi.worldContainsLoadedChunk(pos.getX(), pos.getZ());
        List<LandingPlan> usable = new ArrayList<>();
        for (LandingPlan plan : landingOptions.plans(bsi.access, feet,
                pos -> isPossiblyProtected(pos.getX(), pos.getY(), pos.getZ()))) {
            if (!LandingGeometry.safe(bsi.access, loaded, plan, landingOptions.width(), landingOptions.height(),
                    maicraftPolicy.noEntryCells())) continue;
            if (!plan.survives(fallDamageBudget, feet.getY() + drop, true)) continue;
            if (!plan.existing() && plan.aid() == LandingAid.WATER
                    && !waterLandingWindow.permits(feet.getY() + drop - plan.placementHeight(bsi.access))) continue;
            usable.add(plan);
        }
        return usable;
    }

    /**
     * 放东西都接不住时用船：站在出发点就够得着落点的，放好船直接坐进去；否则边掉边放、边掉边坐，
     * 要留得出放船、上船、等确认的那几刻。都不行为 null。
     */
    public BoatPlan landingBoat(BlockPos source, BlockPos feet, int drop) {
        if (boatOptions == null || isPossiblyProtected(feet.getX(), feet.getY(), feet.getZ())) return null;
        Predicate<BlockPos> loaded = pos -> bsi.worldContainsLoadedChunk(pos.getX(), pos.getZ());
        BoatPlan fromEdge = boatOptions.fromEdge(bsi.access, source, feet, loaded);
        if (fromEdge != null) return fromEdge;
        BoatPlan midair = boatOptions.midair(bsi.access, feet, loaded);
        return midair != null && boatOptions.airborneWindow(drop, fallDamageBudget.gravity(), 0) ? midair : null;
    }

    public double placeBucketCost() {
        return placeBlockCost; // shrug
    }

    public boolean isPossiblyProtected(int x, int y, int z) {
        return isPossiblyProtected(x, y, z, get(x, y, z));
    }

    /**
     * 这一趟的保护格之外，还要过这个世界的保护判断：别人放的方块、记住的区域、归属拿不准的格子、像玩家放的门都不挖不垫。
     * 方块用搜索自己读到的那份（current）：算路在后台线程上，世界的保护判断不能回头去读当刻现场。
     */
    public boolean isPossiblyProtected(int x, int y, int z, BlockState current) {
        return maicraftPolicy.protects(x, y, z) || NavigationProtection.worldProtects(x, y, z, current);
    }

    /** A semantic parent may forbid occupying exact body cells without changing block costs. */
    public boolean isBodyCellForbidden(int x, int y, int z) {
        return maicraftPolicy.forbidsEntry(x, y, z);
    }

    /** Height-only policies also need the movement-lattice check even without explicit body cells. */
    public boolean hasForbiddenBodyCells() {
        return maicraftPolicy.minimumFeetY() != Integer.MIN_VALUE
                || !maicraftPolicy.noEntryCells().isEmpty();
    }

    /**
     * 下界传送门内格是否放行：默认拒绝（误入即被原版机制传去另一维度），
     * 只有这一格本身是导航目标要求站进的格子，或其净空验证所需的上方格（脚位放行格的上一、上两格）
     * 时才放行——受控跨维度流程把门格作为最终走近点、exact travel 直接进格，都走这条放行。
     */
    public boolean mayEnterPortalCell(BlockPos pos) {
        return mayEnterPortalCell(portalEntryCells, pos);
    }

    /** {@link #mayEnterPortalCell(BlockPos)} 的纯判断核心：给一份放行名单回答一格能不能进，离线可测。 */
    public static boolean mayEnterPortalCell(LongSet passCells, BlockPos pos) {
        return passCells.contains(pos.asLong())
                || passCells.contains(pos.below().asLong())
                || passCells.contains(pos.below().below().asLong());
    }

    /** 要恰好站进的那一格正下方（目的地自己的地板）；目标没有要站进的格时为空。 */
    static BlockPos destinationFloor(NavGoal goal) {
        return goal == null ? null : goal.standingCell().map(BlockPos::below).orElse(null);
    }

    static LongSet portalEntryCells(NavGoal goal) {
        if (goal == null) return LongSets.emptySet();
        LongOpenHashSet cells = new LongOpenHashSet();
        collectPortalEntryCells(goal, cells);
        return LongSets.unmodifiable(cells);
    }

    static void collectPortalEntryCells(NavGoal goal, LongOpenHashSet cells) {
        if (goal instanceof NavGoal.Exact exact) {
            cells.add(exact.goal.asLong());
        } else if (goal instanceof NavGoal.NearGround near) {
            cells.add(near.goal.asLong());
        } else if (goal instanceof NavGoal.Composite composite) {
            for (NavGoal member : composite.members) {
                collectPortalEntryCells(member, cells);
            }
        }
        // 其他目标形态（柱列、高度层、避险、逃离）没有"必须站进的具体一格"，门内格一律不放行。
    }
}
