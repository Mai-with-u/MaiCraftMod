// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.photograph;

import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;

import net.minecraft.core.BlockPos;

import org.maiwithu.maicraft.behavior.menu.MenuOpening;
import org.maiwithu.maicraft.behavior.menu.OpenedMenu;
import org.maiwithu.maicraft.behavior.perception.looking.Aim;
import org.maiwithu.maicraft.behavior.perception.looking.TurnsHead;
import org.maiwithu.maicraft.game.picture.CameraPerspective;
import org.maiwithu.maicraft.game.picture.CameraPicture;
import org.maiwithu.maicraft.game.picture.CameraPictures;
import org.maiwithu.maicraft.kernel.progress.ProgressTracker;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.ResultDetails;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.Interruptibility;
import org.maiwithu.maicraft.kernel.task.Next;
import org.maiwithu.maicraft.kernel.task.PhasedTask;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 拍照任务：确认取景条件 → 必要时打开目标界面或走位退步 → 快速切入镜头并转向构图 →
 * 等待数刻渲染稳定后拍下干净帧 → 立即还原原视角与关闭自开界面 → 原子落盘并返回结果。
 *
 * <p>通过全程挂在手上的收尾守护动作（{@link CleanupGuard}），确保无论正常拍完、失败、被生存需求打断、
 * 被取消还是角色离开世界，视角都能无条件还原，自己打开的容器界面也不会残留挂在屏幕上。
 */
final class PhotographTask extends PhasedTask<PhotographTask.Phase> {

    /** 准备 → 开界面 → 挪站位 → 切镜头并构图 → 拍帧落盘 → 关界面。 */
    enum Phase { PREPARE, OPEN_MENU, REPOSITION, AIM, CAPTURE, CLOSE_MENU }

    /** 转向允许误差（度）。 */
    static final float AIM_TOLERANCE_DEGREES = 3.0f;
    /** 最多花多少刻等镜头转到位（1.25 秒）：转不到位也按当前角度拍，不死等。 */
    static final int MAX_AIM_TICKS = 25;
    /** 切进第三人称或载具视角后等待几刻让相机缩放插值落稳（Sable 每刻插值 0.725，4 刻已达 99.4%）。 */
    static final int SWITCH_SETTLE_TICKS = 4;
    /** 未切视角时等待一帧稳定（刻）。 */
    static final int SAME_VIEW_SETTLE_TICKS = 1;
    /** 等上一张拍图冷却或占用腾出的最长刻数（1.5 秒）。 */
    static final int MAX_COOLDOWN_TICKS = 30;
    /** 发出取图请求后等渲染线程出帧的最长刻数（2 秒）。 */
    static final int MAX_FRAME_WAIT_TICKS = 40;

    private final PhotoInput input;
    private final PhotoScene scene;
    private final CleanupGuard cleanupGuard = new CleanupGuard();

    private PhotoTarget subject;
    private MenuOpening menuOpening;
    private OpenedMenu openedMenu;
    private BlockPos repositionSpot;
    private PhotoPlan.CameraDecision cameraDecision;
    private boolean switchedPerspective;
    private Aim desiredAim;
    private TurnsHead heldHead;
    private int aimTicks;
    private int settleTicks;
    private int cooldownTicks;
    private int frameWaitTicks;
    private CompletableFuture<CameraPicture> pendingFrame;

    // 拍完落盘后的事实，用于构造 TaskResult 与 PhotoDetails。
    private Path savedPath;
    private int savedWidth;
    private int savedHeight;
    private String framed;
    private boolean menuIncluded;

    PhotographTask(PhotoInput input, PhotoScene scene) {
        super("拍照", Phase.PREPARE, new ProgressTracker(240, 480));
        this.input = Objects.requireNonNull(input, "input");
        this.scene = Objects.requireNonNull(scene, "scene");
    }

    @Override protected Action enter(Phase phase) {
        return switch (phase) {
            case OPEN_MENU -> menuOpening;
            case REPOSITION -> scene.walkToSpot(repositionSpot, input.permissions());
            case CLOSE_MENU -> openedMenu == null ? null : openedMenu.closing();
            default -> null;
        };
    }

    // 清理守护动作必须横跨整个任务生命周期，任何换阶段都不提前放手。
    @Override protected boolean carriesInto(Phase nextPhase, Action hand) {
        return hand == cleanupGuard;
    }

    @Override protected Next<Phase> tick(Phase phase, TickContext context) {
        return switch (phase) {
            case PREPARE -> prepare(context);
            case OPEN_MENU -> tickOpenMenu(context);
            case REPOSITION -> tickReposition(context);
            case AIM -> tickAim(context);
            case CAPTURE -> tickCapture(context);
            case CLOSE_MENU -> tickCloseMenu(context);
        };
    }

    private Next<Phase> prepare(TickContext context) {
        if (!scene.captureSupported()) {
            return Next.fail(Problem.of(Problem.Kind.UNSUPPORTED,
                    "当前运行环境没有接上客户端画面取帧通道（纯服务端或无画面模式无法拍照）", null));
        }
        if (scene.humanTookOver(context)) {
            return Next.fail(Problem.of(Problem.Kind.WRONG_TIME,
                    "玩家正按 F8 手动操作角色，拍照不抢夺视角控制权", "等交回控制权后再拍"));
        }
        hold(cleanupGuard);
        PhotoScene.Resolution resolved = scene.resolveTarget(context, input.target());
        if (resolved instanceof PhotoScene.Resolution.Missing missing) {
            return Next.fail(missing.problem());
        }
        subject = resolved instanceof PhotoScene.Resolution.Found found ? found.subject() : null;
        recordProgress("已定位拍摄目标");
        // 指定了可打开界面的容器/生物且要求连同界面一起拍，先走近点开其界面。
        if (input.withMenu() && subject != null) {
            menuOpening = scene.openMenu(subject, input.permissions());
            if (menuOpening == null) {
                return Next.fail(Problem.of(Problem.Kind.NOT_POSSIBLE_HERE,
                        "拍摄目标「" + subject.label() + "」不是可打开界面的容器或储物生物",
                        "去掉 with_menu=true，或指向具体的箱子、机器等容器"));
            }
            return Next.go(Phase.OPEN_MENU, "先走近打开目标界面");
        }
        return decideRepositionOrAim(context);
    }

    private Next<Phase> tickOpenMenu(TickContext context) {
        return runActionThen(context, () -> {
            openedMenu = menuOpening.opened().orElse(null);
            if (openedMenu == null) {
                return Next.fail(Problem.of(Problem.Kind.STUCK, "容器界面打开后未能同步完成", null));
            }
            recordProgress("已打开目标界面");
            return Next.go(Phase.AIM, "准备连同界面拍摄");
        });
    }

    private Next<Phase> decideRepositionOrAim(TickContext context) {
        boolean riding = scene.riding(context);
        if (PhotoPlan.shouldReposition(subject, input.framing(), riding, input.withMenu())) {
            repositionSpot = PhotoPlan.repositionGoal(
                    scene.playerX(context), scene.playerY(context), scene.playerZ(context),
                    subject, input.framing(), input.side());
            if (repositionSpot != null) {
                return Next.go(Phase.REPOSITION, "挪动到更合适的构图距离");
            }
        }
        return Next.go(Phase.AIM, "直接进入构图与视角切换");
    }

    private Next<Phase> tickReposition(TickContext context) {
        ActionStatus status = runAction(context);
        if (status instanceof ActionStatus.Running) return Next.stay();
        if (status instanceof ActionStatus.Failed failed) {
            // 地形受限退不动时不让整次拍照直接泡汤，记一条尝试后在当前位置继续构图拍摄。
            recordAttempt("挪动构图站位", failed.problem().message() + "；改为原地拍摄");
        }
        return Next.go(Phase.AIM, "站位已就绪，开始构图");
    }

    private Next<Phase> tickAim(TickContext context) {
        if (cameraDecision == null) {
            enterAim(context);
        }
        // 开着界面时原版会锁住玩家视角转头，直接等数刻渲染稳定即可拍整帧。
        boolean screenLocksLook = input.withMenu() && scene.hasOpenScreen(context);
        if (!screenLocksLook && desiredAim != null) {
            TurnsHead head = scene.head(context);
            if (head != null) {
                if (heldHead == null) {
                    head.hold();
                    heldHead = head;
                }
                head.turnToward(desiredAim.yaw(), desiredAim.pitch());
                aimTicks++;
                boolean reached = PhotoPlan.aimReached(head.yaw(), head.pitch(), desiredAim, AIM_TOLERANCE_DEGREES);
                if (!reached && aimTicks < MAX_AIM_TICKS) {
                    return Next.stay();
                }
            }
        }
        int neededSettle = switchedPerspective ? SWITCH_SETTLE_TICKS : SAME_VIEW_SETTLE_TICKS;
        if (++settleTicks < neededSettle) {
            return Next.stay();
        }
        recordProgress("视角与构图已稳定");
        return Next.go(Phase.CAPTURE, "视角已稳，开始拍帧");
    }

    // 首次进入 AIM 或暂停恢复后重新按当下状态快切视角并计算目标朝向。
    private void enterAim(TickContext context) {
        boolean riding = scene.riding(context);
        boolean vehicleReady = scene.vehicleCameraAvailable(context);
        boolean angleOverride = input.side() != null || input.elevation() != null;
        cameraDecision = PhotoPlan.resolveCamera(input.camera(), input.withMenu(), riding, vehicleReady, angleOverride);
        CameraPerspective before = scene.currentPerspective();
        scene.snapshotPerspective();
        if (cameraDecision.perspective() != before || cameraDecision.perspective() == CameraPerspective.VEHICLE) {
            boolean applied = scene.applyPerspective(cameraDecision);
            if (!applied && cameraDecision.perspective() == CameraPerspective.VEHICLE) {
                cameraDecision = new PhotoPlan.CameraDecision(
                        CameraPerspective.THIRD_PERSON_BACK, false, "载具镜头切换未生效，已退回第三人称后背视角");
                applied = scene.applyPerspective(cameraDecision);
            }
            switchedPerspective = applied;
        }
        desiredAim = PhotoPlan.desiredAim(
                scene.eyeX(context), scene.eyeY(context), scene.eyeZ(context),
                scene.baseYaw(context), scene.basePitch(context),
                subject, input.elevation(), input.side());
        aimTicks = 0;
        settleTicks = 0;
    }

    private Next<Phase> tickCapture(TickContext context) {
        if (pendingFrame == null) {
            return submitCapture(context);
        }
        if (!pendingFrame.isDone()) {
            if (++frameWaitTicks > MAX_FRAME_WAIT_TICKS) {
                cleanupGuard.restoreCameraAndHead();
                return Next.fail(Problem.of(Problem.Kind.NOT_POSSIBLE_HERE,
                        "等待游戏渲染新画面超时（窗口可能已最小化）", "把游戏窗口还原后再拍"));
            }
            return Next.stay();
        }
        CameraPicture picture = readCompletedFrame(pendingFrame);
        pendingFrame = null;
        // 取到帧的同一刻立即还原视角与转头，让外部视角闪烁时间压到最短。
        cleanupGuard.restoreCameraAndHead();
        if (picture == null) {
            return Next.fail(Problem.of(Problem.Kind.NOT_POSSIBLE_HERE, "取帧被取消或渲染读取异常，未能获得画面", null));
        }
        PhotoScene.SavedFile saved = scene.savePhoto(picture);
        if (saved instanceof PhotoScene.SavedFile.Failed failed) {
            return Next.fail(Problem.of(Problem.Kind.NOT_POSSIBLE_HERE, failed.reason(), "检查本地磁盘与截图目录权限"));
        }
        savedPath = ((PhotoScene.SavedFile.Ok) saved).path();
        savedWidth = picture.width();
        savedHeight = picture.height();
        menuIncluded = picture.menuIncluded();
        framed = scene.evaluateFraming(context, picture, subject);
        recordProgress("照片已保存");
        if (openedMenu != null) {
            return Next.go(Phase.CLOSE_MENU, "关闭刚才打开的容器界面");
        }
        return finishPhoto();
    }

    private Next<Phase> submitCapture(TickContext context) {
        boolean captureMenu = input.withMenu() && scene.hasOpenScreen(context);
        CameraPictures.Asked asked = scene.requestFrame(captureMenu, scene.nowNanos());
        if (asked instanceof CameraPictures.Asked.Accepted accepted) {
            pendingFrame = accepted.picture();
            frameWaitTicks = 0;
            recordProgress("已提交拍帧请求");
            return Next.stay();
        }
        if (asked == null) {
            return Next.fail(Problem.of(Problem.Kind.UNSUPPORTED, "取帧通道不可用", null));
        }
        if (++cooldownTicks <= MAX_COOLDOWN_TICKS) {
            return Next.stay();
        }
        return Next.fail(Problem.of(Problem.Kind.WRONG_TIME, "画面取帧通道持续繁忙，请稍后再拍", null));
    }

    private static CameraPicture readCompletedFrame(CompletableFuture<CameraPicture> future) {
        if (future.isCancelled()) return null;
        try {
            return future.get();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return null;
        } catch (ExecutionException failure) {
            return null;
        }
    }

    private Next<Phase> tickCloseMenu(TickContext context) {
        ActionStatus status = runAction(context);
        if (status instanceof ActionStatus.Running) return Next.stay();
        if (status instanceof ActionStatus.Failed failed && openedMenu != null) {
            openedMenu.abandon();
            recordAttempt("关闭容器界面", failed.problem().message() + "；已请游戏直接关闭");
        }
        openedMenu = null;
        return finishPhoto();
    }

    private Next<Phase> finishPhoto() {
        String cameraUsed = cameraDecision == null
                ? CameraPerspective.FIRST_PERSON.wireName() : cameraDecision.perspective().wireName();
        StringBuilder summary = new StringBuilder("已拍摄干净截图");
        if (subject != null) summary.append("（目标：").append(subject.label()).append("）");
        summary.append("，视角 ").append(cameraUsed);
        if (menuIncluded) summary.append("（含界面）");
        if (framed != null) summary.append("，入画：").append(framed);
        if (cameraDecision != null && cameraDecision.degradedReason() != null) {
            summary.append("；").append(cameraDecision.degradedReason());
        }
        summary.append("，保存至 ").append(savedPath.getFileName());
        return Next.done(TaskResult.done(summary.toString()));
    }

    @Override protected ResultDetails details() {
        if (savedPath == null) return ResultDetails.NONE;
        String cameraUsed = cameraDecision == null
                ? CameraPerspective.FIRST_PERSON.wireName() : cameraDecision.perspective().wireName();
        String degraded = cameraDecision == null ? null : cameraDecision.degradedReason();
        return new PhotoDetails(
                savedPath.toString(),
                savedWidth,
                savedHeight,
                cameraUsed,
                degraded,
                framed,
                menuIncluded,
                subject == null ? null : subject.label());
    }

    @Override protected String describePhase(Phase value) {
        return switch (value) {
            case PREPARE -> "准备构图";
            case OPEN_MENU -> "打开目标界面";
            case REPOSITION -> "调整站位";
            case AIM -> "切视角与对准镜头";
            case CAPTURE -> "拍帧并保存";
            case CLOSE_MENU -> "关闭界面";
        };
    }

    /**
     * 全程守护动作：在暂停或任何方式结束时无条件还原视角、撤销挂起取帧并关闭任务自己打开的界面。
     * 切视角与拍帧期间上报 {@link Interruptibility#UNSAFE_TO_STOP}，避免非紧急需求在短短数刻内打断拍摄。
     */
    private final class CleanupGuard implements Action {

        void restoreCameraAndHead() {
            if (pendingFrame != null) {
                scene.cancelFrame(pendingFrame);
                pendingFrame = null;
            }
            if (switchedPerspective) {
                scene.restorePerspective();
                switchedPerspective = false;
            }
            if (heldHead != null) {
                heldHead.letGo();
                heldHead = null;
            }
        }

        @Override public ActionStatus tick(TickContext context) {
            return ActionStatus.running();
        }

        @Override public Interruptibility interruptibility(TickContext context) {
            // 仅在真正切进外部视角等待拍帧的极短窗口内暂缓不急的打断，其余阶段照常可中断。
            return switchedPerspective ? Interruptibility.UNSAFE_TO_STOP : Interruptibility.WORKING;
        }

        @Override public void pause() {
            // 遭遇紧急生存需求被迫暂停时，立即先还原原视角，恢复后重新切入并稳定数刻，绝不卡在 F5 视角打怪。
            restoreCameraAndHead();
            cameraDecision = null;
            settleTicks = 0;
        }

        @Override public void close() {
            restoreCameraAndHead();
            if (openedMenu != null) {
                openedMenu.abandon();
                openedMenu = null;
            }
        }

        @Override public String describe() {
            return "视角还原守护";
        }
    }
}
