// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.photograph;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import net.minecraft.core.BlockPos;

import org.maiwithu.maicraft.behavior.perception.looking.Aim;
import org.maiwithu.maicraft.game.picture.CameraPerspective;
import org.maiwithu.maicraft.game.picture.CameraPicture;

/**
 * 拍照构图与视角选择的纯函数规则：把自然语义参数（视角档位、构图方式、俯仰、方位）换成具体的镜头决策、
 * 目标偏航俯仰角、选景走位坐标以及入画评估结果，不依赖客户端状态，便于离线全覆盖单测。
 */
public final class PhotoPlan {

    /** 自动后退构图单次最多挪动的水平距离上限（格），防止为了拍巨型建筑一路跑丢。 */
    public static final int MAX_STEP_BACK_BLOCKS = 12;
    /** 取景留边系数：让主体四周在画面中留有自然呼吸空间。 */
    static final double FRAME_MARGIN = 1.15;
    /** 估算走位距离时使用的标准默认视场（约 70° 竖直 FOV，16:9 宽屏）半视场正切。 */
    static final double DEFAULT_TAN_HALF_HEIGHT = 0.70;
    static final double DEFAULT_TAN_HALF_WIDTH = 1.24;
    /** 近景特写目标水平距离（格）。 */
    static final double CLOSE_DISTANCE = 3.5;
    /** 已小于该水平距离时不再为了 close 额外靠近。 */
    static final double CLOSE_ENOUGH_DISTANCE = 4.5;

    private PhotoPlan() {}

    /** 请求的镜头视角档位。 */
    public enum CameraChoice {
        AUTO("auto"),
        FIRST_PERSON("first_person"),
        THIRD_PERSON_BACK("third_person_back"),
        THIRD_PERSON_FRONT("third_person_front"),
        VEHICLE("vehicle");

        private final String wire;

        CameraChoice(String wire) {
            this.wire = wire;
        }

        public String wireName() {
            return wire;
        }

        public static String[] wireNames() {
            return Arrays.stream(values()).map(CameraChoice::wireName).toArray(String[]::new);
        }

        public static Optional<CameraChoice> of(String raw) {
            if (raw == null) return Optional.empty();
            String key = raw.trim().toLowerCase(Locale.ROOT);
            for (CameraChoice value : values()) {
                if (value.wire.equals(key)) return Optional.of(value);
            }
            return Optional.empty();
        }
    }

    /** 构图走位策略。 */
    public enum Framing {
        /** 自动：大型建筑或物理结构尽量退到拍全，其余原地拍。 */
        AUTO("auto"),
        /** 原地不动，仅调整镜头与视角。 */
        STAY("stay"),
        /** 尽量把整个主体装进画面（必要时向后退步，上限 12 格）。 */
        WHOLE("whole"),
        /** 靠近主体拍近景特写。 */
        CLOSE("close");

        private final String wire;

        Framing(String wire) {
            this.wire = wire;
        }

        public String wireName() {
            return wire;
        }

        public static String[] wireNames() {
            return Arrays.stream(values()).map(Framing::wireName).toArray(String[]::new);
        }

        public static Optional<Framing> of(String raw) {
            if (raw == null) return Optional.empty();
            String key = raw.trim().toLowerCase(Locale.ROOT);
            for (Framing value : values()) {
                if (value.wire.equals(key)) return Optional.of(value);
            }
            return Optional.empty();
        }
    }

    /** 语义俯仰档位（正数为低头俯拍，负数为抬头仰拍）。 */
    public enum Elevation {
        LEVEL("level", 0f),
        SLIGHTLY_DOWN("slightly_down", 15f),
        HIGH_ANGLE("high_angle", 35f),
        SLIGHTLY_UP("slightly_up", -15f),
        LOW_ANGLE("low_angle", -30f);

        private final String wire;
        private final float pitchDegrees;

        Elevation(String wire, float pitchDegrees) {
            this.wire = wire;
            this.pitchDegrees = pitchDegrees;
        }

        public String wireName() {
            return wire;
        }

        public float pitchDegrees() {
            return pitchDegrees;
        }

        public static String[] wireNames() {
            return Arrays.stream(values()).map(Elevation::wireName).toArray(String[]::new);
        }

        public static Optional<Elevation> of(String raw) {
            if (raw == null) return Optional.empty();
            String key = raw.trim().toLowerCase(Locale.ROOT);
            for (Elevation value : values()) {
                if (value.wire.equals(key)) return Optional.of(value);
            }
            return Optional.empty();
        }
    }

    /** 语义机位方位（相对当前朝向的顺时针偏航角，或相对主体的取景偏转角）。 */
    public enum Side {
        FRONT("front", 0f),
        FRONT_RIGHT("front_right", 45f),
        RIGHT("right", 90f),
        BACK_RIGHT("back_right", 135f),
        BACK("back", 180f),
        BACK_LEFT("back_left", -135f),
        LEFT("left", -90f),
        FRONT_LEFT("front_left", -45f);

        private final String wire;
        private final float yawOffsetDegrees;

        Side(String wire, float yawOffsetDegrees) {
            this.wire = wire;
            this.yawOffsetDegrees = yawOffsetDegrees;
        }

        public String wireName() {
            return wire;
        }

        public float yawOffsetDegrees() {
            return yawOffsetDegrees;
        }

        public static String[] wireNames() {
            return Arrays.stream(values()).map(Side::wireName).toArray(String[]::new);
        }

        public static Optional<Side> of(String raw) {
            if (raw == null) return Optional.empty();
            String key = raw.trim().toLowerCase(Locale.ROOT);
            for (Side value : values()) {
                if (value.wire.equals(key)) return Optional.of(value);
            }
            return Optional.empty();
        }
    }

    /**
     * 落地后的镜头方案：实际切哪一档视角、载具视角是否解锁自由转头，以及发生降级时的中文原因。
     *
     * @param perspective     实际要使用的视角档位
     * @param unlockedVehicle 仅在 {@code perspective == VEHICLE} 时生效：需要自定方位或俯仰时用自由载具视角
     * @param degradedReason  请求了载具视角但条件不满足而降级时的原因；未降级为 null
     */
    public record CameraDecision(CameraPerspective perspective, boolean unlockedVehicle, String degradedReason) {}

    /**
     * 根据请求参数与角色当前乘骑状态决定最终视角。
     *
     * <p>若请求 {@code auto}：要连界面一起拍时用第一人称；不拍界面且正坐在物理载具上时优先用载具外视角；其余用第一人称。
     * 若显式请求 {@code vehicle} 但未坐物理载具或未接入载具镜头，自动降级为第三人称后背视角并如实说明原因。
     */
    public static CameraDecision resolveCamera(
            CameraChoice asked,
            boolean withMenu,
            boolean riding,
            boolean vehicleCameraReady,
            boolean hasAngleOverride) {
        CameraChoice effective = asked == null ? CameraChoice.AUTO : asked;
        return switch (effective) {
            case AUTO -> {
                if (!withMenu && vehicleCameraReady) {
                    yield new CameraDecision(CameraPerspective.VEHICLE, hasAngleOverride, null);
                }
                yield new CameraDecision(CameraPerspective.FIRST_PERSON, false, null);
            }
            case FIRST_PERSON -> new CameraDecision(CameraPerspective.FIRST_PERSON, false, null);
            case THIRD_PERSON_BACK -> new CameraDecision(CameraPerspective.THIRD_PERSON_BACK, false, null);
            case THIRD_PERSON_FRONT -> new CameraDecision(CameraPerspective.THIRD_PERSON_FRONT, false, null);
            case VEHICLE -> {
                if (vehicleCameraReady) {
                    yield new CameraDecision(CameraPerspective.VEHICLE, hasAngleOverride, null);
                }
                String reason = riding
                        ? "当前载具未提供专属外视角，已退回第三人称后背视角"
                        : "角色当前未乘坐物理载具，已退回第三人称后背视角";
                yield new CameraDecision(CameraPerspective.THIRD_PERSON_BACK, false, reason);
            }
        };
    }

    /**
     * 计算拍摄时的目标偏航与俯仰角。
     *
     * <p>有空间主体时先精确瞄准主体中心；若同时显式指定了 {@code elevation}，以该语义俯仰角覆盖俯仰。
     * 无空间主体（如原地构图或乘骑载具外拍）时，以基准朝向叠加 {@code side} 偏航角，并按 {@code elevation} 定俯仰。
     */
    public static Aim desiredAim(
            double eyeX,
            double eyeY,
            double eyeZ,
            float baseYaw,
            float basePitch,
            PhotoTarget subject,
            Elevation elevation,
            Side side) {
        if (subject != null) {
            PhotoTarget.Bounds box = subject.bounds();
            Aim toward = Aim.between(eyeX, eyeY, eyeZ, box.centerX(), box.centerY(), box.centerZ());
            float pitch = elevation != null ? elevation.pitchDegrees() : clampPitch(toward.pitch());
            return new Aim(toward.yaw(), pitch);
        }
        float yaw = side != null ? Aim.wrap(baseYaw + side.yawOffsetDegrees()) : Aim.wrap(baseYaw);
        float pitch = elevation != null ? elevation.pitchDegrees() : clampPitch(basePitch);
        return new Aim(yaw, pitch);
    }

    /** 判断本次拍照前是否需要步行调整机位（乘骑中、拍界面、无空间目标或显式 stay 时绝不移动）。 */
    public static boolean shouldReposition(PhotoTarget subject, Framing framing, boolean riding, boolean withMenu) {
        if (subject == null || riding || withMenu) return false;
        Framing effective = framing == null ? Framing.AUTO : framing;
        return switch (effective) {
            case STAY -> false;
            case WHOLE, CLOSE -> true;
            case AUTO -> subject.structure() || subject.bounds().halfWidth() >= 1.5
                    || subject.bounds().halfHeight() >= 1.5;
        };
    }

    /**
     * 计算为了把主体完整装进画面还需向后退多少格（夹紧到 {@code 0..MAX_STEP_BACK_BLOCKS}）。
     */
    public static int stepBackBlocks(
            PhotoTarget.Bounds bounds,
            double distance,
            double tanHalfWidth,
            double tanHalfHeight) {
        double needed = Math.max(bounds.halfWidth() / tanHalfWidth, bounds.halfHeight() / tanHalfHeight) * FRAME_MARGIN
                + bounds.halfWidth();
        int stepBack = (int) Math.ceil(needed - distance);
        if (stepBack <= 0) return 0;
        return Math.min(MAX_STEP_BACK_BLOCKS, stepBack);
    }

    /**
     * 根据当前位置与构图档位算出理想的拍照站位；若当前站位已合适无需移动则返回 null。
     *
     * <p>为了避免在复杂地形跑偏，单次算出的新站位与角色当前位置的水平距离严格不超过 {@link #MAX_STEP_BACK_BLOCKS} 格。
     */
    public static BlockPos repositionGoal(
            double playerX,
            double playerY,
            double playerZ,
            PhotoTarget subject,
            Framing framing,
            Side side) {
        if (subject == null) return null;
        Framing effective = framing == null ? Framing.AUTO : framing;
        if (effective == Framing.STAY) return null;
        PhotoTarget.Bounds box = subject.bounds();
        double dx = playerX - box.centerX();
        double dz = playerZ - box.centerZ();
        double horiz = Math.hypot(dx, dz);
        // 角色恰好与主体水平重合时，挑正南作为默认退步方向，避免除零。
        double dirX = horiz > 1e-4 ? dx / horiz : 0.0;
        double dirZ = horiz > 1e-4 ? dz / horiz : 1.0;
        if (side != null) {
            double rad = Math.toRadians(side.yawOffsetDegrees());
            double cos = Math.cos(rad);
            double sin = Math.sin(rad);
            double rotatedX = dirX * cos - dirZ * sin;
            double rotatedZ = dirX * sin + dirZ * cos;
            dirX = rotatedX;
            dirZ = rotatedZ;
        }
        double targetDist;
        if (effective == Framing.CLOSE) {
            if (horiz <= CLOSE_ENOUGH_DISTANCE && side == null) return null;
            targetDist = CLOSE_DISTANCE;
        } else {
            double needed = Math.max(box.halfWidth() / DEFAULT_TAN_HALF_WIDTH,
                    box.halfHeight() / DEFAULT_TAN_HALF_HEIGHT) * FRAME_MARGIN + box.halfWidth();
            needed = Math.max(needed, 4.0);
            if (horiz >= needed - 0.5 && side == null) return null;
            targetDist = needed;
        }
        double goalX = box.centerX() + dirX * targetDist;
        double goalZ = box.centerZ() + dirZ * targetDist;
        double moveX = goalX - playerX;
        double moveZ = goalZ - playerZ;
        double moveDist = Math.hypot(moveX, moveZ);
        if (moveDist < 1.2) return null;
        if (moveDist > MAX_STEP_BACK_BLOCKS) {
            double scale = MAX_STEP_BACK_BLOCKS / moveDist;
            goalX = playerX + moveX * scale;
            goalZ = playerZ + moveZ * scale;
        }
        return new BlockPos((int) Math.floor(goalX), (int) Math.floor(playerY), (int) Math.floor(goalZ));
    }

    /** 评估刚拍下的画面中主体的入画情况：whole / partly / hidden / outside。 */
    public static String evaluateFramed(CameraPicture picture, PhotoTarget.Bounds bounds, boolean visible) {
        if (picture == null || bounds == null) return null;
        if (!visible) return "hidden";
        int width = picture.width();
        int height = picture.height();
        int inFrame = 0;
        double minX = Double.MAX_VALUE;
        double minY = Double.MAX_VALUE;
        double maxX = -Double.MAX_VALUE;
        double maxY = -Double.MAX_VALUE;
        boolean anyInFront = false;
        List<double[]> corners = bounds.corners();
        for (double[] corner : corners) {
            CameraPicture.Projected projected = picture.project(corner[0], corner[1], corner[2]);
            if (projected.inFrame(width, height)) inFrame++;
            if (!projected.inFront()) continue;
            anyInFront = true;
            minX = Math.min(minX, projected.x());
            minY = Math.min(minY, projected.y());
            maxX = Math.max(maxX, projected.x());
            maxY = Math.max(maxY, projected.y());
        }
        if (!corners.isEmpty() && inFrame == corners.size()) return "whole";
        if (inFrame > 0) return "partly";
        boolean spans = anyInFront && maxX >= 0 && minX < width && maxY >= 0 && minY < height;
        return spans ? "partly" : "outside";
    }

    /** 当前镜头朝向是否已转到目标角度的允许误差内。 */
    public static boolean aimReached(float currentYaw, float currentPitch, Aim desired, float toleranceDegrees) {
        if (desired == null) return true;
        return Math.abs(Aim.wrap(currentYaw - desired.yaw())) <= toleranceDegrees
                && Math.abs(currentPitch - desired.pitch()) <= toleranceDegrees;
    }

    private static float clampPitch(float pitch) {
        return Math.max(-85f, Math.min(85f, pitch));
    }
}
