// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.machine;

import java.util.List;

import org.maiwithu.maicraft.kernel.result.ResultDetails;

/**
 * 从机器里取东西的结果细节：拿进背包几件、过程中值得知道的事（要的没拿够、点不中的那几下、
 * 看一眼时机器槽里原有几件）。
 *
 * @param taken 拿进背包几件（按背包前后清点）
 * @param notes 一句一条的说明
 */
record MachineTakeDetails(int taken, List<String> notes) implements ResultDetails {

    MachineTakeDetails {
        notes = List.copyOf(notes);
    }
}
