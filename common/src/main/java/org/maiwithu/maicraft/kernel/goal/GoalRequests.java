// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.kernel.goal;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.LongSupplier;

/** 本次进入世界期间的请求。目标详情可以回收，已经用过的键和撤回决定必须留到离开。 */
public final class GoalRequests {
    /** 请求的实际处置，交接和详情回收在读取时按现状判断。 */
    public enum Disposition { UNKNOWN, WITHDRAWN, REJECTED, ACCEPTED, TRANSFERRED, EXPIRED }

    /** 首次受理和重复读取均指向同一次动作。 */
    public record Acceptance(long id, boolean repeated) {}

    /** 只保存内容摘要和引用，不复制背包、蓝图或结果。 */
    private record Entry(String content, long id, boolean starts, Disposition disposition,
                         long affected, String reason, String playId, MainGoalReplacement current) {}

    /** 换活影响的原目标与新目标分开查，不能把原目标的收尾当作新目标受理。 */
    public long affected(String key) {
        Entry entry = entries.get(key);
        return entry == null ? 0 : entry.affected;
    }

    public String reason(String key) {
        Entry entry = entries.get(key);
        return entry == null ? null : entry.reason;
    }

    private final Map<String, Entry> entries = new HashMap<>();
    private final Map<Long, String> owners = new HashMap<>();

    void clear() {
        entries.clear();
        owners.clear();
    }

    void release(long id) {
        owners.remove(id);
    }

    /** 其他调用方主动控制后，旧请求不再有权叫停。 */
    public void controlled(long id, String owner) {
        if (!Objects.equals(owner, owners.get(id))) release(id);
    }

    /** 同一游戏线程先查重，再执行。拒收也封住原键，不能等角色空闲后偷偷开始。 */
    public Acceptance apply(String key, String content, LongSupplier action, boolean starts,
                            MainGoalReplacement replace) {
        if (key == null) return new Acceptance(action.getAsLong(), false);
        Entry prior = entries.get(key);
        if (prior != null) {
            if (prior.disposition == Disposition.WITHDRAWN) throw invalid("该请求已撤回，未执行");
            if (!content.equals(prior.content)) throw invalid("同一请求键不能改变操作或参数");
            if (prior.playId != null) {
                throw new GoalRunTable.MainGoalConflict(prior.reason, prior.playId, prior.current);
            }
            if (prior.disposition == Disposition.REJECTED) throw invalid(prior.reason);
            return new Acceptance(prior.id, true);
        }
        long id;
        long affected = replace == null ? 0 : replace.goalId();
        try {
            id = action.getAsLong();
        } catch (GoalRunTable.MainGoalConflict conflict) {
            // 记录发生冲突那一刻的编号与修订。后来停稳了也不能重放这次换活。
            long current = conflict.current == null ? 0 : conflict.current.goalId();
            entries.put(key, new Entry(content, 0, false, Disposition.REJECTED, current,
                    conflict.getMessage(), conflict.playId, conflict.current));
            throw conflict;
        } catch (RuntimeException failure) {
            entries.put(key, new Entry(content, 0, false, Disposition.REJECTED, 0, failure.getMessage(), null, null));
            throw failure;
        }
        entries.put(key, new Entry(content, id, starts, Disposition.ACCEPTED, affected, null, null, null));
        if (starts) owners.put(id, key);
        return new Acceptance(id, false);
    }

    /** 目标号不代表控制权。恢复同一目标会换一个启动请求。 */
    public Disposition disposition(String key) {
        Entry entry = entries.get(key);
        if (entry == null) return Disposition.UNKNOWN;
        if (entry.starts && !key.equals(owners.get(entry.id))) return Disposition.TRANSFERRED;
        return entry.disposition;
    }

    public long goalId(String key) {
        Entry entry = entries.get(key);
        return entry == null ? 0 : entry.id;
    }

    /** 收回未到达的动作，或让仍由它启动的目标安全停下。已经提交的效果不反向操作。 */
    public long withdraw(String key, GoalRunTable table) {
        Entry entry = entries.computeIfAbsent(key, ignored -> new Entry(null, 0, false, Disposition.WITHDRAWN, 0, null, null, null));
        if (entry.starts && key.equals(owners.get(entry.id))
                && table.find(entry.id).map(GoalRun::unfinished).orElse(false)
                && table.stoppingFor(entry.id).orElse(null) != GoalWindDown.Ending.CANCEL) {
            table.cancel(entry.id);
        }
        return entry.id;
    }

    private static GoalRunTable.WrongGoalRunState invalid(String message) {
        return new GoalRunTable.WrongGoalRunState(message);
    }
}
