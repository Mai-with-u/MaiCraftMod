// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation.engine;

import java.util.Objects;

import net.minecraft.core.BlockPos;
import org.maiwithu.maicraft.behavior.navigation.TerrainPermit;
import org.maiwithu.maicraft.behavior.navigation.goal.GoalCompiler;
import org.maiwithu.maicraft.game.player.FallDamage;

/**
 * 单次寻路算路请求参数：打包编译好的目标（含神圣保护格）、起点、地形许可、是否有可用垫块、
 * 摔落伤害模型、水下氧气预算、垂直飞升与落地救援能力以及搜索节点与时间上限。
 *
 * @param target            编译后的导航目标与途中不得破坏或掩埋的神圣格
 * @param start             角色当前脚位格
 * @param permit            本次走动的地形许可（改方块档位、落地办法与跑酷开关）
 * @param hasScaffoldBlocks 角色当前是否携带可用于垫高或过沟的临时垫块
 * @param fallDamage        角色当前摔落伤害估算模型
 * @param maxHealth         角色最大生命值，用于判断有伤下落是否仍保留至少一半血量
 * @param currentAir        角色当前剩余氧气值（原版满氧为 300）
 * @param airPerTick        每刻水下耗气速率估计（来自 {@code SwimAirBudget}）
 * @param maxExpandedNodes  最大展开节点数上限，防止极端地形死循环
 * @param timeBudgetMillis  最大算路时间预算（毫秒），防止后台线程长时间占用
 * @param heuristicWeight   加权 A* 启发权重（1.0 为严格最优，默认 1.5 兼顾长途速度与路径质量）
 * @param flyUp             联动喷气背包垂直飞升能力（默认不可用）
 * @param landing           高空空中刹车与落地救援道具能力（默认不可用）
 */
public record NavPlanRequest(
        GoalCompiler.Compiled target,
        BlockPos start,
        TerrainPermit permit,
        boolean hasScaffoldBlocks,
        FallDamage fallDamage,
        float maxHealth,
        int currentAir,
        double airPerTick,
        int maxExpandedNodes,
        long timeBudgetMillis,
        double heuristicWeight,
        FlyUpCapability flyUp,
        LandingCapability landing) {

    /**
     * 垂直飞升能力快照：描述角色当前装备（如充气喷气背包）一次最多可飞升的格数及每格飞行耗时（刻）。
     *
     * @param maxBlocks     单次垂直飞升最大格数（小于 2 格时视为不可用）
     * @param ticksPerBlock 每上升一格估算消耗的游戏刻数
     */
    public record FlyUpCapability(int maxBlocks, double ticksPerBlock) {
        /** 无可用飞升装备。 */
        public static final FlyUpCapability NONE = new FlyUpCapability(0, 0.0);

        public FlyUpCapability {
            maxBlocks = Math.max(0, maxBlocks);
            if (!Double.isFinite(ticksPerBlock) || ticksPerBlock < 0.0) {
                throw new IllegalArgumentException("每格飞升耗时不能为负或非有限数：" + ticksPerBlock);
            }
        }

        /** 至少能向上飞两格且飞行速度有效时才展开飞升原语（一格高差直接走上去即可）。 */
        public boolean available() {
            return maxBlocks >= 2 && ticksPerBlock > 0.0;
        }
    }

    /**
     * 高空落地能力快照：记录角色是否具备无需放方块的空中刹车（如充气喷气背包），
     * 以及背包是否携带水桶、缓冲块或船等落地救援道具和当前维度水分蒸发规则。
     *
     * @param hasFallBrake    是否穿戴可自动空中刹车的装备（不受落地改方块许可限制）
     * @param hasWaterAid     是否携带可用水桶
     * @param hasBlockAid     是否携带缓冲落地垫块（如干草块、黏液块、蛛网等）
     * @param hasBoatAid      是否携带可用船
     * @param waterEvaporates 当前维度放水是否立即蒸发（如下界）
     */
    public record LandingCapability(
            boolean hasFallBrake,
            boolean hasWaterAid,
            boolean hasBlockAid,
            boolean hasBoatAid,
            boolean waterEvaporates) {
        /** 无任何空中刹车与落地救援手段。 */
        public static final LandingCapability NONE = new LandingCapability(false, false, false, false, false);

        /** 是否可以在当前维度使用水桶落地救援（蒸发维度自动禁用水桶）。 */
        public boolean canUseWater() {
            return hasWaterAid && !waterEvaporates;
        }

        /** 是否持有至少一种当前维度有效的放置类落地救援道具。 */
        public boolean hasAnyAid() {
            return canUseWater() || hasBlockAid || hasBoatAid;
        }

        /** 结合本次地形许可判断是否允许展开高空救援下落：空中刹车不改地形始终可用，其余道具需许可放行。 */
        public boolean available(boolean permitLandingAids) {
            return hasFallBrake || (permitLandingAids && hasAnyAid());
        }
    }

    /** 常规满血无附魔玩家的默认摔落参数，供离线单测与默认算路使用。 */
    public static final FallDamage DEFAULT_FALL_DAMAGE =
            new FallDamage(20.0f, 0.0f, 3.0f, 1.0, 0.0f, 0, 0, 0, 0.08, 0.0f, false);
    public static final float DEFAULT_MAX_HEALTH = 20.0f;
    public static final int DEFAULT_FULL_AIR = 300;
    public static final int DEFAULT_MAX_EXPANDED_NODES = 12_000;
    public static final long DEFAULT_TIME_BUDGET_MILLIS = 500L;
    public static final double DEFAULT_HEURISTIC_WEIGHT = 1.5;

    public NavPlanRequest {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(start, "start");
        Objects.requireNonNull(permit, "permit");
        Objects.requireNonNull(fallDamage, "fallDamage");
        start = start.immutable();
        flyUp = flyUp == null ? FlyUpCapability.NONE : flyUp;
        landing = landing == null ? LandingCapability.NONE : landing;
        if (!Float.isFinite(maxHealth) || maxHealth <= 0.0f) {
            throw new IllegalArgumentException("最大生命值必须为正数：" + maxHealth);
        }
        if (!Double.isFinite(airPerTick) || airPerTick <= 0.0) {
            throw new IllegalArgumentException("耗气速率必须为正数：" + airPerTick);
        }
        if (maxExpandedNodes <= 0) {
            throw new IllegalArgumentException("节点展开上限必须为正数：" + maxExpandedNodes);
        }
        if (timeBudgetMillis <= 0L) {
            throw new IllegalArgumentException("时间预算必须为正数：" + timeBudgetMillis);
        }
        if (!Double.isFinite(heuristicWeight) || heuristicWeight < 1.0) {
            throw new IllegalArgumentException("启发权重不能小于 1.0：" + heuristicWeight);
        }
    }

    /** 使用常规满血满氧与默认预算创建算路请求（飞升与落地救援默认关闭）。 */
    public static NavPlanRequest of(GoalCompiler.Compiled target, BlockPos start, TerrainPermit permit) {
        return new NavPlanRequest(target, start, permit, false, DEFAULT_FALL_DAMAGE, DEFAULT_MAX_HEALTH,
                DEFAULT_FULL_AIR, 1.0, DEFAULT_MAX_EXPANDED_NODES, DEFAULT_TIME_BUDGET_MILLIS,
                DEFAULT_HEURISTIC_WEIGHT, FlyUpCapability.NONE, LandingCapability.NONE);
    }

    public NavPlanRequest withScaffoldBlocks(boolean available) {
        return new NavPlanRequest(target, start, permit, available, fallDamage, maxHealth,
                currentAir, airPerTick, maxExpandedNodes, timeBudgetMillis, heuristicWeight, flyUp, landing);
    }

    public NavPlanRequest withFallDamage(FallDamage nextFallDamage, float nextMaxHealth) {
        return new NavPlanRequest(target, start, permit, hasScaffoldBlocks, nextFallDamage, nextMaxHealth,
                currentAir, airPerTick, maxExpandedNodes, timeBudgetMillis, heuristicWeight, flyUp, landing);
    }

    public NavPlanRequest withAirBudget(int nextCurrentAir, double nextAirPerTick) {
        return new NavPlanRequest(target, start, permit, hasScaffoldBlocks, fallDamage, maxHealth,
                nextCurrentAir, nextAirPerTick, maxExpandedNodes, timeBudgetMillis, heuristicWeight, flyUp, landing);
    }

    public NavPlanRequest withLimits(int nextMaxNodes, long nextTimeBudgetMillis) {
        return new NavPlanRequest(target, start, permit, hasScaffoldBlocks, fallDamage, maxHealth,
                currentAir, airPerTick, nextMaxNodes, nextTimeBudgetMillis, heuristicWeight, flyUp, landing);
    }

    public NavPlanRequest withHeuristicWeight(double weight) {
        return new NavPlanRequest(target, start, permit, hasScaffoldBlocks, fallDamage, maxHealth,
                currentAir, airPerTick, maxExpandedNodes, timeBudgetMillis, weight, flyUp, landing);
    }

    /** 配置垂直飞升能力（如穿戴充气喷气背包）。 */
    public NavPlanRequest withFlyUp(FlyUpCapability nextFlyUp) {
        return new NavPlanRequest(target, start, permit, hasScaffoldBlocks, fallDamage, maxHealth,
                currentAir, airPerTick, maxExpandedNodes, timeBudgetMillis, heuristicWeight, nextFlyUp, landing);
    }

    /** 配置高空空中刹车与落地救援道具能力。 */
    public NavPlanRequest withLanding(LandingCapability nextLanding) {
        return new NavPlanRequest(target, start, permit, hasScaffoldBlocks, fallDamage, maxHealth,
                currentAir, airPerTick, maxExpandedNodes, timeBudgetMillis, heuristicWeight, flyUp, nextLanding);
    }
}
