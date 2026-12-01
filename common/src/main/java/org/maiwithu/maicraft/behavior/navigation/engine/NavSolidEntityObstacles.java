// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation.engine;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import org.maiwithu.maicraft.behavior.navigation.spi.MovingStructure;
import org.maiwithu.maicraft.behavior.navigation.spi.ObstacleSink;
import org.maiwithu.maicraft.behavior.navigation.spi.ObstacleSource;

/**
 * 纯 {@code Level} 硬碰撞实体障碍来源：把船、运输船、潜影贝等会阻挡玩家身体的硬碰撞实体
 * 转为寻路快照与动态等待可统一消费的障碍结构，排除角色自身与当前所乘同一载具链。
 */
final class NavSolidEntityObstacles implements ObstacleSource {

    /** 每刻位移小于该阈值视为静止停稳。 */
    private static final double STILL_THRESHOLD = 1.0e-3;
    /** 单刻平移速度上限，避免实体同步瞬移把预测前导盒拉得过长。 */
    private static final double MAX_SLIDE_PER_TICK = 4.0;

    static final NavSolidEntityObstacles INSTANCE = new NavSolidEntityObstacles();

    private NavSolidEntityObstacles() {}

    /** 在外部障碍来源前自动叠加硬碰撞实体障碍源，保证不依赖任何联动也能避让船与潜影贝。 */
    static List<ObstacleSource> prependTo(List<ObstacleSource> extraSources) {
        if (extraSources == null || extraSources.isEmpty()) {
            return List.of(INSTANCE);
        }
        List<ObstacleSource> combined = new ArrayList<>(1 + extraSources.size());
        combined.add(INSTANCE);
        for (ObstacleSource source : extraSources) {
            if (source != null) {
                combined.add(source);
            }
        }
        return List.copyOf(combined);
    }

    @Override
    public void obstacles(Level level, Player viewer, AABB region, ObstacleSink sink) {
        if (level == null || region == null || sink == null) {
            return;
        }
        // 仅挑选具备硬碰撞箱且非角色自身、非同载具链的实体作为寻路障碍。
        for (Entity entity : level.getEntities(viewer, region, candidate -> isSolidObstacle(candidate, viewer))) {
            sink.add(toStructure(entity));
        }
    }

    /** 判断实体是否对当前步行角色构成硬碰撞阻挡：排除角色自身、旁观态与当前所乘载具链。 */
    static boolean isSolidObstacle(Entity entity, Entity viewer) {
        if (entity == null || entity == viewer || entity.isRemoved() || entity.isSpectator()) {
            return false;
        }
        if (!entity.canBeCollidedWith()) {
            return false;
        }
        if (viewer != null && (entity == viewer.getVehicle() || viewer.isPassengerOfSameVehicle(entity))) {
            return false;
        }
        AABB box = entity.getBoundingBox();
        return box.getXsize() > 0.0 && box.getYsize() > 0.0 && box.getZsize() > 0.0;
    }

    /** 将硬碰撞实体封装为寻路障碍结构：移动中实体按单刻位移附带平移预测。 */
    static MovingStructure toStructure(Entity entity) {
        AABB box = entity.getBoundingBox();
        Vec3 step = new Vec3(entity.getX() - entity.xo, entity.getY() - entity.yo, entity.getZ() - entity.zo);
        double speedSqr = step.lengthSqr();
        MovingStructure.Motion motion = speedSqr > STILL_THRESHOLD * STILL_THRESHOLD
                && speedSqr <= MAX_SLIDE_PER_TICK * MAX_SLIDE_PER_TICK
                ? new MovingStructure.Motion.Sliding(step)
                : new MovingStructure.Motion.Still();
        return new MovingStructure("entity:" + entity.getStringUUID(), List.of(box), box, true, motion, null, false);
    }
}
