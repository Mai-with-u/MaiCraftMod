// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.experience;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import org.maiwithu.maicraft.kernel.goal.WorldPosition;

/**
 * 一次已经确认的动作尝试：只记决策时可见的条件、实际推进得到的各项计时、确认损耗和终态。
 * 同一尝试用不可变 ID 幂等合并；失败后进入后继不会改写前一行，剩余缺口写在新现场里。
 */
public record ActionAttempt(
        String id,
        String parentId,
        String chainId,
        AttemptKey key,
        double rawTicks,
        long decisionTick,
        long startedTick,
        long completedTick,
        long activeTicks,
        long includedTicks,
        long elapsedTicks,
        long parallelTicks,
        CostAmount cost,
        AttemptEnd end,
        String failure,
        boolean attributable,
        long observedUntil,
        Map<String, Double> remaining,
        WorldPosition anchor,
        String resumeBand,
        long resumedAt,
        String successor,
        Set<CostPart> unobserved) {

    public ActionAttempt {
        if (id == null || id.isBlank()) throw new IllegalArgumentException("缺少尝试编号");
        parentId = parentId == null ? "" : parentId.strip();
        chainId = chainId == null ? "" : chainId.strip();
        if (key == null) throw new IllegalArgumentException("缺少经验匹配键");
        if (!Double.isFinite(rawTicks) || rawTicks < 0) {
            throw new IllegalArgumentException("原价必须有限且非负；没有报价时记为零");
        }
        if (decisionTick < 0 || startedTick < decisionTick || completedTick < startedTick
                || observedUntil < startedTick) {
            throw new IllegalArgumentException("尝试时间顺序不合法");
        }
        if (activeTicks < 0 || includedTicks < activeTicks || elapsedTicks < 0 || parallelTicks < 0) {
            throw new IllegalArgumentException("计时不能为负，独占刻不能超过包含刻");
        }
        if (cost == null) throw new IllegalArgumentException("缺少已确认代价");
        if (end == null) throw new IllegalArgumentException("缺少尝试终态");
        failure = failure == null ? "" : failure.strip();
        if (resumedAt < -1) throw new IllegalArgumentException("重接刻不能小于 -1");
        Map<String, Double> shortage = new LinkedHashMap<>();
        if (remaining != null) {
            for (Map.Entry<String, Double> entry : remaining.entrySet()) {
                Double count = entry.getValue();
                if (entry.getKey() == null || entry.getKey().isBlank() || count == null
                        || !Double.isFinite(count) || count < 0) {
                    throw new IllegalArgumentException("剩余缺口必须有限且非负");
                }
                if (count > 0) shortage.put(entry.getKey(), count);
            }
        }
        remaining = Collections.unmodifiableMap(shortage);
        resumeBand = resumeBand == null ? "" : resumeBand.strip();
        successor = successor == null ? "" : successor.strip();
        unobserved = unobserved == null ? Set.of() : Set.copyOf(unobserved);
    }

    /** 只有基本字段的尝试，其余恢复与分段时间留空，供离线样例与小图测试构造。 */
    public ActionAttempt(String id, AttemptKey key, double rawTicks, long decisionTick, long startedTick,
                         long completedTick, long activeTicks, CostAmount cost, AttemptEnd end, String failure) {
        this(id, "", "", key, rawTicks, decisionTick, startedTick, completedTick, activeTicks, activeTicks,
                completedTick - startedTick, 0, cost, end, failure, true, completedTick, Map.of(),
                null, "", -1, "", Set.of());
    }

    /** 是否形成可学习的确定结局；取消与未知仍留档但不进训练分布。 */
    public boolean resolved() {
        return end.resolved();
    }

    /** 是否是主动取消或用户改令。 */
    public boolean cancelled() {
        return end == AttemptEnd.CANCELLED;
    }
}
