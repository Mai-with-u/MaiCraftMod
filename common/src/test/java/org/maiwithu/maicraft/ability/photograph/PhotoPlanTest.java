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
}
