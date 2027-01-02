// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.photograph;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.core.BlockPos;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.perception.looking.Aim;
import org.maiwithu.maicraft.game.picture.CameraPerspective;
import org.maiwithu.maicraft.game.picture.CameraPicture;
import org.maiwithu.maicraft.game.picture.PictureFraming;

import java.util.ArrayList;
import java.util.List;

/**
 * 拍照构图与视角规则纯函数测试：覆盖载具视角选择与降级、语义俯仰与方位偏航、后退距离上限与入画评价。
 */
class PhotoPlanTest {

    @Test
    void autoCameraPrefersVehicleWhenRidingSupportedVehicleWithoutMenu() {
        PhotoPlan.CameraDecision riding = PhotoPlan.resolveCamera(
                PhotoPlan.CameraChoice.AUTO, false, true, true, true);
        assertEquals(CameraPerspective.VEHICLE, riding.perspective());
        assertTrue(riding.unlockedVehicle());
        assertNull(riding.degradedReason());

        PhotoPlan.CameraDecision withMenu = PhotoPlan.resolveCamera(
                PhotoPlan.CameraChoice.AUTO, true, true, true, false);
        assertEquals(CameraPerspective.FIRST_PERSON, withMenu.perspective());
        assertNull(withMenu.degradedReason());
    }

    @Test
    void explicitVehicleCameraDegradesToThirdPersonBackWhenUnavailable() {
        PhotoPlan.CameraDecision onFoot = PhotoPlan.resolveCamera(
                PhotoPlan.CameraChoice.VEHICLE, false, false, false, false);
        assertEquals(CameraPerspective.THIRD_PERSON_BACK, onFoot.perspective());
        assertNotNull(onFoot.degradedReason());
        assertTrue(onFoot.degradedReason().contains("未乘坐物理载具"));

        PhotoPlan.CameraDecision ridingVanilla = PhotoPlan.resolveCamera(
                PhotoPlan.CameraChoice.VEHICLE, false, true, false, false);
        assertEquals(CameraPerspective.THIRD_PERSON_BACK, ridingVanilla.perspective());
        assertNotNull(ridingVanilla.degradedReason());
        assertTrue(ridingVanilla.degradedReason().contains("专属外视角"));
    }

    @Test
    void desiredAimAppliesSemanticSideAndElevationOffsets() {
        Aim vehicleShot = PhotoPlan.desiredAim(0, 65, 0, 90f, 0f, null,
                PhotoPlan.Elevation.SLIGHTLY_DOWN, PhotoPlan.Side.FRONT_RIGHT);
        assertEquals(135f, vehicleShot.yaw(), 0.01f);
        assertEquals(15f, vehicleShot.pitch(), 0.01f);

        PhotoTarget chest = PhotoTarget.ofBlock("b1", new BlockPos(0, 64, 5));
        Aim blockShot = PhotoPlan.desiredAim(0.5, 65.62, 0.5, 90f, 0f, chest, null, null);
        assertEquals(0f, blockShot.yaw(), 0.5f);
        assertTrue(blockShot.pitch() > 5f);

        Aim overriddenPitch = PhotoPlan.desiredAim(0.5, 65.62, 0.5, 90f, 0f, chest,
                PhotoPlan.Elevation.HIGH_ANGLE, null);
        assertEquals(35f, overriddenPitch.pitch(), 0.01f);
    }

    @Test
    void repositionCapsStepBackAndSkipsWhenRidingOrWithMenu() {
        PhotoTarget house = PhotoTarget.ofBox("小屋",
                new PhotoTarget.Bounds(0, 64, 0, 30, 80, 30), true);
        assertFalse(PhotoPlan.shouldReposition(house, PhotoPlan.Framing.WHOLE, true, false));
        assertFalse(PhotoPlan.shouldReposition(house, PhotoPlan.Framing.WHOLE, false, true));
        assertTrue(PhotoPlan.shouldReposition(house, PhotoPlan.Framing.AUTO, false, false));

        int capped = PhotoPlan.stepBackBlocks(house.bounds(), 5.0, 1.24, 0.70);
        assertEquals(PhotoPlan.MAX_STEP_BACK_BLOCKS, capped);

        BlockPos spot = PhotoPlan.repositionGoal(15.0, 64.0, 32.0, house, PhotoPlan.Framing.WHOLE, null);
        assertNotNull(spot);
        double moved = Math.hypot(spot.getX() - 15.0, spot.getZ() - 32.0);
        assertTrue(moved <= PhotoPlan.MAX_STEP_BACK_BLOCKS + 1.5);
    }

    @Test
    void evaluateFramedDistinguishesHiddenWholeAndOutside() {
        Matrix4f projection = new Matrix4f().perspective((float) Math.toRadians(70.0), 16f / 9f, 0.05f, 100f);
        CameraPicture picture = new CameraPicture(160, 90, new int[160 * 90], 0, 65, 0,
                new Quaternionf(), projection, true, false);
        PhotoTarget.Bounds inFront = new PhotoTarget.Bounds(-0.5, 64.5, -6.0, 0.5, 65.5, -5.0);
        PhotoTarget.Bounds behind = new PhotoTarget.Bounds(-0.5, 64.5, 5.0, 0.5, 65.5, 6.0);

        assertEquals("hidden", PhotoPlan.evaluateFramed(picture, inFront, false));
        assertEquals("whole", PhotoPlan.evaluateFramed(picture, inFront, true));
        assertEquals("outside", PhotoPlan.evaluateFramed(picture, behind, true));
    }

    /** 角色被传送离开后对千里之外的地标硬拍，外框几何上整个落在画面里，但只剩几个像素、画面主体是眼前景物：拍照侧降为只拍到一部分。 */
    @Test
    void evaluateFramedDegradesFarAwayWholeToPartly() {
        Matrix4f projection = new Matrix4f().perspective((float) Math.toRadians(70.0), 16f / 9f, 0.05f, 100f);
        CameraPicture picture = new CameraPicture(160, 90, new int[160 * 90], 0, 65, 0,
                new Quaternionf(), projection, true, false);
        PhotoTarget.Bounds farLandmark = new PhotoTarget.Bounds(-0.5, 64.0, -2966.0, 0.5, 65.0, -2965.0);

        // 共享判断只看外框几何：八个角都投影进画面，观察侧仍答"整个在画面里"。
        assertEquals("whole", PictureFraming.framed(projectedCorners(picture, farLandmark),
                picture.width(), picture.height(), true).wireName());
        // 拍照侧在整框之上要求主体显眼：几千格外的一格地标投影不足画面短边 5%，不再虚报整幅入画。
        assertEquals("partly", PhotoPlan.evaluateFramed(picture, farLandmark, true));
    }

    /** 拍照与观察两侧用同一个场景问同一个问题：取景结论逐档一致；退步数同一公式，只差各自的夹紧参数。 */
    @Test
    void photoAndObserveAnswerAlikeOnSameScene() {
        Matrix4f projection = new Matrix4f().perspective((float) Math.toRadians(70.0), 16f / 9f, 0.05f, 100f);
        CameraPicture picture = new CameraPicture(160, 90, new int[160 * 90], 0, 65, 0,
                new Quaternionf(), projection, true, false);
        PhotoTarget.Bounds whole = new PhotoTarget.Bounds(-0.5, 64.5, -6.0, 0.5, 65.5, -5.0);
        PhotoTarget.Bounds partly = new PhotoTarget.Bounds(-4.0, 63.0, -3.0, 4.0, 68.0, -1.0);
        PhotoTarget.Bounds outside = new PhotoTarget.Bounds(-0.5, 64.5, 5.0, 0.5, 65.5, 6.0);

        // 观察侧的算法作为参照：同一场景的角点投影进共享判断，拍照侧结论必须逐档答同样的词。
        for (PhotoTarget.Bounds bounds : List.of(whole, partly, outside)) {
            String sharedAnswer = PictureFraming.framed(projectedCorners(picture, bounds),
                    picture.width(), picture.height(), true).wireName();
            assertEquals(sharedAnswer, PhotoPlan.evaluateFramed(picture, bounds, true), "同一场景结论应一致");
        }
        String hiddenAnswer = PictureFraming.framed(projectedCorners(picture, whole),
                picture.width(), picture.height(), false).wireName();
        assertEquals(hiddenAnswer, PhotoPlan.evaluateFramed(picture, whole, false));

        // 退步数同一公式：拍照侧的答案等于共享公式按 0..12 夹紧的结果，不会跑到别的数。
        double tanWidth = picture.tanHalfWidth();
        double tanHeight = picture.tanHalfHeight();
        assertEquals(PhotoPlan.stepBackBlocks(whole, 5.0, tanWidth, tanHeight),
                PictureFraming.stepBackBlocks(whole.halfWidth(), whole.halfHeight(), 5.0, tanWidth, tanHeight,
                        0, PhotoPlan.MAX_STEP_BACK_BLOCKS));
        // 两侧参数差异保留：同一个场景，拍照最多退 12 格，观察至少报一格、不设上限。
        PhotoTarget.Bounds huge = new PhotoTarget.Bounds(-50.0, 40.0, -50.0, 50.0, 90.0, 50.0);
        assertEquals(PhotoPlan.MAX_STEP_BACK_BLOCKS, PhotoPlan.stepBackBlocks(huge, 5.0, tanWidth, tanHeight));
        assertTrue(PictureFraming.stepBackBlocks(huge.halfWidth(), huge.halfHeight(), 5.0, tanWidth, tanHeight,
                1, Integer.MAX_VALUE) > PhotoPlan.MAX_STEP_BACK_BLOCKS);
        assertEquals(1, PictureFraming.stepBackBlocks(whole.halfWidth(), whole.halfHeight(), 500.0,
                tanWidth, tanHeight, 1, Integer.MAX_VALUE));
        assertEquals(0, PhotoPlan.stepBackBlocks(whole, 500.0, tanWidth, tanHeight));
    }

    private static List<CameraPicture.Projected> projectedCorners(CameraPicture picture, PhotoTarget.Bounds bounds) {
        List<CameraPicture.Projected> projected = new ArrayList<>();
        for (double[] corner : bounds.corners()) {
            projected.add(picture.project(corner[0], corner[1], corner[2]));
        }
        return projected;
    }
}
