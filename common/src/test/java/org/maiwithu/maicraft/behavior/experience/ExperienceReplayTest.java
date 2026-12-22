// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.experience;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.experience.ActionCosts.Activity;
import org.maiwithu.maicraft.behavior.experience.ActionCosts.Situation;

/** 按真实时间顺序回放已选尝试：只让完成刻早于本次决策的记录参与预测，并对照原价与旧经验代价。 */
class ExperienceReplayTest {
    private static List<ActionAttempt> samples() throws IOException {
        Map<String, ActionAttempt> unique = new LinkedHashMap<>();
        for (String line : Files.readAllLines(Path.of("src/test/resources/experience/attempts.csv"),
                StandardCharsets.UTF_8)) {
            if (line.isBlank() || line.startsWith("#")) continue;
            String[] row = line.split(",", -1);
            if (row.length != 15) throw new IllegalArgumentException("列数错误：" + line);
            long start = Long.parseLong(row[1]);
            long completed = Long.parseLong(row[2]);
            double items = Double.parseDouble(row[13]);
            Map<String, Double> itemMap = items > 0 ? Map.of("item", items) : Map.of();
            var key = new AttemptKey(row[3], row[4], row[5], row[6], row[7]);
            var cost = new CostAmount(Double.parseDouble(row[9]), Double.parseDouble(row[10]),
                    Double.parseDouble(row[11]), Double.parseDouble(row[12]), itemMap);
            var end = AttemptEnd.valueOf(row[14]);
            var attempt = new ActionAttempt(row[0], "", "", key, Double.parseDouble(row[8]), start,
                    start, completed, Math.round(Double.parseDouble(row[9])), Math.round(Double.parseDouble(row[9])),
                    completed - start, 0, cost, end, end == AttemptEnd.DONE ? "" : end.name(),
                    true, completed, Map.of(), null, "", -1, "", Set.of());
            var old = unique.putIfAbsent(attempt.id(), attempt);
            if (old != null && !old.equals(attempt)) throw new IllegalArgumentException("同编号不同内容");
        }
        return List.copyOf(unique.values());
    }

    @Test
    void 样例回放与原价对照_校准后误差更低且P90覆盖与Brier可复现() throws IOException {
        var samples = samples();
        assertEquals(14, samples.size());
        var result = ExperienceReplay.replay(samples, 1000, new ExperienceModel());
        assertEquals(8, result.scored());
        assertEquals(2, result.omitted());
        assertEquals(44.375, result.rawError(), 1e-9);
        assertTrue(Math.abs(result.modelError() - 35.96) < .005, "误差：" + result.modelError());
        assertEquals(.75, result.p90Cover(), 1e-9);
        assertTrue(Math.abs(result.brier() - .2284) < .001, "Brier：" + result.brier());
    }

    @Test
    void 原价与旧经验代价对照_新模型和旧读数分开输出() throws IOException {
        var samples = samples();
        var raw = new ArrayList<ActionAttempt>();
        long[] tick = {0};
        var costs = new ActionCosts(() -> tick[0], () -> {});
        for (var sample : samples) raw.add(sample);
        var result = ExperienceReplay.replay(raw, 1000, new ExperienceModel());
        double v2Error = 0;
        int scored = 0;
        for (var sample : samples) {
            tick[0] = sample.decisionTick();
            var situation = new Situation(Activity.ACQUIRE, sample.key().dimension(),
                    sample.key().task(), sample.key().method());
            if (sample.decisionTick() >= 1000 && sample.resolved()) {
                v2Error += Math.abs(costs.forecast(situation, (int) Math.round(sample.rawTicks())).total()
                        - sample.cost().ticks());
                scored++;
            }
            if (sample.resolved() && sample.rawTicks() > 0) {
                tick[0] = sample.completedTick();
                costs.record(situation, (int) Math.round(sample.rawTicks()),
                        (int) Math.round(sample.cost().ticks()), sample.end() != AttemptEnd.DONE);
            }
        }
        assertEquals(result.scored(), scored);
        assertTrue(Double.isFinite(v2Error / scored));
        assertEquals(44.375, result.rawError(), 1e-9);
        assertTrue(result.modelError() < result.rawError());
    }

    @Test
    void 未来完成的记录不能用于更早的决策_同一刻完成的记录先预测再一起学() {
        var key = new AttemptKey("地面", "采集", "挖", "手", "平原");
        var future = new ActionAttempt("future", key, 60, 50, 50, 60, 100,
                CostAmount.time(300), AttemptEnd.DONE, "");
        var early = new ActionAttempt("early", key, 60, 0, 0, 20, 20,
                CostAmount.time(100), AttemptEnd.DONE, "");
        var cut = ExperienceReplay.replay(List.of(future, early), 50, new ExperienceModel());
        assertEquals(1, cut.scored());
        assertEquals(0, cut.omitted());
        var both = ExperienceReplay.replay(List.of(future, early), 0, new ExperienceModel());
        assertEquals(2, both.scored());
    }
}
