// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.photograph;

import java.util.Objects;

import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.goal.Target;
import org.maiwithu.maicraft.kernel.task.TaskInput;

/**
 * 拍照任务的不可变输入：要拍什么目标、是否连界面一起拍、视角档位、构图方式、俯仰、方位与任务许可。
 *
 * @param target      拍摄主体；null 或 Here 表示按当前位置构图拍摄
 * @param withMenu    是否连同界面一起拍（指向容器方块或储物生物时会先走近点开其界面再拍）
 * @param camera      镜头视角档位
 * @param framing     构图走位策略
 * @param elevation   可选语义俯仰档位；为 null 时由目标或当前朝向决定
 * @param side        可选语义机位方位；为 null 时按当前方位
 * @param permissions 本次任务的许可，用于打开容器界面或走近站位时遵守保护规则
 */
record PhotoInput(
        Target target,
        boolean withMenu,
        PhotoPlan.CameraChoice camera,
        PhotoPlan.Framing framing,
        PhotoPlan.Elevation elevation,
        PhotoPlan.Side side,
        Permissions permissions) implements TaskInput {

    PhotoInput {
        camera = camera == null ? PhotoPlan.CameraChoice.AUTO : camera;
        framing = framing == null ? PhotoPlan.Framing.AUTO : framing;
        permissions = Objects.requireNonNullElse(permissions, Permissions.DEFAULT);
    }

    @Override public String describe() {
        StringBuilder text = new StringBuilder("拍摄");
        if (target instanceof Target.Seen seen) text.append(" ").append(seen.id());
        else if (target instanceof Target.Landmark landmark) text.append(" ").append(landmark.name());
        else if (target instanceof Target.Player player) text.append(" ").append(player.name());
        else if (target instanceof Target.Position position) {
            text.append(" (").append(position.x()).append(", ")
                    .append(position.y() == null ? "~" : position.y()).append(", ")
                    .append(position.z()).append(")");
        } else {
            text.append("当前画面");
        }
        if (withMenu) text.append("（连同界面）");
        if (camera != PhotoPlan.CameraChoice.AUTO) text.append(" [").append(camera.wireName()).append("]");
        return text.toString();
    }
}
