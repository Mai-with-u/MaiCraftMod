// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.photograph;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import net.minecraft.core.BlockPos;

/**
 * 拍照能力解析出来的拍摄主体：世界里的外框、展示名称，以及在需要连同界面拍摄时要点开的容器位置或实体编号。
 *
 * @param label        给结果和日志看的主体名字（如 b5、房子名或玩家名）
 * @param bounds       主体在世界坐标系里的外框，用于瞄准中心、估算后退构图距离与评估入画程度
 * @param menuBlock    主体是方块容器时的方块格；不是方块时为 null
 * @param menuEntityId 主体是实体时的游戏实体编号；不是实体时为 null
 * @param entity       主体是实体（不按建筑规则算退步装全）
 * @param structure    主体是建筑档案或物理结构（自动构图时默认尝试退到能拍全的距离）
 */
public record PhotoTarget(
        String label,
        Bounds bounds,
        BlockPos menuBlock,
        Integer menuEntityId,
        boolean entity,
        boolean structure) {

    public PhotoTarget {
        Objects.requireNonNull(label, "label");
        Objects.requireNonNull(bounds, "bounds");
        menuBlock = menuBlock == null ? null : menuBlock.immutable();
    }

    /** 拍摄主体在世界里的三维外框（格）。 */
    public record Bounds(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        public double centerX() {
            return (minX + maxX) * 0.5;
        }

        public double centerY() {
            return (minY + maxY) * 0.5;
        }

        public double centerZ() {
            return (minZ + maxZ) * 0.5;
        }

        /** 水平对角线的一半，用于估算从任意水平方位看都能把主体装进画面的距离。 */
        public double halfWidth() {
            double dx = maxX - minX;
            double dz = maxZ - minZ;
            return Math.sqrt(dx * dx + dz * dz) * 0.5;
        }

        /** 竖直高度的一半。 */
        public double halfHeight() {
            return (maxY - minY) * 0.5;
        }

        /** 外框八个顶点坐标（每项为 {x, y, z}），用于投影检验入画情况。 */
        public List<double[]> corners() {
            List<double[]> points = new ArrayList<>(8);
            for (double x : new double[] {minX, maxX}) {
                for (double y : new double[] {minY, maxY}) {
                    for (double z : new double[] {minZ, maxZ}) {
                        points.add(new double[] {x, y, z});
                    }
                }
            }
            return points;
        }
    }

    /** 单格方块目标（如箱子、机器或告示牌），允许配合 with_menu=true 先打开界面再拍。 */
    public static PhotoTarget ofBlock(String label, BlockPos cell) {
        Objects.requireNonNull(cell, "cell");
        Bounds box = new Bounds(cell.getX(), cell.getY(), cell.getZ(),
                cell.getX() + 1.0, cell.getY() + 1.0, cell.getZ() + 1.0);
        return new PhotoTarget(label, box, cell, null, false, false);
    }

    /** 建筑档案、地形区域或物理结构等成片目标。 */
    public static PhotoTarget ofBox(String label, Bounds bounds, boolean structure) {
        return new PhotoTarget(label, bounds, null, null, false, structure);
    }

    /** 玩家、生物或载具实体目标。 */
    public static PhotoTarget ofEntity(String label, int entityId, Bounds bounds) {
        return new PhotoTarget(label, bounds, null, entityId, true, false);
    }
}
