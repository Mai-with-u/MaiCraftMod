// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation.spi;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Leashable;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;

/**
 * 可挤过的障碍（被动动物）分类：羊、牛、猪、鸡这类原版 {@link Animal} 动物不算实心障碍，
 * 原版碰撞允许玩家用身体把动物顶开，真人也会直接从羊群里挤过去。
 * 按实体类型认（是不是动物），不写实体 ID 名单，联动模组的动物只要继承原版动物类型自动适用。
 * 敌对生物、其他玩家、船、矿车这类不在此列，各自维持原有处理；角色自己拴绳牵着的动物归拴绳牵行控速配速，
 * 不参与"先等再顶开"。分类是纯判断，等待、快照与失败说明各消费方共用这一份。
 */
public final class NavSqueezableObstacles {

    /** 单刻位移小于该阈值视为站着没动（与硬碰撞实体来源的静止口径一致）。 */
    private static final double STILL_PER_TICK = 1.0e-3;

    private NavSqueezableObstacles() {}

    /** 判断实体是不是可挤过的障碍（被动动物）：排除角色自身、旁观态与已移除的实体。 */
    public static boolean isSqueezable(Entity entity, Entity viewer) {
        if (entity == null || entity == viewer || entity.isRemoved() || entity.isSpectator()) {
            return false;
        }
        return entity instanceof Animal;
    }

    /** 判断是不是角色自己拴绳牵着的动物：等待与顶开都不适用，跟不跟得上由拴绳牵行控速说了算。 */
    public static boolean isOwnLeashedCompanion(Entity entity, Entity viewer) {
        if (!(entity instanceof Leashable leashable) || viewer == null) {
            return false;
        }
        return leashable.isLeashed() && leashable.getLeashHolder() == viewer;
    }

    /** 这只动物这一刻是不是站着没动：会自己走开的才值得原地等它，边走边赶的不等。 */
    public static boolean isStill(Entity entity) {
        double dx = entity.getX() - entity.xo;
        double dy = entity.getY() - entity.yo;
        double dz = entity.getZ() - entity.zo;
        return dx * dx + dy * dy + dz * dz <= STILL_PER_TICK * STILL_PER_TICK;
    }

    /**
     * 这只动物是不是正静止占着要去的格：等待协调用它决定停步让动物先走开，
     * 还是自己顶开继续走。角色自己牵着的随行动物不在此列。
     */
    public static boolean waitsOnCell(Entity entity, Entity viewer, BlockPos cell) {
        return isSqueezable(entity, viewer) && !isOwnLeashedCompanion(entity, viewer)
                && isStill(entity) && entity.getBoundingBox().intersects(cellProbe(cell));
    }

    /** 数一数这一格上站着几只被动动物：走不通收场时说明"被动物挡住"带大概几只用。 */
    public static int countBlocking(Level level, Entity viewer, BlockPos cell) {
        if (level == null || viewer == null || cell == null) {
            return 0;
        }
        return animalsOn(level, viewer, cell).size();
    }

    /**
     * 走不通的收场说明：停滞链记下的挡路格上站着被动动物时，说明改口"被动物挡住"带大概几只
     * （顶不开也绕不开的羊群围困）；其余维持各收场场景自己的原文。
     * 几只数的是全部挡路格上动物的并集（按实体身份去重）：被一群羊围住时给整群规模，不只数最后一格。
     */
    public static String blockedMessage(List<BlockPos> stalledCells, Entity viewer, Level level, String fallback) {
        if (stalledCells == null || stalledCells.isEmpty() || viewer == null || level == null) {
            return fallback;
        }
        // 一只羊的碰撞盒常跨两格，按实体合并各格清单，跨格的羊只数一次。
        Set<Entity> animals = new LinkedHashSet<>();
        for (BlockPos cell : stalledCells) {
            animals.addAll(animalsOn(level, viewer, cell));
        }
        return animals.isEmpty() ? fallback
                : "被动物挡住（约 " + animals.size() + " 只）：挤不开也绕不开，从这里走不过去";
    }

    /** 这一格探盒范围内的被动动物清单：占格判断与失败说明计数共用同一个几何与谓词。 */
    private static List<Entity> animalsOn(Level level, Entity viewer, BlockPos cell) {
        AABB probe = cellProbe(cell);
        return level.getEntities(viewer, probe,
                candidate -> isSqueezable(candidate, viewer) && candidate.getBoundingBox().intersects(probe));
    }

    /** 一格的实体占位检查盒：水平向格心内收、直立 1.8 格，与移动结构挡路的占位几何同宽同高。 */
    public static AABB cellProbe(BlockPos cell) {
        return new AABB(cell.getX() + 0.2, cell.getY(), cell.getZ() + 0.2,
                cell.getX() + 0.8, cell.getY() + 1.8, cell.getZ() + 0.8);
    }
}
