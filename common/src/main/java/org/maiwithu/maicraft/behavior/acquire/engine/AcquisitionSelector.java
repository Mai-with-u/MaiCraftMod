// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.engine;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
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

        List<SourceQuote.Offer> plan = cheapestCover(known, stillNeeded);
        int covered = 0;
        for (SourceQuote.Offer offer : plan) covered += offer.obtainableCount();
        // 明确的货不够，又记得有个可能装着的箱子：带上它碰碰运气，开了才知道。
        if (covered < stillNeeded && !unknown.isEmpty()) {
            plan.add(unknown.getFirst());
        }
        return plan;
    }

    /**
     * 已知数量的报价里凑够 stillNeeded 件的最低总代价组合（凑不够时取能拿到最多件数的最省组合）。
     * 每处报价各算各的代价；件数封顶在 stillNeeded，状态是"这几处一共能给多少件"。
     */
    private static List<SourceQuote.Offer> cheapestCover(List<SourceQuote.Offer> known, int stillNeeded) {
        if (known.isEmpty() || stillNeeded <= 0) return new ArrayList<>();
        int need = Math.max(1, stillNeeded);
        // best[q] = 凑到恰好（封顶后至少）q 件的最低总代价；choice 记下这一格选了哪条报价和从哪一格来。
        double[] best = new double[need + 1];
        int[] from = new int[need + 1];
        int[] picked = new int[need + 1];
        Arrays.fill(best, Double.POSITIVE_INFINITY);
        best[0] = 0;
        for (int index = 0; index < known.size(); index++) {
            SourceQuote.Offer offer = known.get(index);
            int gives = Math.min(need, offer.obtainableCount());
            double cost = offer.cost().total();
            // 每处报价只用一次：从后往前更新，避免同一处被重复装进组合。
            for (int have = need; have >= 0; have--) {
                if (best[have] == Double.POSITIVE_INFINITY) continue;
                int next = Math.min(need, have + gives);
                double candidate = best[have] + cost;
                if (candidate + 1e-9 < best[next]) {
                    best[next] = candidate;
                    from[next] = have;
                    picked[next] = index;
                }
            }
        }
        // 目标够数就取够数那一格；怎么凑都够不着时，取能凑到最多件数的那一格。
        int target = need;
        if (best[target] == Double.POSITIVE_INFINITY) {
            for (int q = need; q >= 0; q--) {
                if (best[q] != Double.POSITIVE_INFINITY) {
                    target = q;
                    break;
                }
            }
        }
        List<SourceQuote.Offer> chosen = new ArrayList<>();
        int at = target;
        while (at > 0 && picked[at] >= 0 && best[at] != Double.POSITIVE_INFINITY) {
            // 回溯时从后往前记录；倒回来按选的顺序，最后再按总代价排执行顺序。
            chosen.add(known.get(picked[at]));
            int previous = from[at];
            if (previous == at) break;
            at = previous;
        }
        chosen.sort(Comparator.comparing(SourceQuote.Offer::cost));
        return chosen;
    }
}
