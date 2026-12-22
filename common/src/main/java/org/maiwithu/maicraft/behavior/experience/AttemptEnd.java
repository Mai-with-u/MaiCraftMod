// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.experience;

/** 一次尝试的确认终态；未知和主动取消不当作失败，也不混进成功样本。 */
public enum AttemptEnd {
    /** 目标达成。 */
    DONE,
    /** 现场受阻，目标没达成。 */
    BLOCKED,
    /** 来源或容器确认没有可取之物。 */
    EMPTY,
    /** 角色死亡，损失独立结算。 */
    DIED,
    /** 主动取消或用户改令，未裁定。 */
    CANCELLED,
    /** 掉线、证据不足或观察截止，未裁定。 */
    UNKNOWN;

    /** 是否已经形成可学习的确定结局。 */
    public boolean resolved() {
        return this != CANCELLED && this != UNKNOWN;
    }

    /** 是否是没有达成的确定失败。 */
    public boolean failed() {
        return resolved() && this != DONE;
    }
}
