// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation.engine;

import java.util.List;

import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;

import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.player.PlayerInput;

/**
 * 寻路普通行走的平滑前瞻镜头航向：既不随格子锯齿左右乱晃，也不歪着跑断疾跑。
 *
 * <p>疾跑时偏差超过五度即开始转向并转到一度以内，使镜头始终留在原版擦边判断的八度容差内；
 * 步行时偏差超过二十五度立即转向，偏向同一侧超过三度且持续十刻（半秒）也开始转向，
 * 避免长直线歪头行走，同时忽略左右交替的微小摆动。一旦开始转向就持续对正到一度以内，
 * 每刻转速上限步行九度、疾跑十二度，同一刻多次请求均以本刻初始角为基准，不叠加转速。
 */
final class NavCameraCourse {

    /** 步行时偏航角偏差超过此阈值（度）立即转向。 */
    static final float WALK_TURN_DEGREES = 25.0f;
    /** 疾跑时偏航角偏差超过此阈值（度）立即转向，留在原版擦边八度容差内。 */
    static final float SPRINT_TURN_DEGREES = 5.0f;
    /** 偏航持续偏向同一侧超过此阈值（度）开始计时。 */
    static final float DRIFT_DEGREES = 3.0f;
    /** 同侧偏移累计达到这么多刻（半秒）后开始纠正转向。 */
    static final long DRIFT_TICKS = 10L;
    /** 转到偏航误差落在此阈值（度）以内视为对正并停止转向。 */
    static final float SETTLED_DEGREES = 1.0f;
    /** 步行每刻最大转向角（度）。 */
    static final float WALK_STEP_DEGREES = 9.0f;
    /** 疾跑每刻最大转向角（度）。 */
    static final float SPRINT_STEP_DEGREES = 12.0f;
    /** 普通陆地行走与起跳时的默认微俯角（度），避免随路点高低频繁点头。 */
    static final float LEVEL_WALK_PITCH = 8.0f;
    /** 路线前瞻的水平距离目标（格）。 */
    static final double LOOK_AHEAD_BLOCKS = 4.0;
    /** 往前最多扫多少个路点，避免盘旋楼梯或竖直搭柱无限向后扫描。 */
    static final int LOOK_AHEAD_NODES = 6;

    private boolean initialized;
    private boolean turning;
    private boolean tickStartedInitialized;
    private boolean tickStartTurning;
    private float yaw;
    private float tickStartYaw;
    private long tick = Long.MIN_VALUE;
    /** 同侧持续偏移的起始刻与方向（1 为左偏、-1 为右偏、0 为未偏移）。 */
    private long driftSince = Long.MIN_VALUE;
    private long tickStartDriftSince = Long.MIN_VALUE;
    private int driftSide;
    private int tickStartDriftSide;

    /**
     * 计算本刻镜头俯仰角：普通行走固定略微低头保持稳定视野，潜泳时保留潜泳方向并限幅在正负九十度内。
     */
    static float pitch(float requested, boolean submerged) {
        return submerged ? Mth.clamp(requested, -90.0f, 90.0f) : LEVEL_WALK_PITCH;
    }

    /**
     * 从指定下标起沿路线往前最多扫六个路点，选出第一个与角色水平距离不小于四格的路点底面中心；
     * 若范围内都不够四格则取扫到的最后一个，路线为空时返回 {@code null}。
     */
    static Vec3 lookAhead(List<BlockPos> waypoints, int nextIndex, Vec3 body) {
        if (waypoints == null || waypoints.isEmpty() || body == null) return null;
        int index = Math.clamp(nextIndex, 0, waypoints.size() - 1);
        int last = Math.min(waypoints.size() - 1, index + LOOK_AHEAD_NODES - 1);
        for (; index < last; index++) {
            Vec3 point = Vec3.atBottomCenterOf(waypoints.get(index));
            double dx = point.x - body.x;
            double dz = point.z - body.z;
            if (dx * dx + dz * dz >= LOOK_AHEAD_BLOCKS * LOOK_AHEAD_BLOCKS) break;
        }
        return Vec3.atBottomCenterOf(waypoints.get(index));
    }

    /**
     * 计算从眼位望向前瞻点的原始水平偏航角；前瞻点水平距离小于一格（竖直搭柱或下挖）时维持当前偏航，避免乱转。
     */
    static float rawYaw(Vec3 eye, Vec3 anchor, float currentYaw) {
        Vec3 delta = anchor.subtract(eye);
        if (delta.horizontalDistanceSqr() < 1.0) return currentYaw;
        return (float) (Math.atan2(delta.z, delta.x) * (180.0 / Math.PI)) - 90.0f;
    }

    /**
     * 计算本刻平滑后的目标偏航角；同一刻内多次调用均基于本刻起始角重算，转向速率不会叠加。
     *
     * @param requestedYaw 路线前瞻点对应的期望偏航角
     * @param sprinting    本刻是否处于疾跑状态
     * @param revision     本刻游戏刻号
     */
    float target(float requestedYaw, boolean sprinting, long revision) {
        if (tick != revision) {
            // 新的一刻开始：冻结上一刻结束时的朝向与偏移状态，作为本刻内全部请求的基准。
            tick = revision;
            tickStartedInitialized = initialized;
            tickStartYaw = yaw;
            tickStartTurning = turning;
            tickStartDriftSince = driftSince;
            tickStartDriftSide = driftSide;
        }
        if (!tickStartedInitialized) {
            // 刚上路第一刻直接对准路线方向，不从旧视角缓慢甩过来。
            yaw = Mth.wrapDegrees(requestedYaw);
            initialized = true;
            turning = false;
            driftSince = Long.MIN_VALUE;
            driftSide = 0;
            return yaw;
        }
        float error = Mth.wrapDegrees(requestedYaw - tickStartYaw);
        float size = Math.abs(error);
        // 统计偏向同一侧的连续时长：回到三度以内或换到另一侧都重置计时，避免左右小晃动触发转向。
        int side = size > DRIFT_DEGREES ? (error > 0.0f ? 1 : -1) : 0;
        if (side == 0) {
            driftSide = 0;
            driftSince = Long.MIN_VALUE;
        } else {
            driftSide = side;
            driftSince = side == tickStartDriftSide && tickStartDriftSince != Long.MIN_VALUE
                    ? tickStartDriftSince : revision;
        }
        boolean drifted = side != 0 && revision - driftSince >= DRIFT_TICKS;
        boolean start = size > (sprinting ? SPRINT_TURN_DEGREES : WALK_TURN_DEGREES) || drifted;
        // 一旦进入转向就一直转到误差一度以内，防止停在半路导致整段直线持续歪头。
        turning = tickStartTurning ? size > SETTLED_DEGREES : start;
        float step = sprinting ? SPRINT_STEP_DEGREES : WALK_STEP_DEGREES;
        yaw = turning ? Mth.wrapDegrees(tickStartYaw + Mth.clamp(error, -step, step)) : tickStartYaw;
        return yaw;
    }

    /**
     * 沿当前路线应用一次普通导航视角请求：先选前瞻点，再经平滑航向算出偏航与俯仰并写入导航视角通道。
     */
    void applyAlongRoute(PlayerContext context, Player player, List<BlockPos> waypoints, int nextIndex,
                         boolean sprinting, boolean submerged, float submergedPitch) {
        if (context == null || context.input() == null || player == null) return;
        Vec3 anchor = lookAhead(waypoints, nextIndex, player.position());
        if (anchor == null) return;
        applyToward(context.input(), player.getEyePosition(), player.getYRot(), anchor,
                sprinting, submerged, submergedPitch, context.gameTick());
    }

    /**
     * 向指定前瞻锚点写入一次平滑导航视角请求，便于不依赖实时实体对象进行离线测试。
     */
    void applyToward(PlayerInput input, Vec3 eye, float currentYaw, Vec3 anchor,
                     boolean sprinting, boolean submerged, float submergedPitch, long gameTick) {
        if (input == null || eye == null || anchor == null) return;
        float desiredYaw = rawYaw(eye, anchor, currentYaw);
        float targetYaw = target(desiredYaw, sprinting, gameTick);
        float targetPitch = pitch(submergedPitch, submerged);
        input.requestNavigationLook(targetYaw, targetPitch, gameTick);
    }

    /** 重置航向状态：换路、停走或重新上路时调用，下一次请求重新建立初始朝向。 */
    void reset() {
        initialized = false;
        turning = false;
        tickStartedInitialized = false;
        tickStartTurning = false;
        tick = Long.MIN_VALUE;
        driftSince = Long.MIN_VALUE;
        tickStartDriftSince = Long.MIN_VALUE;
        driftSide = 0;
        tickStartDriftSide = 0;
    }
}
