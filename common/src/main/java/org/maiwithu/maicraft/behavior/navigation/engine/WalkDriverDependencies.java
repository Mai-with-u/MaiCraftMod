// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation.engine;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;

import org.maiwithu.maicraft.behavior.interaction.Interactions;
import org.maiwithu.maicraft.behavior.inventory.ItemsToKeep;
import org.maiwithu.maicraft.behavior.inventory.hands.MovesToMainhand;
import org.maiwithu.maicraft.behavior.navigation.spi.ObstacleSource;
import org.maiwithu.maicraft.behavior.permission.Protection;
import org.maiwithu.maicraft.game.interaction.DigToolRule;

/**
 * 寻路驱动共用的外部依赖打包：交互、换手、工具挑选、保护查询、障碍来源等入口
 * 全部由构造函数显式注入，零全局静态依赖。保护区与障碍来源一律用提供器表达，
 * 服务端的固定实例与客户端的随世界读活都包在同一种形状里。
 *
 * @param interactions             右键交互动作入口（开门、向前垫块）
 * @param movesToMainhand          物品换到主手入口（准备垫料）
 * @param digTools                 挖掘挡路格的工具挑选规则
 * @param protection               保护区与结构保护查询提供器（可为 null，读作未配置）
 * @param protectedLandmarks       当前任务额外保护地标名集合提供器（可为 null，默认空集）
 * @param itemsToKeep              身上须保留不得拿去垫脚的物品规则提供器
 * @param obstacleSources          动态移动物理结构障碍来源提供器（可为 null，默认空列表）
 * @param painfulBlocks            吃过亏须绕开的方块集合提供器（可为 null，默认空集）
 * @param snapshotHorizontalRadius 快照水平采集半径（格）
 * @param snapshotVerticalDown     快照向下采集高度（格）
 * @param snapshotVerticalUp       快照向上采集高度（格）
 */
public record WalkDriverDependencies(
        Interactions interactions,
        MovesToMainhand movesToMainhand,
        DigToolRule digTools,
        Supplier<Protection> protection,
        Supplier<Set<String>> protectedLandmarks,
        Supplier<ItemsToKeep> itemsToKeep,
        Supplier<List<ObstacleSource>> obstacleSources,
        Supplier<Set<Block>> painfulBlocks,
        int snapshotHorizontalRadius,
        int snapshotVerticalDown,
        int snapshotVerticalUp) {

    public WalkDriverDependencies {
        Objects.requireNonNull(interactions, "interactions");
        Objects.requireNonNull(movesToMainhand, "movesToMainhand");
        Objects.requireNonNull(digTools, "digTools");
        Objects.requireNonNull(itemsToKeep, "itemsToKeep");
        protection = protection == null ? () -> null : protection;
        protectedLandmarks = protectedLandmarks == null ? Set::of : protectedLandmarks;
        obstacleSources = obstacleSources == null ? List::of : obstacleSources;
        painfulBlocks = painfulBlocks == null ? Set::of : painfulBlocks;
        snapshotHorizontalRadius = Math.max(4, Math.min(64, snapshotHorizontalRadius));
        snapshotVerticalDown = Math.max(4, Math.min(48, snapshotVerticalDown));
        snapshotVerticalUp = Math.max(4, Math.min(48, snapshotVerticalUp));
    }

    /** 使用服务端默认快照半径（水平 32、向下 20、向上 20）创建依赖打包；保护规则与障碍来源为固定实例。 */
    public static WalkDriverDependencies ofServerDefaults(
            Interactions interactions, MovesToMainhand movesToMainhand, DigToolRule digTools,
            Protection protection, Supplier<Set<String>> protectedLandmarks,
            Supplier<ItemsToKeep> itemsToKeep, List<ObstacleSource> obstacleSources,
            Supplier<Set<Block>> painfulBlocks) {
        List<ObstacleSource> fixedObstacles = obstacleSources == null ? List.of() : List.copyOf(obstacleSources);
        return new WalkDriverDependencies(interactions, movesToMainhand, digTools,
                protection == null ? () -> null : () -> protection,
                protectedLandmarks, itemsToKeep, () -> fixedObstacles, painfulBlocks,
                NavSnapshotCollector.DEFAULT_HORIZONTAL_RADIUS,
                NavSnapshotCollector.DEFAULT_VERTICAL_DOWN,
                NavSnapshotCollector.DEFAULT_VERTICAL_UP);
    }

    /** 使用客户端默认快照半径（水平 32、向下 32、向上 24，覆盖高空救援下落与飞升探测）创建依赖打包。 */
    public static WalkDriverDependencies ofClientDefaults(
            Interactions interactions, MovesToMainhand movesToMainhand, DigToolRule digTools,
            Supplier<Protection> protection, Supplier<Set<String>> protectedLandmarks,
            Supplier<ItemsToKeep> itemsToKeep, Supplier<List<ObstacleSource>> obstacleSources,
            Supplier<Set<Block>> painfulBlocks) {
        return new WalkDriverDependencies(interactions, movesToMainhand, digTools, protection,
                protectedLandmarks, itemsToKeep, obstacleSources, painfulBlocks,
                ClientWalkDriver.DEFAULT_HORIZONTAL_RADIUS,
                ClientWalkDriver.DEFAULT_VERTICAL_DOWN,
                ClientWalkDriver.DEFAULT_VERTICAL_UP);
    }

    /**
     * 构造基于双端公共 {@code Level} 的实时快照采集器，按本打包里的半径与保护、障碍、
     * 吃过亏方块配置采集；障碍来源由调用方传入，客户端驱动会在此前置硬碰撞实体障碍源。
     */
    NavWalkSeams.SnapshotCapturer liveCapturer(Supplier<List<ObstacleSource>> obstacleSources) {
        return (context, center, sacred, temporaryObstacles) -> {
            Player player = context.player();
            Level level = context.gameLevel();
            NavSnapshotCollector.CaptureRequest request = new NavSnapshotCollector.CaptureRequest(
                    level,
                    center,
                    snapshotHorizontalRadius,
                    snapshotVerticalDown,
                    snapshotVerticalUp,
                    sacred,
                    protection.get(),
                    protectedLandmarks.get(),
                    temporaryObstacles,
                    obstacleSources.get(),
                    player,
                    player == null ? null : player.getInventory(),
                    painfulBlocks.get(),
                    null);
            return NavSnapshotCollector.capture(request);
        };
    }
}
