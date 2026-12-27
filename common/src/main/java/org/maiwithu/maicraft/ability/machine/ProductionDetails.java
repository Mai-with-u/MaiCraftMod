// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.machine;

import java.util.List;

import org.maiwithu.maicraft.kernel.result.ResultDetails;
import org.maiwithu.maicraft.kernel.result.TaskResult;

/** 按生产单原顺序交回单机结果，已投料和仍欠的产物分别可查。 */
record ProductionDetails(List<Job> jobs) implements ResultDetails {
    /** 前置任务没完成时保留原因，不冒充这台机器试过了。 */
    record Job(int number, int x, int y, int z, String item, int count, TaskResult.Status status,
               String reason, ResultDetails machine) {}
}
