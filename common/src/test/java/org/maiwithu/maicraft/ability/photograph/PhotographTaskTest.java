// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.photograph;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

import net.minecraft.core.BlockPos;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.menu.MenuContent;
import org.maiwithu.maicraft.behavior.menu.MenuOpening;
import org.maiwithu.maicraft.behavior.menu.OpenedMenu;
import org.maiwithu.maicraft.behavior.menu.SlotSnapshot;
import org.maiwithu.maicraft.behavior.perception.looking.TurnsHead;
import org.maiwithu.maicraft.game.picture.CameraPerspective;
import org.maiwithu.maicraft.game.picture.CameraPicture;
import org.maiwithu.maicraft.game.picture.CameraPictures;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.goal.Target;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.CloseReason;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.kernel.task.TickResult;

/**
 * 拍照任务状态机离线单测：验证快切还原视角、自动打开与关闭容器界面、取消与暂停兜底还原、
 * 冷却等待重试、地形受限改原地拍，以及无镜头或人类接管时的如实拒绝。
 */
class PhotographTaskTest {

    @Test
    void switchesVehiclePerspectiveCapturesSavesAndRestoresImmediately() {
        FakePhotoScene scene = new FakePhotoScene();
        scene.riding = true;
        scene.vehicleCameraReady = true;
        PhotoInput input = new PhotoInput(
                new Target.Here(), false, PhotoPlan.CameraChoice.VEHICLE, PhotoPlan.Framing.STAY,
                PhotoPlan.Elevation.SLIGHTLY_DOWN, PhotoPlan.Side.FRONT_RIGHT, Permissions.DEFAULT);

        PhotographTask task = new PhotographTask(input, scene);
        TaskResult result = runUntilFinished(task, scene, 60);

        assertEquals(TaskResult.Status.DONE, result.status());
        PhotoDetails details = assertInstanceOf(PhotoDetails.class, result.details());
        assertEquals("vehicle", details.cameraUsed());
        assertFalse(details.menuIncluded());
        assertEquals(scene.savedPath.toString(), details.savedPath());
        assertEquals(CameraPerspective.FIRST_PERSON, scene.activePerspective, "拍完必须立即还原原视角");
        assertTrue(scene.restoredCount >= 1);
        assertTrue(scene.headLetGoCount >= 1);
    }

    @Test
    void opensTargetContainerMenuCapturesWithMenuAndClosesMenuAfterward() {
        FakePhotoScene scene = new FakePhotoScene();
        scene.resolvedSubject = PhotoTarget.ofBlock("b3", new BlockPos(2, 64, 0));
        PhotoInput input = new PhotoInput(
                new Target.Seen("b3"), true, PhotoPlan.CameraChoice.AUTO, PhotoPlan.Framing.AUTO,
                null, null, Permissions.DEFAULT);

        PhotographTask task = new PhotographTask(input, scene);
        TaskResult result = runUntilFinished(task, scene, 60);

        assertEquals(TaskResult.Status.DONE, result.status());
        PhotoDetails details = assertInstanceOf(PhotoDetails.class, result.details());
        assertTrue(details.menuIncluded());
        assertEquals("b3", details.targetLabel());
        assertTrue(scene.menuOpened);
        assertTrue(scene.menuClosedGracefully);
        assertFalse(scene.screenOpen);
    }

    @Test
    void restoresPerspectiveAndAbandonsMenuWhenCancelledMidFlight() {
        FakePhotoScene scene = new FakePhotoScene();
        scene.resolvedSubject = PhotoTarget.ofBlock("b9", new BlockPos(2, 64, 0));
        scene.autoCompleteFrame = false;
        PhotoInput input = new PhotoInput(
                new Target.Seen("b9"), true, PhotoPlan.CameraChoice.THIRD_PERSON_BACK, PhotoPlan.Framing.STAY,
                null, null, Permissions.DEFAULT);

        PhotographTask task = new PhotographTask(input, scene);
        FakeTick tick = new FakeTick();
        task.start(tick);
        for (int i = 0; i < 12; i++) {
            tick.tick++;
            task.tick(tick);
        }
        assertEquals(CameraPerspective.THIRD_PERSON_BACK, scene.activePerspective);
        assertTrue(scene.screenOpen);

        TaskResult cancelled = task.close(CloseReason.CANCELLED);
        assertEquals(TaskResult.Status.CANCELLED, cancelled.status());
        assertEquals(CameraPerspective.FIRST_PERSON, scene.activePerspective, "中途取消必须还原原视角");
        assertTrue(scene.menuAbandoned, "中途取消必须放弃并关闭自开的容器界面");
        assertTrue(scene.frameCancelled, "中途取消必须撤回挂起的取帧请求");
    }

    @Test
    void fallsBackToStayAndRetriesCaptureCooldownWhenRepositionFails() {
        FakePhotoScene scene = new FakePhotoScene();
        scene.resolvedSubject = PhotoTarget.ofBox("大房子",
                new PhotoTarget.Bounds(0, 64, 0, 20, 74, 20), true);
        scene.repositionFails = true;
        scene.cooldownRefusals = 2;
        PhotoInput input = new PhotoInput(
                new Target.Landmark("大房子"), false, PhotoPlan.CameraChoice.FIRST_PERSON, PhotoPlan.Framing.WHOLE,
                null, null, Permissions.DEFAULT);

        PhotographTask task = new PhotographTask(input, scene);
        TaskResult result = runUntilFinished(task, scene, 80);

        assertEquals(TaskResult.Status.DONE, result.status());
        assertFalse(result.attempts().isEmpty(), "退步失败改原地拍应记录尝试");
        PhotoDetails details = assertInstanceOf(PhotoDetails.class, result.details());
        assertEquals("whole", details.framed());
    }

    @Test
    void refusesWhenUnsupportedOrHumanTookOver() {
        FakePhotoScene unsupported = new FakePhotoScene();
        unsupported.supported = false;
        TaskResult first = runUntilFinished(new PhotographTask(
                new PhotoInput(new Target.Here(), false, PhotoPlan.CameraChoice.AUTO, PhotoPlan.Framing.STAY,
                        null, null, Permissions.DEFAULT), unsupported), unsupported, 10);
        assertEquals(TaskResult.Status.FAILED, first.status());
        assertEquals(Problem.Kind.UNSUPPORTED, first.problem().kind());

        FakePhotoScene manual = new FakePhotoScene();
        manual.humanControl = true;
        TaskResult second = runUntilFinished(new PhotographTask(
                new PhotoInput(new Target.Here(), false, PhotoPlan.CameraChoice.AUTO, PhotoPlan.Framing.STAY,
                        null, null, Permissions.DEFAULT), manual), manual, 10);
        assertEquals(TaskResult.Status.FAILED, second.status());
        assertEquals(Problem.Kind.WRONG_TIME, second.problem().kind());
    }

    private static TaskResult runUntilFinished(PhotographTask task, FakePhotoScene scene, int maxTicks) {
        FakeTick tick = new FakeTick();
        task.start(tick);
        for (int i = 0; i < maxTicks; i++) {
            tick.tick++;
            if (scene.autoCompleteFrame && scene.pending != null && !scene.pending.isDone()) {
                scene.pending.complete(scene.makePicture(scene.lastRequestedWithMenu));
            }
            TickResult step = task.tick(tick);
            if (step instanceof TickResult.Finished finished) {
                return finished.result();
            }
        }
        throw new AssertionError("拍照任务超过 " + maxTicks + " 刻仍未结束");
    }

    private static final class FakeTick implements TickContext {
        long tick;

        @Override public long gameTick() {
            return tick;
        }

        @Override public PlayerContext player() {
            return null;
        }
    }

    /** 拍照现场替身：追踪视角快照与还原、转头、开/关界面、走位和取帧请求。 */
    private static final class FakePhotoScene implements PhotoScene {
        boolean supported = true;
        boolean humanControl;
        boolean riding;
        boolean screenOpen;
        boolean vehicleCameraReady;
        boolean repositionFails;
        boolean autoCompleteFrame = true;
        int cooldownRefusals;

        CameraPerspective activePerspective = CameraPerspective.FIRST_PERSON;
        CameraPerspective savedPerspective;
        PhotoTarget resolvedSubject;
        Path savedPath = Path.of("screenshots", "maicraft", "photo-test.jpg");

        int restoredCount;
        int headLetGoCount;
        boolean menuOpened;
        boolean menuClosedGracefully;
        boolean menuAbandoned;
        boolean frameCancelled;
        boolean lastRequestedWithMenu;
        CompletableFuture<CameraPicture> pending;
        float yaw;
        float pitch;

        @Override public boolean captureSupported() {
            return supported;
        }

        @Override public boolean humanTookOver(TickContext context) {
            return humanControl;
        }

        @Override public boolean riding(TickContext context) {
            return riding;
        }

        @Override public boolean hasOpenScreen(TickContext context) {
            return screenOpen;
        }

        @Override public boolean vehicleCameraAvailable(TickContext context) {
            return vehicleCameraReady;
        }

        @Override public CameraPerspective currentPerspective() {
            return activePerspective;
        }

        @Override public Resolution resolveTarget(TickContext context, Target target) {
            if (resolvedSubject != null) return new Resolution.Found(resolvedSubject);
            if (target == null || target instanceof Target.Here) return new Resolution.None();
            return new Resolution.Missing(Problem.of(Problem.Kind.NOT_FOUND, "找不到目标", null));
        }

        @Override public MenuOpening openMenu(PhotoTarget subject, Permissions permissions) {
            return new FakeMenuOpening();
        }

        @Override public Action walkToSpot(BlockPos spot, Permissions permissions) {
            return new Action() {
                @Override public ActionStatus tick(TickContext context) {
                    return repositionFails
                            ? ActionStatus.failed(Problem.of(Problem.Kind.UNREACHABLE, "后面是悬崖退不动", null))
                            : ActionStatus.done();
                }

                @Override public String describe() {
                    return "挪到取景站位";
                }
            };
        }

        @Override public double eyeX(TickContext context) { return 0; }
        @Override public double eyeY(TickContext context) { return 65.62; }
        @Override public double eyeZ(TickContext context) { return 0; }
        @Override public double playerX(TickContext context) { return 0; }
        @Override public double playerY(TickContext context) { return 64; }
        @Override public double playerZ(TickContext context) { return 0; }
        @Override public float baseYaw(TickContext context) { return yaw; }
        @Override public float basePitch(TickContext context) { return pitch; }

        @Override public TurnsHead head(TickContext context) {
            return new TurnsHead() {
                @Override public float yaw() { return yaw; }
                @Override public float pitch() { return pitch; }
                @Override public float standingYaw() { return yaw; }
                @Override public void hold() {}
                @Override public void letGo() { headLetGoCount++; }
                @Override public void turnToward(float targetYaw, float targetPitch) {
                    yaw = targetYaw;
                    pitch = targetPitch;
                }
            };
        }

        @Override public void snapshotPerspective() {
            savedPerspective = activePerspective;
        }

        @Override public boolean applyPerspective(PhotoPlan.CameraDecision decision) {
            if (decision.perspective() == CameraPerspective.VEHICLE && !vehicleCameraReady) return false;
            activePerspective = decision.perspective();
            return true;
        }

        @Override public void restorePerspective() {
            if (savedPerspective != null) {
                activePerspective = savedPerspective;
                savedPerspective = null;
                restoredCount++;
            }
        }

        @Override public long nowNanos() {
            return 10_000_000_000L;
        }

        @Override public CameraPictures.Asked requestFrame(boolean withMenu, long nowNanos) {
            if (cooldownRefusals > 0) {
                cooldownRefusals--;
                return new CameraPictures.Asked.TooSoon(100);
            }
            lastRequestedWithMenu = withMenu;
            pending = new CompletableFuture<>();
            return new CameraPictures.Asked.Accepted(pending);
        }

        @Override public void cancelFrame(CompletableFuture<CameraPicture> future) {
            if (future != null) {
                future.cancel(false);
                frameCancelled = true;
            }
        }

        @Override public String evaluateFraming(TickContext context, CameraPicture picture, PhotoTarget subject) {
            return subject == null ? null : "whole";
        }

        @Override public SavedFile savePhoto(CameraPicture picture) {
            return new SavedFile.Ok(savedPath);
        }

        CameraPicture makePicture(boolean withMenu) {
            return new CameraPicture(160, 90, new int[160 * 90], 0, 65, 0,
                    new Quaternionf(), new Matrix4f().identity(),
                    activePerspective == CameraPerspective.FIRST_PERSON, withMenu);
        }

        private final class FakeMenuOpening implements MenuOpening {
            private OpenedMenu opened;

            @Override public Optional<OpenedMenu> opened() {
                return Optional.ofNullable(opened);
            }

            @Override public ActionStatus tick(TickContext context) {
                menuOpened = true;
                screenOpen = true;
                opened = new FakeOpenedMenu();
                return ActionStatus.done();
            }

            @Override public String describe() {
                return "打开测试容器界面";
            }
        }

        private final class FakeOpenedMenu implements OpenedMenu {
            @Override public Optional<MenuContent.Reading> reading() { return Optional.empty(); }
            @Override public boolean busy() { return false; }
            @Override public boolean cursorEmpty() { return true; }
            @Override public SlotSnapshot cursor() { return SlotSnapshot.empty(); }
            @Override public boolean quickMove(int slotId) { return false; }
            @Override public boolean click(int slotId, int button) { return false; }
            @Override public void noteCursorTakenFrom(int slotId) {}

            @Override public Action closing() {
                return new Action() {
                    @Override public ActionStatus tick(TickContext context) {
                        screenOpen = false;
                        menuClosedGracefully = true;
                        return ActionStatus.done();
                    }

                    @Override public String describe() {
                        return "关闭测试容器界面";
                    }
                };
            }

            @Override public void abandon() {
                screenOpen = false;
                menuAbandoned = true;
            }
        }
    }
}
