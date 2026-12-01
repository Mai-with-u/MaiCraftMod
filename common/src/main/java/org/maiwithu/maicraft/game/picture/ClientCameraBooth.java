// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.picture;

import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;

import java.util.concurrent.CompletableFuture;

/**
 * 客户端拍照机位：集中封装对 Minecraft 客户端视角选项、当前界面状态与画面取帧口的读写。
 *
 * <p>把所有 {@code Minecraft} 客户端类型收口在游戏接口层，让拍照能力与任务状态机不直接碰客户端单例。
 * 切视角前先调用 {@link #snapshotPerspective()} 记下原始 {@link CameraType}，拍完或任务中止时
 * 调用 {@link #restorePerspective()} 原样还原（哪怕原始视角是联动模组自定义的视角枚举值）。
 */
public final class ClientCameraBooth {

    private final CameraPictures cameras;
    private CameraType savedType;

    /** @param cameras 渲染取画面观察口；离线测试或无客户端渲染时传 null */
    public ClientCameraBooth(CameraPictures cameras) {
        this.cameras = cameras;
    }

    /** 当前运行环境是否接上了真实的画面取帧通道。 */
    public boolean available() {
        return cameras != null;
    }

    /** 记下此刻客户端正在使用的视角枚举，供拍完或意外中断时原样还原。 */
    public void snapshotPerspective() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft != null && minecraft.options != null) {
            savedType = minecraft.options.getCameraType();
        }
    }

    /** 读取此刻客户端所处的原版视角档位；非原版枚举（如载具视角）统一归为 {@link CameraPerspective#VEHICLE}。 */
    public CameraPerspective currentPerspective() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.options == null) return CameraPerspective.FIRST_PERSON;
        CameraType current = minecraft.options.getCameraType();
        if (current == CameraType.FIRST_PERSON) return CameraPerspective.FIRST_PERSON;
        if (current == CameraType.THIRD_PERSON_BACK) return CameraPerspective.THIRD_PERSON_BACK;
        if (current == CameraType.THIRD_PERSON_FRONT) return CameraPerspective.THIRD_PERSON_FRONT;
        return CameraPerspective.VEHICLE;
    }

    /**
     * 切换到原版三档视角之一；载具专属视角由联动模组的载具镜头负责切换。
     *
     * @return 成功应用返回真；当前不在客户端或选项未就绪返回假
     */
    public boolean applyVanillaPerspective(CameraPerspective perspective) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.options == null) return false;
        CameraType target = switch (perspective) {
            case FIRST_PERSON -> CameraType.FIRST_PERSON;
            case THIRD_PERSON_BACK -> CameraType.THIRD_PERSON_BACK;
            case THIRD_PERSON_FRONT -> CameraType.THIRD_PERSON_FRONT;
            case VEHICLE -> null;
        };
        if (target == null) return false;
        minecraft.options.setCameraType(target);
        return true;
    }

    /** 还原 {@link #snapshotPerspective()} 记下的原视角；没有快照或客户端未就绪时安全空转。 */
    public void restorePerspective() {
        if (savedType == null) return;
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft != null && minecraft.options != null) {
            minecraft.options.setCameraType(savedType);
        }
        savedType = null;
    }

    /** 当前屏幕是否正开着任何游戏界面（如箱子、终端、背包等）。 */
    public boolean hasOpenScreen() {
        Minecraft minecraft = Minecraft.getInstance();
        return minecraft != null && minecraft.screen != null;
    }

    /** 向渲染层请求拍下一帧；未接通取帧口时返回 null。 */
    public CameraPictures.Asked requestCapture(boolean withMenu, long nowNanos) {
        if (cameras == null) return null;
        return cameras.request(withMenu, nowNanos);
    }

    /** 取消仍在等待渲染的取帧请求，避免卡住后续拍图。 */
    public void cancelCapture(CompletableFuture<CameraPicture> pending) {
        if (cameras != null && pending != null) {
            cameras.giveUp(pending);
        }
    }
}
