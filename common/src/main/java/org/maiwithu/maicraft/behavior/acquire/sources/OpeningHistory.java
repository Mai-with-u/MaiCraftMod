// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.sources;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceQuote;
import org.maiwithu.maicraft.behavior.inventory.containers.ContainerChooser;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;

/** 角色首次开箱看见的货。只学同种箱子的线索，不用取货成败反推箱子内容。 */
public final class OpeningHistory {
    private static final int LIMIT = 512;
    private static final double HALF_LIFE_TICKS = 24_000;

    /** 只记主需求，箱子搬空以后再回来不能把原先的命中改成扑空。 */
    public record Opening(WorldPosition at, String type, String wanted, int count, long tick) {}

    private final Map<WorldPosition, Opening> seen = new LinkedHashMap<>();
    private final Runnable changed;

    public OpeningHistory() {
        this(() -> {});
    }

    public OpeningHistory(Runnable changed) {
        this.changed = changed;
    }

    public List<Opening> snapshot() {
        return List.copyOf(seen.values());
    }

    /** 读档沿用开箱顺序，同一处只认第一眼，读回本身不触发写盘。 */
    public void restore(List<Opening> readings) {
        seen.clear();
        readings.forEach(this::remember);
    }

    private boolean remember(Opening reading) {
        if (seen.putIfAbsent(reading.at(), reading) != null) return false;
        if (seen.size() > LIMIT) seen.remove(seen.keySet().iterator().next());
        return true;
    }

    public void observe(ContainerChooser.Candidate box, ItemRequest request, int count, long now) {
        if (box.knownContents() != null || box.blockTypeId() == null || count < 0 || now < 0) return;
        // 世界回档后，同一格尚未发生的开箱不能挡住今天第一次看到的货。
        boolean rolledBack = seen.values().removeIf(sample -> sample.tick() > now);
        if (remember(new Opening(box.at(), box.blockTypeId(), request.wanted().specifier(), count, now))
                || rolledBack) changed.run();
    }

    /** 一次问价只过一遍样本，同一维度同一种箱子共用区间。 */
    public Map<String, SourceQuote.Probe> estimates(String dimension, ItemRequest request, long now) {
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
        groups.forEach((type, counts) -> result.put(type, counts.bounds()));
        return result;
    }

    /** 一次能拿够的把握与能拿到一点的把握分开算，半箱货不算白跑也不算够。 */
    private static final class Counts {
        double total;
        double any;
        double enough;

        SourceQuote.Probe bounds() {
            return new SourceQuote.Probe(lower(enough), 1 - lower(total - any));
        }

        // 命中和扑空各留一份先验。旧经验淡掉后，未被观察支持的那部分权重退回完全未知。
        private double lower(double hits) {
            double p = (hits + 1) / (total + 2);
            double deviation = Math.sqrt(p * (1 - p) / (total + 3));
            return Math.max(0, p - deviation) * total / (total + 2);
        }
    }
}
