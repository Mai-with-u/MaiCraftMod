// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.cook;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BiPredicate;
import java.util.function.Predicate;

import org.maiwithu.maicraft.behavior.acquire.spi.CookingLeftBehind;
import org.maiwithu.maicraft.kernel.result.Problem;

/**
 * 装好就走留下的批次记在这里的公共部分：每笔带它是第几回留下的；新留一笔先摘掉同一台的旧记录连同它挂着的计时，
 * 再挂上新计时记下来；按回数挑出某一场留下的几笔；最近一笔按"还没到取的时候"说给 LLM。
 * "同一台"怎么认由各留下的记录自己给（构造函数传入）：熔炉按格子加维度宽比，箱式站按站名加产物。
 * 挂计时、摘计时经启动时接上的 {@link FurnacesLeftCooking.SetsTimers} 做，免得人回来过了还被叫。
 * 每个世界一份，换世界不带过去，只在客户端线程用。
 */
abstract class AbstractCookingLeftBehind<T extends LeftBatch> implements CookingLeftBehind {

    /** 计时比估的可取时刻再晚这么久叫：宁可晚一点回来，也别回来看见还没好。 */
    static final int TIMER_MARGIN_SECONDS = 1;

    /** 记下的一批连同它是第几回留下的：obtain 开场记下回数，收场时按回数挑出这一场留下的。 */
    private record Kept<E>(E batch, int number) {}

    private final FurnacesLeftCooking.SetsTimers timers;
    private final BiPredicate<T, T> sameOne;
    private final String lastLeftPrefix;
    private final String nothingLeftYetMessage;
    private final List<Kept<T>> kept = new ArrayList<>();
    private int timesLeft;
    private T last;

    protected AbstractCookingLeftBehind(FurnacesLeftCooking.SetsTimers timers, BiPredicate<T, T> sameOne,
            String lastLeftPrefix, String nothingLeftYetMessage) {
        this.timers = Objects.requireNonNull(timers, "timers");
        this.sameOne = Objects.requireNonNull(sameOne, "sameOne");
        this.lastLeftPrefix = Objects.requireNonNull(lastLeftPrefix, "lastLeftPrefix");
        this.nothingLeftYetMessage = Objects.requireNonNull(nothingLeftYetMessage, "nothingLeftYetMessage");
    }

    /** 留下的一批挂上计时编号后的同一份：内容自己的 withTimer 在这里接进来，骨架不认识具体内容。 */
    protected abstract T withTimer(T batch, Integer timerId);

    /**
     * 留下一批就走：先摘掉同一台的旧记录连同它还挂着的计时，再挂上新计时、把这一批记下来。
     *
     * @return 记下的那一批，挂上了计时就带着计时编号
     */
    public final T leave(T batch) {
        removeMatching(keptBatch -> sameOne.test(keptBatch, batch));
        int afterSeconds = (int) Math.min(Integer.MAX_VALUE, batch.readyInSeconds() + TIMER_MARGIN_SECONDS);
        T stored = withTimer(batch, timers.set(afterSeconds, batch.timerNote(), batch.leftAtGameTick()).orElse(null));
        kept.add(new Kept<>(stored, ++timesLeft));
        last = stored;
        return stored;
    }

    /** 第 mark 回以后留下、此刻还记着的那几批，先留下的在前：obtain 开场记下回数，收场时挑出这一场留下的。 */
    public final List<T> since(int mark) {
        return kept.stream().filter(entry -> entry.number() > mark).map(Kept::batch).toList();
    }

    @Override public final int timesLeft() {
        return timesLeft;
    }

    // 最近留下的那一批：结论句说在哪、加工几件什么、约多久好；建议说计时编号和到点怎么做。
    // 还没到取的时候，按"时间不对"交出去。
    @Override public final Problem lastLeft() {
        if (last == null) throw new IllegalStateException(nothingLeftYetMessage);
        return Problem.of(Problem.Kind.WRONG_TIME, lastLeftPrefix + last.sentence(), last.suggestion());
    }

    /** 摘掉符合条件的那几笔，还挂着的计时一起摘掉：同一台换新、回来取走划掉都走这里。 */
    protected final void removeMatching(Predicate<T> match) {
        kept.removeIf(entry -> {
            if (!match.test(entry.batch())) return false;
            if (entry.batch().timerId() != null) timers.cancel(entry.batch().timerId());
            return true;
        });
    }

    /** 记着的批次里符合条件的第一笔；没有为空。 */
    protected final Optional<T> firstMatching(Predicate<T> match) {
        return kept.stream().map(Kept::batch).filter(match).findFirst();
    }

    /** 记着的批次里符合条件的那几笔，先留下的在前。 */
    protected final List<T> matching(Predicate<T> match) {
        return kept.stream().map(Kept::batch).filter(match).toList();
    }

    // 维度有一边没写（就是角色当前的维度）或一样：查某个维度里的在跑批次、认同一台炉子都用它。
    static boolean sameDimension(String a, String b) {
        return a == null || b == null || a.equals(b);
    }
}
