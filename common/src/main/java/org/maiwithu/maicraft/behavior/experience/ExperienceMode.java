// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.experience;

import java.util.Locale;

/** 扩展经验系统的运行档位：关闭、只观察不参与排序、正式参与已获准候选的排序。 */
public enum ExperienceMode {
    /** 不记录、不预测，所有领域保持原行为。 */
    OFF,
    /** 记录确认过的尝试并可影子预测，但不改变实际选择。 */
    OBSERVE,
    /** 记录并让预测参与已获准候选的排序。 */
    APPLY;

    /** 是否记录新尝试。 */
    public boolean observes() {
        return this != OFF;
    }

    /** 是否允许用经验改变实际选择。 */
    public boolean applies() {
        return this == APPLY;
    }

    /** 读取配置里的档位名，不认识的值按保守的关闭处理并报错给调用方。 */
    public static ExperienceMode parse(String value) {
        if (value == null || value.isBlank()) return APPLY;
        return switch (value.strip().toLowerCase(Locale.ROOT)) {
            case "off" -> OFF;
            case "observe" -> OBSERVE;
            case "apply" -> APPLY;
            default -> throw new IllegalArgumentException("未知经验档位：" + value);
        };
    }
}
