// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.engine;

import java.util.Objects;
import java.util.function.LongSupplier;

/**
 * 一次估算或问价的额度：向一个来源问一次价扣一次；做法排先后时为一样原料问遍各来源一遍，也扣一次；
 * 同时支持可选的墙钟耗时上限，防止极端大标签或深层原料链在预算次数还没扣完前就把渲染线程拖卡。
 * 扣完或超时后再问一律不答，并数下被拒了几回：拿不全的原料价排出来的报价、缺料清单都不作数，由估算说没估完。
 *
 * <p>不传时钟时的构造方法纯按次数数、不按时间量，离线测试可 100% 确定性复现。
 */
final class QuoteBudget {

    private final int limit;
    private final LongSupplier nanoClock;
    private final long maxNanos;
    private final long startNanos;
    private int used;
    private int ingredientAsks;
    private int refused;

    QuoteBudget(int limit) {
        this(limit, () -> 0L, Long.MAX_VALUE);
    }

    QuoteBudget(int limit, LongSupplier nanoClock, long maxNanos) {
        this.limit = limit;
        this.nanoClock = Objects.requireNonNull(nanoClock, "nanoClock");
        this.maxNanos = maxNanos;
        this.startNanos = nanoClock.getAsLong();
    }

    /** 向一个来源问一次价：还有额度且未超过耗时上限就扣一次答应，否则数一回被拒。 */
    boolean takeQuote() {
        return take();
    }

    /** 排做法时为一样原料问遍各来源一遍：同样扣一次，另记一笔，日志里分得清是哪种问价多。 */
    boolean takeIngredientAsk() {
        if (!take()) return false;
        ingredientAsks++;
        return true;
    }

    private boolean take() {
        if (used >= limit || timeExpired()) {
            refused++;
            return false;
        }
        used++;
        return true;
    }

    /** 墙钟耗时是否已超出本次预算上限。 */
    private boolean timeExpired() {
        return maxNanos < Long.MAX_VALUE && nanoClock.getAsLong() - startNanos >= maxNanos;
    }

    /** 已经扣了几次。 */
    int used() {
        return used;
    }

    /** 扣的里面有几次是排做法时问原料价。 */
    int ingredientAsks() {
        return ingredientAsks;
    }

    /** 额度用完或超时后被拒了几回：前后一比，就知道中间那次报价、那次列缺料有没有拿到不全的原料价。 */
    int refused() {
        return refused;
    }

    /** 来源检测到额度耗尽主动提前止损时同步记一笔拒绝，确保上层估算与缓存感知到本次结果不完整。 */
    void markRefused() {
        refused++;
    }

    /** 额度或墙钟时限是否已经耗尽：供多候选配方与标签展开提前止损。 */
    boolean exhausted() {
        return used >= limit || timeExpired();
    }
}
