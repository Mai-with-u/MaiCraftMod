// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.engine;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.TreeMap;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceQuote;

/**
 * 挑来源：在各来源的报价里挑一组凑够要的数量的组合，使总代价最低，再按总代价从低到高排成执行顺序。
 * 总代价连同动手以后要站着等的时长一起比：AE2 下单、熔炉烧、库存请求器寄包裹都不是立等可取，
 * 等得久的排在走几步就拿得到的后面，身上有料、手搓更快时不去干等网络慢慢做。
 * 数量明确的报价不是见便宜就先拿：一件便宜、再补十件贵的，可能比直接拿那一处十件的总价更高。
 * 只记得有箱子、不知道里面有什么的报价排在明确够数的后面——有确定的货就不赌运气。
 * 这是纯计算，不读世界也不动手。
 */
public final class AcquisitionSelector {

    private AcquisitionSelector() {}

    /**
     * 从报价里挑出一串值得去试的来源，顺序就是执行的顺序。
     * 已知数量的报价用动态规划挑出凑够件数且总代价最低的一组；明确的不够时再带上最省的一只未知报价。
     */
    public static List<SourceQuote.Offer> choose(List<SourceQuote.Offer> offers, int stillNeeded) {
        List<SourceQuote.Offer> known = new ArrayList<>();
        List<SourceQuote.Offer> unknown = new ArrayList<>();
        for (SourceQuote.Offer offer : offers) {
            (offer.countUnknown() ? unknown : known).add(offer);
        }
        // 按总代价排：走多远、做几下、缺料、要等多久折到同一把尺子上。
        known.sort(Comparator.comparing(SourceQuote.Offer::cost));
        unknown.sort(Comparator.comparing(SourceQuote.Offer::cost));

        if (stillNeeded <= 0) return List.of();
        long available = known.stream().mapToLong(SourceQuote.Offer::obtainableCount).sum();
        // 所有已知库存合起来也不够时，各处都得拿，再试最便宜的一处未知库存。
        if (available <= stillNeeded) {
            if (available < stillNeeded && !unknown.isEmpty()) known.add(unknown.getFirst());
            return known;
        }
        return cheapestCover(known, stillNeeded);
    }

    /** 已选的报价和当时的前一段。后来出现更便宜的组合也不改写已经用过的那段路。 */
    private record Plan(double cost, SourceQuote.Offer last, Plan previous) {}

    // 只保留实际能凑到的件数。相同或更低的代价能拿更多件时，少拿的分支不可能更好。
    private static List<SourceQuote.Offer> cheapestCover(List<SourceQuote.Offer> known, int need) {
        var plans = new TreeMap<Integer, Plan>();
        plans.put(0, new Plan(0, null, null));
        for (SourceQuote.Offer offer : known) {
            // 每处最多拿一次。单独保存上一轮，避免这次拿到的货再次参与同一份报价。
            var previous = plans;
            plans = new TreeMap<>(previous);
            for (var entry : previous.entrySet()) {
                int have = entry.getKey();
                if (have == need) continue;
                int next = have + Math.min(need - have, offer.obtainableCount());
                Plan prefix = entry.getValue();
                double cost = prefix.cost() + offer.cost().total();
                var enough = plans.ceilingEntry(next);
                if (enough != null && enough.getValue().cost() <= cost) continue;
                plans.put(next, new Plan(cost, offer, prefix));
                var less = plans.lowerEntry(next);
                while (less != null && less.getValue().cost() >= cost) {
                    plans.remove(less.getKey());
                    less = plans.lowerEntry(next);
                }
            }
        }
        List<SourceQuote.Offer> chosen = new ArrayList<>();
        for (Plan p = plans.get(need); p.last() != null; p = p.previous()) chosen.add(p.last());
        Collections.reverse(chosen);
        return chosen;
    }
}
