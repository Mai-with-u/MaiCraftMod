// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.machine;

import java.util.List;

import net.minecraft.core.BlockPos;

import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.goal.Target;
import org.maiwithu.maicraft.kernel.task.TaskInput;

/** 调用方声明可以独立生产的几件事，共用一份许可，各项等待时限分别起算。 */
record ProductionInput(List<Job> jobs, int maxSeconds, Permissions permissions) implements TaskInput {
    ProductionInput {
        jobs = List.copyOf(jobs);
    }

    /** 同一张单上编号从一开始，前置项在内部按位置记。 */
    record Job(BlockPos cell, String item, int count, int after) {
        MachineRunInput run(String dimension, int seconds, Permissions permissions) {
            Target target = new Target.Position(cell.getX(), cell.getY(), cell.getZ(), dimension);
            return new MachineRunInput(target, item, count, true, seconds, permissions);
        }
    }

    @Override public String describe() {
        return "多机生产，共 " + jobs.size() + " 项";
    }
}
