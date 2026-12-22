// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.engine;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

import org.maiwithu.maicraft.behavior.acquire.engine.QuoteRound.Chosen;
import org.maiwithu.maicraft.kernel.ability.GoalEstimate;

/** 记得几处都有货时，比较连走几站与一次拿够。只用本轮允许去的地点，每站开完由引擎按实收重问。 */
final class StockedRoute {
    // 八处最多有 1024 个非空的「到过哪些地方、最后在哪」组合，问价期间不做额外扫描。
    private static final int MAX_STOPS = 8;

    private StockedRoute() {}

    static List<Chosen> choose(List<Chosen> original, List<Chosen> choices, int need) {
        if (need < 2 || original.isEmpty() || choices.size() < 2) return original;
        if (original.stream().anyMatch(c -> c.offer().countUnknown())
                || original.stream().mapToLong(c -> c.offer().obtainableCount()).sum() < need) return original;
        // 拼不出原来那条路的费用时，不凭另一条路报得更全就改选。
        if (original.size() > 1 && original.stream().anyMatch(c -> c.offer().visit() == null)) return original;
        List<Chosen> stops = new ArrayList<>();
        for (Chosen choice : choices) {
            var offer = choice.offer();
            if (offer.visit() == null || offer.countUnknown() || offer.searching()) continue;
            if (stops.size() >= MAX_STOPS || offer.at() == null || overlaps(choice, stops)) return original;
            stops.add(choice);
        }
        if (stops.size() < 2 || (original.size() > 1 && !stops.containsAll(original))) return original;
        double best = cost(original);
        List<Chosen> path = original;
        // 原先选中的是几处时，一次能给够的做法也要重比，哪怕它不参与连走。
        for (Chosen choice : choices) {
            if (choice.offer().obtainableCount() >= need && choice.offer().cost().total() < best) {
                best = choice.offer().cost().total();
                path = List.of(choice);
            }
        }
        return cheapest(stops, need, path, best);
    }

    // 位置重合或水平相邻时可能是同一只大箱，报价本身不能证明两格各有一份货。
    private static boolean overlaps(Chosen next, List<Chosen> stops) {
        var at = next.offer().at();
        for (Chosen stop : stops) {
            var other = stop.offer().at();
            if (next.source() != stop.source() || !Objects.equals(at.dimension(), other.dimension())) return true;
            if (at.y() == other.y() && GoalEstimate.Ending.at(at, 0).distanceTo(other) <= 1) return true;
        }
        return false;
    }

    private static double cost(List<Chosen> chosen) {
        double total = chosen.getFirst().offer().cost().total();
        for (int i = 1; i < chosen.size(); i++) {
            var next = chosen.get(i).offer();
            total += next.visit().from(chosen.get(i - 1).offer().at(), next);
        }
        return total;
    }

    // 同一组地点取到的总件数相同，下一站只与最后一处有关。每种状态只保留最省的一条来路。
    private static List<Chosen> cheapest(List<Chosen> stops, int need, List<Chosen> fallback, double best) {
        int size = stops.size();
        int states = 1 << size;
        double[][] edges = new double[size][size];
        double[] prices = new double[states * size];
        int[] previous = new int[prices.length];
        Arrays.fill(prices, Double.POSITIVE_INFINITY);
        for (int i = 0; i < size; i++) {
            var start = stops.get(i).offer();
            prices[(1 << i) * size + i] = start.cost().total();
            for (int j = 0; j < size; j++) {
                var next = stops.get(j).offer();
                edges[i][j] = next.visit().from(start.at(), next);
            }
        }
        int end = 0;
        long[] counts = new long[states];
        for (int mask = 1; mask < states; mask++) {
            int bit = Integer.lowestOneBit(mask);
            counts[mask] = counts[mask ^ bit] + stops.get(Integer.numberOfTrailingZeros(bit)).offer().obtainableCount();
            for (int last = 0; last < size; last++) {
                int index = mask * size + last;
                double price = prices[index];
                if (price >= best) continue;
                if (counts[mask] >= need) {
                    // 到手就停，不能为了凑一个更好的终点多开一箱。
                    best = price;
                    end = index;
                    continue;
                }
                for (int next = 0; next < size; next++) {
                    int more = mask | (1 << next);
                    if (more == mask) continue;
                    int slot = more * size + next;
                    double total = price + edges[last][next];
                    if (total < prices[slot]) {
                        prices[slot] = total;
                        previous[slot] = index;
                    }
                }
            }
        }
        if (end == 0) return fallback;
        List<Chosen> path = new ArrayList<>();
        for (int step = end; step != 0; step = previous[step]) path.add(stops.get(step % size));
        Collections.reverse(path);
        return List.copyOf(path);
    }
}
