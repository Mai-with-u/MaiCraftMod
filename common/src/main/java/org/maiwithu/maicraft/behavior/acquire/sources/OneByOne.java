// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.sources;

import java.util.ArrayList;
import java.util.List;

/**
 * 逐只换着拿：来源动手时手上有一串候选（几只随身包、几只便携元件、几只箱子），
 * 手上这只打不开、读不出或取不够，就记一句原因、换下一只，不卡死在一只上；
 * 都试完了把各只卡住的原因并成一句失败说明，交给引擎换路。
 * 这里只管"还有哪只没试、卡住的原因攒着"：每只怎么开、够没够、什么时候收场，由各来源自己的动作决定。
 */
public final class OneByOne<T> {

    /** 还没轮到的候选，按来源挑好的顺序。 */
    private final List<T> waiting;
    /** 轮到 waiting 里的第几只。 */
    private int next;
    /** 手上正在试的这一只；换完最后一只后为 null。 */
    private T current;
    /** 每只卡住的原因，一句一条，按试过的顺序。 */
    private final List<String> deadEnds = new ArrayList<>();

    /** 头一只已经在手上，其余的按顺序排着等；候选至少有一只，空串来源在构造动作前就交回空了。 */
    public OneByOne(T first, List<T> rest) {
        if (first == null) throw new IllegalArgumentException("逐只换着拿至少要有一只候选");
        this.current = first;
        this.waiting = List.copyOf(rest);
    }

    /** 手上正在试的这一只。 */
    public T current() {
        return current;
    }

    /** 还有没轮到的候选。 */
    public boolean hasWaiting() {
        return next < waiting.size();
    }

    /** 还没试的还剩几只。 */
    public int waitingCount() {
        return waiting.size() - next;
    }

    /** 手上这只卡住了：记一句原因。换不换下一只由来源按自己的收场顺序调 {@link #advance}。 */
    public void deadEnd(String reason) {
        deadEnds.add(reason);
    }

    /** 换下一只上来；没有下一只时手上的空了，返回假。 */
    public boolean advance() {
        if (next >= waiting.size()) {
            current = null;
            return false;
        }
        current = waiting.get(next);
        next++;
        return true;
    }

    /** 卡住的原因一句一条，按试过的顺序，给日志与结果说明用。 */
    public List<String> deadEnds() {
        return List.copyOf(deadEnds);
    }

    /** 都试完后把卡住的原因并成一句失败说明。 */
    public String joinedDeadEnds() {
        return String.join("；", deadEnds);
    }
}
