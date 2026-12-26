// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.experience;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * 角色推进刻的统一归属：同一身体同一推进序号只归属一次，最深层的实际执行者记独占刻，
 * 祖先动作各记一次包含刻。暂停、换任务或并行加工不走同一条推进时由调用方停止提交或另记并行窗口。
 */
public final class WorkClock {
    private long lastSerial = -1;
    private final Map<String, Long> exclusive = new LinkedHashMap<>();
    private final Map<String, Long> included = new LinkedHashMap<>();
    private final Map<String, Long> parallel = new LinkedHashMap<>();

    /**
     * 记录一次真实身体推进。栈从最外层动作到最深实际执行者，不能重复编号，推进序号必须严格递增。
     */
    public void advance(long serial, String... stack) {
        verify(serial, stack);
        for (String id : stack) included.merge(id, 1L, Long::sum);
        exclusive.merge(stack[stack.length - 1], 1L, Long::sum);
    }

    /**
     * 记录一次没有独占执行者的真实推进：例如本刻只有外层在等原版确认，内层没有实际动手。
     * 祖先各记一次包含刻，不把这一层当成某次尝试的独占刻。
     */
    public void include(long serial, String... stack) {
        verify(serial, stack);
        for (String id : stack) included.merge(id, 1L, Long::sum);
    }

    private void verify(long serial, String[] stack) {
        if (serial <= lastSerial || stack == null || stack.length == 0) {
            throw new IllegalArgumentException("同一身体每刻只能归属一次");
        }
        if (Set.of(stack).size() != stack.length) {
            throw new IllegalArgumentException("推进栈不能重复同一尝试");
        }
        for (String id : stack) {
            if (id == null || id.isBlank()) throw new IllegalArgumentException("推进栈缺少尝试编号");
        }
        lastSerial = serial;
    }

    /** 记一段无人值守或与身体无关的并行窗口，不推进身体归属序号。 */
    public void parallel(String attemptId, long ticks) {
        if (attemptId == null || attemptId.isBlank() || ticks < 0) {
            throw new IllegalArgumentException("并行窗口无效");
        }
        if (ticks > 0) parallel.merge(attemptId, ticks, Long::sum);
    }

    /** 尝试已经结清，持久化读数由经验窗口留存，计时表不再持有这一趟的编号。 */
    void release(String attemptId) {
        exclusive.remove(attemptId);
        included.remove(attemptId);
        parallel.remove(attemptId);
    }

    public long exclusive(String attemptId) {
        return exclusive.getOrDefault(attemptId, 0L);
    }

    public long included(String attemptId) {
        return included.getOrDefault(attemptId, 0L);
    }

    public long parallel(String attemptId) {
        return parallel.getOrDefault(attemptId, 0L);
    }
}
