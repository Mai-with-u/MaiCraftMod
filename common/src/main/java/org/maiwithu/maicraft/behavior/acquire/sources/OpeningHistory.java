// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.sources;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceQuote;
import org.maiwithu.maicraft.behavior.inventory.containers.ContainerChooser;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;

/** 本次进世界后首次开箱看见的货。只学同种箱子的线索，不用取货成败反推箱子内容。 */
final class OpeningHistory {
    private static final int LIMIT = 512;
    private static final double HALF_LIFE_TICKS = 24_000;

    /** 只记主需求，箱子搬空以后再回来不能把原先的命中改成扑空。 */
    private record Seen(String type, String wanted, int count, long tick) {}

    private final Map<WorldPosition, Seen> seen = new LinkedHashMap<>();

    void observe(ContainerChooser.Candidate box, ItemRequest request, int count, long now) {
        if (box.knownContents() != null || box.blockTypeId() == null || count < 0 || now < 0) return;
        seen.putIfAbsent(box.at(), new Seen(box.blockTypeId(), request.wanted().specifier(), count, now));
        if (seen.size() > LIMIT) seen.remove(seen.keySet().iterator().next());
    }

    /** 一次问价只过一遍样本，同一维度同一种箱子共用区间。 */
    Map<String, SourceQuote.Probe> estimates(String dimension, ItemRequest request, double reach, long now) {
        Map<String, Counts> groups = new LinkedHashMap<>();
        seen.forEach((at, sample) -> {
            if (!Objects.equals(at.dimension(), dimension) || !sample.wanted().equals(request.wanted().specifier())
                    || now < sample.tick()) return;
            double weight = Math.pow(0.5, (now - sample.tick()) / HALF_LIFE_TICKS);
            Counts group = groups.computeIfAbsent(sample.type(), ignored -> new Counts());
            group.total += weight;
            if (sample.count() > 0) group.any += weight;
            if (sample.count() >= request.count()) group.enough += weight;
        });
        Map<String, SourceQuote.Probe> result = new LinkedHashMap<>();
        groups.forEach((type, counts) -> result.put(type, counts.bounds(reach)));
        return result;
    }

    /** 一次能拿够的把握与能拿到一点的把握分开算，半箱货不算白跑也不算够。 */
    private static final class Counts {
        double total;
        double any;
        double enough;

        SourceQuote.Probe bounds(double reach) {
            return new SourceQuote.Probe(lower(enough), 1 - lower(total - any), reach);
        }

        // 命中和扑空各留一份先验。旧经验淡掉后，未被观察支持的那部分权重退回完全未知。
        private double lower(double hits) {
            double p = (hits + 1) / (total + 2);
            double deviation = Math.sqrt(p * (1 - p) / (total + 3));
            return Math.max(0, p - deviation) * total / (total + 2);
        }
    }
}
