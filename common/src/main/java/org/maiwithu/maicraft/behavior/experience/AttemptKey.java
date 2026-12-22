// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.experience;

/**
 * 一次动作经验的硬匹配键与软区域：维度、任务语义、做法和装备能力必须一致，
 * 区域只在同一世界、同一角色已经分库之后作为相近情形的折扣条件。
 */
public record AttemptKey(String dimension, String task, String method, String equipment, String area) {

    public AttemptKey {
        dimension = required(dimension, "维度");
        task = required(task, "任务语义");
        method = required(method, "做法");
        equipment = required(equipment, "装备能力");
        area = area == null ? "" : area.strip();
    }

    /** 前四项相同才允许互相参考；区域由预测时按相似度单独加权。 */
    public boolean compatible(AttemptKey other) {
        return dimension.equals(other.dimension) && task.equals(other.task)
                && method.equals(other.method) && equipment.equals(other.equipment);
    }

    private static String required(String value, String what) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException("缺少" + what);
        return value.strip();
    }
}
