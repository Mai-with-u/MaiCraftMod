// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.world;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;
import java.util.function.ToLongFunction;

/**
 * 每刻缓存：按刻复核的键值缓存骨架——本刻开一遍清扫（换世界或刻号倒退整表清空，
 * 上一刻整刻没再问到的条目撤下），档期内沿用结论，没算过或到期的当刻重算并记回。
 *
 * <p>方块看得见结论表与实体观察静态面缓存共用这一份：两处要的都是"静止时复用、
 * 到期现算、离开视野就忘"的同一套规矩，只在键、值与到期刻怎么散开上不同。
 * 到期重算延后且限预算的实体看得见结论表不在这里：它问的时候沿用旧结论、把重算
 * 排进候选队列按预算分刻做，是另一套推进方式。
 *
 * @param <K> 条目的键
 * @param <V> 缓存的结论或观察面
 */
public final class PerTickCache<K, V> {

    private final Map<K, Entry<V>> entries = new HashMap<>();
    /** 上一次开清扫所在的世界与刻：同一刻的后续查询沿用已开的清扫，不把同刻条目当过期。 */
    private Object lastWorld;
    private long lastTick = Long.MIN_VALUE;
    private long sweepSeq;

    /**
     * 开新一刻的清扫：换世界或刻号倒退时整表清空，上一刻整刻没再问到的条目撤下。
     * 同一刻重复调用沿用已开的清扫。
     *
     * @param world 世界对象，只按引用比较认"换世界了"；可为 null（离线测试）
     */
    public void beginTick(Object world, long gameTick) {
        if (lastWorld == world && gameTick == lastTick) return;
        if (lastWorld != world || gameTick < lastTick) {
            entries.clear();
            lastWorld = world;
        }
        // 上一刻整刻没再问到的条目撤下：东西走了、格子没了，结论不再留着占地方。
        entries.values().removeIf(entry -> entry.sweepSeq < sweepSeq);
        sweepSeq++;
        lastTick = gameTick;
    }

    /** 整表清空：眼位明显挪动这类"全部结论作废"的变化由调用方自己判断后调它。 */
    public void clear() {
        entries.clear();
    }

    /**
     * 读一条：档期内沿用表内结论，没算过或到期的当刻重算并记回——第一次问得到的也是当刻的结论。
     * 必须在 {@link #beginTick} 之后调。
     *
     * @param rebuild 当刻重算：给键，造出值
     * @param dueAt 下次到期重算的刻，从值上读：错峰怎么散由调用方随值决定
     */
    public V refreshed(K key, long gameTick, Supplier<V> rebuild, ToLongFunction<V> dueAt) {
        Entry<V> cached = entries.get(key);
        if (cached != null && gameTick < cached.dueTick) {
            cached.sweepSeq = sweepSeq;
            return cached.value;
        }
        V value = rebuild.get();
        entries.put(key, new Entry<>(value, dueAt.applyAsLong(value), sweepSeq));
        return value;
    }

    int cachedCount() {
        return entries.size();
    }

    /** 一条缓存：值、下次到期重算的刻与本刻的清扫标记。 */
    private static final class Entry<V> {
        final V value;
        final long dueTick;
        long sweepSeq;

        Entry(V value, long dueTick, long sweepSeq) {
            this.value = value;
            this.dueTick = dueTick;
            this.sweepSeq = sweepSeq;
        }
    }
}
