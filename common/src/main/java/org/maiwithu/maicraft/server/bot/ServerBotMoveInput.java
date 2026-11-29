// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.server.bot;

import net.minecraft.util.Mth;

/**
 * 服务端角色的每刻移动与平滑视角输入缓冲。
 *
 * <p>上层寻路或动作每刻写入前进、横移、跳跃、潜行、疾跑及目标朝向；
 * 物理驱动每刻消费一帧，对偏航与俯仰按最大角速度限幅插值，避免第三人称下瞬移甩头，
 * 并在输入保持刻数耗尽后自动归零，防止无人持续喂输入时角色一直滑行。
 */
public final class ServerBotMoveInput {
    /** 默认每刻最大水平转角（度）：约 0.25 秒平滑转过 180 度，第三人称自然且不迟钝。 */
    public static final float DEFAULT_MAX_YAW_STEP = 35.0F;
    /** 默认每刻最大俯仰转角（度）。 */
    public static final float DEFAULT_MAX_PITCH_STEP = 25.0F;
    /** 潜行时的移动速度系数，与原版客户端键盘输入保持一致。 */
    public static final float SNEAK_IMPULSE_SCALE = 0.3F;

    /** 单刻消费后的角色移动与视角快照。 */
    public record Frame(float forward, float strafe, boolean jumping, boolean sneaking, boolean sprinting,
                        float yaw, float pitch, boolean hasRotationTarget) {}

    /** 单步平滑转头结果（归一化后的偏航与俯仰）。 */
    public record Rotation(float yaw, float pitch) {}

    private float forward;
    private float strafe;
    private boolean jumping;
    private boolean sneaking;
    private boolean sprinting;
    private int holdTicks;

    private boolean hasLookTarget;
    private float targetYaw;
    private float targetPitch;
    private float maxYawStep = DEFAULT_MAX_YAW_STEP;
    private float maxPitchStep = DEFAULT_MAX_PITCH_STEP;

    /** 写入本刻移动输入，默认只持续 1 刻并在消费后自动衰减归零。 */
    public synchronized void setMovement(float forward, float strafe, boolean jumping,
                                         boolean sneaking, boolean sprinting) {
        setMovement(forward, strafe, jumping, sneaking, sprinting, 1);
    }

    /** 写入移动输入并指定持续刻数（至少 1 刻）；持续刻数耗尽后自动归零。 */
    public synchronized void setMovement(float forward, float strafe, boolean jumping,
                                         boolean sneaking, boolean sprinting, int holdTicks) {
        this.forward = clampUnit(forward);
        this.strafe = clampUnit(strafe);
        this.jumping = jumping;
        this.sneaking = sneaking;
        // 潜行或未向前移动时不允许疾跑，与原版玩家规则一致。
        this.sprinting = sprinting && !sneaking && this.forward > 0.0F;
        this.holdTicks = Math.max(1, holdTicks);
    }

    /** 设定目标朝向，后续每刻按当前最大角速度平滑逼近，不瞬移甩头。 */
    public synchronized void setLookTarget(float yaw, float pitch) {
        this.targetYaw = Mth.wrapDegrees(yaw);
        this.targetPitch = clampPitch(pitch);
        this.hasLookTarget = true;
    }

    /** 设定目标朝向并覆盖每刻最大转角步长（度，必须大于 0）。 */
    public synchronized void setLookTarget(float yaw, float pitch, float maxYawStep, float maxPitchStep) {
        setRotationSpeed(maxYawStep, maxPitchStep);
        setLookTarget(yaw, pitch);
    }

    /** 调整每刻最大水平与俯仰转角（度）。 */
    public synchronized void setRotationSpeed(float maxYawStep, float maxPitchStep) {
        if (maxYawStep <= 0.0F || maxPitchStep <= 0.0F) {
            throw new IllegalArgumentException("每刻最大转角必须大于 0");
        }
        this.maxYawStep = maxYawStep;
        this.maxPitchStep = maxPitchStep;
    }

    /** 立即清空全部移动输入并停步，保留当前视角目标设置。 */
    public synchronized void clearMovement() {
        this.forward = 0.0F;
        this.strafe = 0.0F;
        this.jumping = false;
        this.sneaking = false;
        this.sprinting = false;
        this.holdTicks = 0;
    }

    /** 仅清空视角目标，保留当前移动输入与保持刻数，避免松开视角时顺手刹停行进。 */
    public synchronized void clearLookTarget() {
        this.hasLookTarget = false;
    }

    /** 清空移动输入与视角目标，用于下线或原子交接前的即时刹停。 */
    public synchronized void clearAll() {
        clearMovement();
        clearLookTarget();
    }

    /** 消费一刻输入：返回本刻应施加的移动量与平滑插值后的新朝向，并递减移动保持刻数。 */
    public synchronized Frame consumeTick(float currentYaw, float currentPitch) {
        Rotation nextLook = this.hasLookTarget
                ? stepRotation(currentYaw, currentPitch, this.targetYaw, this.targetPitch,
                        this.maxYawStep, this.maxPitchStep)
                : new Rotation(Mth.wrapDegrees(currentYaw), clampPitch(currentPitch));
        if (this.holdTicks <= 0) {
            return new Frame(0.0F, 0.0F, false, false, false, nextLook.yaw(), nextLook.pitch(), this.hasLookTarget);
        }
        // 潜行时按原版系数缩减前进与横移幅度，防止潜行仍按全速冲出方块边缘。
        float appliedForward = this.sneaking ? this.forward * SNEAK_IMPULSE_SCALE : this.forward;
        float appliedStrafe = this.sneaking ? this.strafe * SNEAK_IMPULSE_SCALE : this.strafe;
        Frame frame = new Frame(appliedForward, appliedStrafe, this.jumping, this.sneaking, this.sprinting,
                nextLook.yaw(), nextLook.pitch(), this.hasLookTarget);
        this.holdTicks--;
        if (this.holdTicks <= 0) {
            clearMovement();
        }
        return frame;
    }

    /**
     * 按最短角路径计算单刻平滑转头后的朝向：偏航自动处理 ±180 度跨越，俯仰限制在 [-90, 90]。
     */
    public static Rotation stepRotation(float currentYaw, float currentPitch,
                                        float targetYaw, float targetPitch,
                                        float maxYawStep, float maxPitchStep) {
        float wrappedCurrentYaw = Mth.wrapDegrees(currentYaw);
        float wrappedTargetYaw = Mth.wrapDegrees(targetYaw);
        float yawDelta = Mth.wrapDegrees(wrappedTargetYaw - wrappedCurrentYaw);
        float clampedYawDelta = Mth.clamp(yawDelta, -maxYawStep, maxYawStep);
        float nextYaw = Mth.wrapDegrees(wrappedCurrentYaw + clampedYawDelta);

        float clampedCurrentPitch = clampPitch(currentPitch);
        float clampedTargetPitch = clampPitch(targetPitch);
        float pitchDelta = clampedTargetPitch - clampedCurrentPitch;
        float clampedPitchDelta = Mth.clamp(pitchDelta, -maxPitchStep, maxPitchStep);
        float nextPitch = clampPitch(clampedCurrentPitch + clampedPitchDelta);
        return new Rotation(nextYaw, nextPitch);
    }

    /** 查询当前移动输入还剩多少保持刻数。 */
    public synchronized int remainingHoldTicks() {
        return this.holdTicks;
    }

    /** 查询当前是否设置了视角目标。 */
    public synchronized boolean hasLookTarget() {
        return this.hasLookTarget;
    }

    private static float clampUnit(float value) {
        if (!Float.isFinite(value)) {
            return 0.0F;
        }
        return Mth.clamp(value, -1.0F, 1.0F);
    }

    private static float clampPitch(float pitch) {
        if (!Float.isFinite(pitch)) {
            return 0.0F;
        }
        return Mth.clamp(pitch, -90.0F, 90.0F);
    }
}
