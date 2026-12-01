// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation.engine;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.maiwithu.maicraft.behavior.navigation.spi.MovingStructure;
import org.maiwithu.maicraft.behavior.navigation.spi.ObstacleSource;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.player.PlayerInput;

/**
 * 移动物理结构通行等待协调件：当路线前方被正在运动的物理结构（如列车、平移装置或旋转机械）阻挡时，
 * 原地停步等待其驶离，最多等待五秒；若超时仍未让开则停止等待并标记需要重算绕行。
 *
 * <p>每十刻检查一次前方最多十六格路点，脚下当前格已被结构扫到时绝不原地等待而应立刻走开；
 * 静止结构交给算路快照绕行，角色正站在或坐在的结构不当作障碍。
 */
final class NavMovingObstacleWait {

    private static final Logger LOG = LoggerFactory.getLogger(NavMovingObstacleWait.class);

    /** 每隔多少刻重新检查一次前方动态结构。 */
    static final int CHECK_EVERY_TICKS = 10;
    /** 沿路线最多向前看多少曼哈顿格。 */
    static final int AHEAD_BLOCKS = 16;
    /** 原地等待的上限时长（刻，对应五秒）。 */
    static final int MAX_WAIT_TICKS = 100;
    /** 平移结构向前附加的预测前导刻数，防止高速列车或移动装置迎面撞上。 */
    static final int SLIDING_LEAD_TICKS = 2;
    /** 单个结构逐格碰撞盒过多时回退为整体包围盒的上限。 */
    static final int MAX_BOXES_PER_STRUCTURE = 2048;
    /** 实时向障碍来源查询的水平半径（格）。 */
    static final double QUERY_HORIZONTAL_RADIUS = 48.0;
    /** 实时向障碍来源查询的竖直半径（格）。 */
    static final double QUERY_VERTICAL_RADIUS = 24.0;

    private long nextCheck = Long.MIN_VALUE;
    private long waitingSince = -1L;
    private boolean blocked;
    /** 这一处等满上限仍未让开：交回驱动触发重算绕行，不再继续死等。 */
    private boolean gaveUp;

    /**
     * 实时入口：角色站在地面上时，按十刻节律向已登记的障碍来源查询周围正在运动的物理结构；
     * 若前方路点被挡则下发停步输入并返回 {@code true} 让本刻不推进移动。
     */
    boolean holdsRoute(PlayerContext context, List<ObstacleSource> sources, List<BlockPos> ahead) {
        if (context == null || ahead == null || ahead.isEmpty()) return false;
        Player player = context.player();
        Level level = context.gameLevel();
        if (player == null || level == null || !player.onGround()) return false;
        long tick = context.gameTick();
        // 只有到下一次检查刻才扫描障碍来源，中间九刻沿用既有等待状态并继续检查超时上限。
        List<AABB> moving = tick >= nextCheck ? queryMovingBoxes(level, player, sources) : List.of();
        if (!holds(tick, ahead, moving)) return false;
        if (context.input() != null) {
            context.input().applyNavigationMovement(PlayerInput.Movement.STOPPED, tick);
        }
        return true;
    }

    /**
     * 纯函数节律判断：根据当前刻号、前方路点与正在运动的结构碰撞盒决定本刻是否原地停步等待。
     *
     * @param tick   当前游戏刻号
     * @param ahead  路线上从脚下格开始的有序路点列表
     * @param moving 正在运动的物理结构碰撞盒列表
     */
    boolean holds(long tick, List<BlockPos> ahead, List<AABB> moving) {
        if (tick >= nextCheck) {
            nextCheck = tick + CHECK_EVERY_TICKS;
            blocked = moving != null && !moving.isEmpty() && blocks(ahead, moving);
            if (!blocked) {
                // 动态障碍已移出路线前方：自动复位等待计时与超时标记，下次遇阻重新等待。
                waitingSince = -1L;
                gaveUp = false;
            }
        }
        if (!blocked || gaveUp) return false;
        if (waitingSince < 0L) waitingSince = tick;
        if (tick - waitingSince >= MAX_WAIT_TICKS) {
            gaveUp = true;
            return false;
        }
        return true;
    }

    /** 当前是否处于主动停步等待动态结构让路的状态。 */
    boolean waiting() {
        return blocked && !gaveUp && waitingSince >= 0L;
    }

    /** 是否因等满五秒仍被挡住而放弃等待，提示上层寻路驱动立即重算绕行。 */
    boolean timedOutNeedReplan() {
        return gaveUp;
    }

    /** 重置等待状态：重算路线、停走或切换世界时调用。 */
    void reset() {
        nextCheck = Long.MIN_VALUE;
        waitingSince = -1L;
        blocked = false;
        gaveUp = false;
    }

    /**
     * 从结构列表中过滤出“未承载角色且正在运动”的结构碰撞盒：
     * 静止结构跳过；旋转结构按扫过的圆盘范围计算；平移结构保留现位并沿速度方向外延两刻预测前导盒。
     */
    static List<AABB> collectMovingBoxes(List<MovingStructure> structures) {
        if (structures == null || structures.isEmpty()) return List.of();
        List<AABB> moving = new ArrayList<>();
        for (MovingStructure structure : structures) {
            if (structure == null || structure.carriesPlayer() || !structure.moving()) continue;
            switch (structure.motion()) {
                case MovingStructure.Motion.Turning turning ->
                        moving.add(sweptDisc(turning, structure.bounds()));
                case MovingStructure.Motion.Sliding sliding -> {
                    Vec3 lead = sliding.perTick().scale(SLIDING_LEAD_TICKS);
                    for (AABB box : collisionBoxes(structure)) {
                        // 沿平移方向外延两刻覆盖现位与前导区域，防止快速驶来的装置迎面撞击。
                        moving.add(box.expandTowards(lead));
                    }
                }
                case MovingStructure.Motion.Still still -> {
                    // 静止结构由快照绕行，此处不参与动态等待。
                }
            }
        }
        return moving;
    }

    /**
     * 检查前方最多十六格路点是否会撞上动态结构；脚下当前格已被扫到时返回 {@code false}，让角色立即走开。
     */
    static boolean blocks(List<BlockPos> ahead, List<AABB> moving) {
        if (ahead == null || ahead.isEmpty() || moving == null || moving.isEmpty()) return false;
        BlockPos feet = ahead.getFirst();
        if (touches(feet, moving)) return false;
        for (int i = 1; i < ahead.size(); i++) {
            BlockPos cell = ahead.get(i);
            if (feet.distManhattan(cell) > AHEAD_BLOCKS) break;
            if (touches(cell, moving)) return true;
        }
        return false;
    }

    private static List<AABB> queryMovingBoxes(Level level, Player player, List<ObstacleSource> sources) {
        if (sources == null || sources.isEmpty()) return List.of();
        Vec3 center = player.position();
        AABB region = new AABB(
                center.x - QUERY_HORIZONTAL_RADIUS, center.y - QUERY_VERTICAL_RADIUS, center.z - QUERY_HORIZONTAL_RADIUS,
                center.x + QUERY_HORIZONTAL_RADIUS, center.y + QUERY_VERTICAL_RADIUS, center.z + QUERY_HORIZONTAL_RADIUS);
        List<MovingStructure> structures = new ArrayList<>();
        for (ObstacleSource source : sources) {
            if (source == null) continue;
            try {
                source.obstacles(level, player, region, structures::add);
            } catch (RuntimeException failure) {
                // 单个障碍来源读取异常时跳过它，避免整条寻路因单一联动异常中断。
                LOG.warn("读取动态障碍来源失败，本刻跳过该来源", failure);
            }
        }
        return collectMovingBoxes(structures);
    }

    private static List<AABB> collisionBoxes(MovingStructure structure) {
        boolean detailed = structure.complete() && !structure.boxes().isEmpty()
                && structure.boxes().size() <= MAX_BOXES_PER_STRUCTURE;
        return detailed ? structure.boxes() : List.of(structure.bounds());
    }

    private static AABB sweptDisc(MovingStructure.Motion.Turning turning, AABB bounds) {
        Vec3 center = turning.center();
        double radius = turning.radius();
        Direction.Axis axis = turning.axis();
        double minX = axis == Direction.Axis.X ? bounds.minX : center.x - radius;
        double maxX = axis == Direction.Axis.X ? bounds.maxX : center.x + radius;
        double minY = axis == Direction.Axis.Y ? bounds.minY : center.y - radius;
        double maxY = axis == Direction.Axis.Y ? bounds.maxY : center.y + radius;
        double minZ = axis == Direction.Axis.Z ? bounds.minZ : center.z - radius;
        double maxZ = axis == Direction.Axis.Z ? bounds.maxZ : center.z + radius;
        return new AABB(minX, minY, minZ, maxX, maxY, maxZ);
    }

    private static boolean touches(BlockPos cell, List<AABB> moving) {
        AABB occupant = new AABB(
                cell.getX() + 0.2, cell.getY(), cell.getZ() + 0.2,
                cell.getX() + 0.8, cell.getY() + 1.8, cell.getZ() + 0.8);
        for (AABB box : moving) {
            if (box.intersects(occupant)) return true;
        }
        return false;
    }
}
