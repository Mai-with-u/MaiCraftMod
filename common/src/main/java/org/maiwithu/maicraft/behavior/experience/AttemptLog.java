// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.experience;

/** 已确认尝试的本地诊断出口；默认不写，写不进去也不能影响动作本身。 */
@FunctionalInterface
public interface AttemptLog {
    AttemptLog NONE = attempt -> {};

    void write(ActionAttempt attempt);
}
