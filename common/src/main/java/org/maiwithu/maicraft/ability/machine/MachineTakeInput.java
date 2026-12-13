// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.machine;

import java.util.Objects;

import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.goal.Target;
import org.maiwithu.maicraft.kernel.task.TaskInput;

/**
 * 从机器里取东西的任务输入：从哪台机器、拿什么、拿几件。
 *
 * @param target      目标对象：一格机器方块的写法
 * @param item        要拿出什么（具体物品 ID）
 * @param count       要拿几件；机器里现成的不够时拿光现有的并写明
 * @param permissions 这次任务的许可
 */
record MachineTakeInput(Target target, String item, int count, Permissions permissions) implements TaskInput {

    MachineTakeInput {
        Objects.requireNonNull(permissions, "permissions");
        Objects.requireNonNull(item, "item");
        if (count < 1) throw new IllegalArgumentException("要拿几件至少是 1：" + count);
    }

    @Override public String describe() {
        return "从机器里拿 " + count + " 件 " + item + "：" + target;
    }
}
