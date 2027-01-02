// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.photograph;

import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;

import net.minecraft.core.BlockPos;

import org.maiwithu.maicraft.behavior.menu.MenuOpening;
import org.maiwithu.maicraft.behavior.perception.looking.TurnsHead;
import org.maiwithu.maicraft.game.picture.CameraPerspective;
import org.maiwithu.maicraft.game.picture.CameraPicture;
import org.maiwithu.maicraft.game.picture.CameraPictures;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.goal.Target;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 拍照任务对游戏现场的窄接口：把视角操作、目标解析、开界面、构图走位、取帧与保存隔离在实现后面，
 * 离线测试可直接替换为可控替身，无需启动 Minecraft 客户端。
 */
interface PhotoScene {

    /** 解析目标对象的结果：无具体主体（拍当前画面）、找到主体，或目标缺失/不可用。 */
    sealed interface Resolution {
        /** 拍当前视野，没有特定空间主体。 */
        record None() implements Resolution {}

        /** 定位到了明确主体。 */
        record Found(PhotoTarget subject) implements Resolution {}

        /** 目标无效、不在附近或位于其他维度。 */
        record Missing(Problem problem) implements Resolution {}
    }

    /** 照片写盘结果。 */
    sealed interface SavedFile {
        /** 落盘成功。 */
        record Ok(Path path) implements SavedFile {}

        /** 写盘失败及中文说明。 */
        record Failed(String reason) implements SavedFile {}
    }

    /** 当前运行环境是否接上了真实的画面取帧通道。 */
    boolean captureSupported();

    /** 此刻是不是人类按 F8 接管了角色。 */
    boolean humanTookOver(TickContext context);

    /** 角色此刻是否正乘坐载具或坐骑。 */
    boolean riding(TickContext context);

    /** 当前屏幕上是否已经打开了游戏界面。 */
    boolean hasOpenScreen(TickContext context);

    /** 角色此刻是否正坐在支持专属外视角的物理载具上。 */
    boolean vehicleCameraAvailable(TickContext context);

    /** 当前客户端所处的视角档位。 */
    CameraPerspective currentPerspective();

    /** 解析本次拍照要对准的主体。 */
    Resolution resolveTarget(TickContext context, Target target);

    /** 为支持界面的主体创建打开容器动作；该主体不是可打开容器时返回 null。 */
    MenuOpening openMenu(PhotoTarget subject, Permissions permissions);

    /** 创建纯步行前往选定取景站位的动作（不破坏方块）。 */
    Action walkToSpot(BlockPos spot, Permissions permissions);

    /** 角色眼睛与脚部空间坐标，以及基准朝向。 */
    double eyeX(TickContext context);

    double eyeY(TickContext context);

    double eyeZ(TickContext context);

    double playerX(TickContext context);

    double playerY(TickContext context);

    double playerZ(TickContext context);

    float baseYaw(TickContext context);

    float basePitch(TickContext context);

    /** 当刻的转头控制口；不在世界里时返回 null。 */
    TurnsHead head(TickContext context);

    /** 切视角前记下当前视角快照。 */
    void snapshotPerspective();

    /** 按决策切换视角；载具视角不可用时返回假。 */
    boolean applyPerspective(PhotoPlan.CameraDecision decision);

    /** 还原切视角前记下的原视角。 */
    void restorePerspective();

    /** 当前单调时钟（纳秒），供取帧冷却判断使用。 */
    long nowNanos();

    /** 向渲染层提交一帧取图请求。 */
    CameraPictures.Asked requestFrame(boolean withMenu, long nowNanos);

    /** 撤销仍在等待中的取图请求。 */
    void cancelFrame(CompletableFuture<CameraPicture> pending);

    /** 评估刚拍下的画面中主体的入画情况（whole / partly / hidden / outside；whole 要求主体在画面里足够显眼，远到只剩几个像素时算 partly）；无主体返回 null。 */
    String evaluateFraming(TickContext context, CameraPicture picture, PhotoTarget subject);

    /** 将干净画面编码并原子落盘为本地 JPEG。 */
    SavedFile savePhoto(CameraPicture picture);
}
