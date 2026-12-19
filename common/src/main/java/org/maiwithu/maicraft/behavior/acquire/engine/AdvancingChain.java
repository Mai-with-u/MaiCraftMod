// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.engine;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.function.Function;
import java.util.function.Predicate;

import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;

/**
 * 此刻正在推进的请求链：外层的拿东西推进到来源、来源再回引擎要原料时一层层压进来，这一刻推进完就弹出。
 * 防环、限深、接外层记账口都看它。只算正在推进的：建出来还没开始做的备料动作不在链上，暂停着的另一件事
 * 也不在链上，免得它们挡住后来的请求。链上每一场"要什么、顺手还要哪几样、是不是备工具"由构造时给的三个
 * 读法取出，链本身不认识那一场是什么。只在客户端线程读写。
 */
final class AdvancingChain<T> {

    private final Deque<T> innerFirst = new ArrayDeque<>();
    private final Function<T, ItemRequest> wanted;
    private final Function<T, List<ItemRequest>> alsoWanted;
    private final Predicate<T> forTool;

    /** @param wanted     这一场要的东西
     *  @param alsoWanted 这一场顺手还要的几样此刻还缺的
     *  @param forTool    这一场是不是为了干活备一把工具 */
    AdvancingChain(Function<T, ItemRequest> wanted, Function<T, List<ItemRequest>> alsoWanted,
            Predicate<T> forTool) {
        this.wanted = wanted;
        this.alsoWanted = alsoWanted;
        this.forTool = forTool;
    }

    void push(T run) { innerFirst.push(run); }

    void pop() { innerFirst.pop(); }

    T peek() { return innerFirst.peek(); }

    T peekLast() { return innerFirst.peekLast(); }

    T last() { return innerFirst.getLast(); }

    boolean isEmpty() { return innerFirst.isEmpty(); }

    int depth() { return innerFirst.size(); }

    /** 链上各场，最里层在前。 */
    List<T> innerFirstView() {
        List<T> view = new ArrayList<>();
        for (T run : innerFirst) view.add(run);
        return List.copyOf(view);
    }

    /** 链上各场，最外层在前。 */
    List<T> outerFirstView() {
        List<T> view = innerFirstView();
        return List.copyOf(view).reversed();
    }

    /** 此刻正在拿的那一串请求，外层在前：路上垫脚不先动它们（拿石镐途中爬坡，不把要做镐的圆石垫掉）。 */
    List<ItemRequest> inProgress() {
        List<ItemRequest> chain = new ArrayList<>();
        for (T run : outerFirstView()) {
            chain.add(wanted.apply(run));
            // 这一趟顺手还要拿的也是手上正在拿的：路上垫脚不先动它们。
            chain.addAll(alsoWanted.apply(run));
        }
        return List.copyOf(chain);
    }

    /**
     * 做法不拿来当原料的那段外层（外层在前）：从最里层往外到最近一次备工具的那一层为止（含）。外层要的被里层
     * 拿去做原料是白白压回去（把刚做好的合金压成块）；工具不会被做进外层的东西里，为它花掉更外层的东西不算
     * 压回去。
     */
    List<ItemRequest> outerWanted() {
        // 从最里层往外一层层往前插，插完外层在前；碰到备工具的那一层收进来就停。
        List<ItemRequest> outerFirst = new ArrayList<>();
        for (T run : innerFirstView()) {
            List<ItemRequest> layer = new ArrayList<>(alsoWanted.apply(run));
            layer.addFirst(wanted.apply(run));
            outerFirst.addAll(0, layer);
            if (forTool.test(run)) break;
        }
        return List.copyOf(outerFirst);
    }
}
