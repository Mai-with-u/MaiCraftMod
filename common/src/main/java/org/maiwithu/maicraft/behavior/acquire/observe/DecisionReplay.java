// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.observe;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import com.google.gson.JsonParser;

/**
 * 离线回放决策旁路记录：读 JSONL 文件、按来源与需求量分组的完成时间、最慢一成、白跑率与未知中断数；
 * 另算中断次数与中断总刻数、误花预留、问价的每刻开销，以及按位置归并的证据样本。
 * 只统计真实选中并结算的路线；没选的路没有实测标签，不在这里比较更快更慢。
 */
public final class DecisionReplay {

    private DecisionReplay() {}

    /** 读一个目录下（含子目录）的全部 {@code .jsonl} 决策记录，坏行连同文件与行号报错。 */
    public static List<DecisionRecord> read(Path directory) throws IOException {
        List<DecisionRecord> records = new ArrayList<>();
        try (Stream<Path> paths = Files.walk(directory)) {
            for (Path file : paths.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().endsWith(".jsonl"))
                    .sorted().toList()) {
                List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
                for (int index = 0; index < lines.size(); index++) {
                    String line = lines.get(index).trim();
                    if (line.isEmpty()) continue;
                    try {
                        records.add(DecisionJson.read(JsonParser.parseString(line).getAsJsonObject()));
                    } catch (RuntimeException malformed) {
                        throw new IOException(file + " 第 " + (index + 1) + " 行不是决策记录：" + malformed, malformed);
                    }
                }
            }
        }
        return List.copyOf(records);
    }

    /** 按选中来源与需求量分档统计；没有选中来源的归一类，未知结局单列不混进白跑率。 */
    public static Map<String, Summary> summarize(List<DecisionRecord> records) {
        Map<String, List<DecisionRecord>> grouped = new LinkedHashMap<>();
        for (DecisionRecord record : records) {
            String source = record.source().isBlank() ? "未选出来源" : record.source();
            // 一趟里先试箱子、再改做合成，其总耗时不能归给最后的合成。旧记录没有经过仍按来源归组。
            if (record.attempts().size() > 1) {
                source = String.join(" → ", record.attempts().stream().map(attempt -> {
                    int split = attempt.indexOf('｜');
                    return split < 0 ? attempt : attempt.substring(0, split);
                }).toList());
            }
            grouped.computeIfAbsent(source + " / " + band(record.requested()), key -> new ArrayList<>()).add(record);
        }
        Map<String, Summary> summaries = new LinkedHashMap<>();
        grouped.forEach((key, group) -> summaries.put(key, Summary.of(key, group)));
        return summaries;
    }

    /**
     * 只留某刻（含）之后开始的记录：按时间把前一段和后续一段分开，
     * 用前一段定下的判断去验证后续场次，不拿后来的数据回头调同样的样本。
     */
    public static List<DecisionRecord> startedAtOrAfter(List<DecisionRecord> records, long tick) {
        return records.stream().filter(record -> record.startedTick() >= tick).toList();
    }

    /**
     * 一只箱子一份的证据样本：同一位置同一库存版本的重复询问归成一个样本，原始询问数留在 asks 里。
     * 定档只在打开且确认后算数——开箱看过确认一件没有的记空箱，压过报价说的数；
     * 没开过时按报价给的件数与这次要的量分够数、部分，数量未知的记未知。
     * 证据没写位置（出去找的来源、旧格式记录）进不了按箱统计，原样留在日志里。
     */
    public static List<ChestEvidence> evidenceSamples(List<DecisionRecord> records) {
        Map<String, ChestEvidence.Builder> byChest = new LinkedHashMap<>();
        for (DecisionRecord record : records) {
            for (EvidenceEntry entry : record.evidence()) {
                if (entry.at().isEmpty()) continue;
                String key = record.request() + "\u0000" + entry.at() + "\u0000" + entry.inventoryVersion();
                ChestEvidence.Builder chest = byChest.computeIfAbsent(key, ignored -> new ChestEvidence.Builder(entry.at()));
                chest.asks++;
                if (chest.age.isEmpty() && !entry.age().isEmpty()) chest.age = entry.age();
                // 第一份确认压过报价，按本轮真正缺的件数定档。再次来开不能用搬空后的读数抹掉第一次命中。
                if (entry.openedCount() >= 0 && entry.needed() > 0 && !chest.confirmed) {
                    chest.confirmed = true;
                    chest.stock = entry.openedCount() == 0 ? "empty"
                            : entry.openedCount() >= entry.needed() ? "enough" : "partial";
                } else if (chest.stock.isEmpty()) {
                    if (entry.count() >= record.requested()) chest.stock = "enough";
                    else if (entry.count() > 0) chest.stock = "partial";
                }
            }
            for (Fallback fallback : record.fallbacks()) {
                if (fallback.at().isEmpty()) continue;
                ChestEvidence.Builder chest = byChest.get(record.request() + "\u0000" + fallback.at() + "\u0000");
                // 没有首次同步读数的日志仍保留当时记录的回退种类，不拿它推翻明确读数。
                if (chest != null && !chest.confirmed && "empty_chest".equals(fallback.kind())) chest.stock = "empty";
            }
        }
        List<ChestEvidence> samples = new ArrayList<>();
        byChest.values().forEach(chest -> samples.add(chest.build()));
        return List.copyOf(samples);
    }

    /**
     * 一组决策的统计。时长与误差只在有完整起止刻的记录上算；空着的组给 0。
     * 中断按段数与段长全组累计；误花预留按动掉的预留件数累计；每刻开销只在有时长与问价纳秒的记录上算。
     */
    public record Summary(String group, int decisions, int finished, int done, int partial, int failed, int unknown,
            double whiteRunRate, double medianTicks, double slowestTenPercentMeanTicks,
            double medianAbsEstimateErrorTicks, double interruptionsPerDecision, long interruptionTicks,
            int reservedOverspend, double medianQuoteNanosPerTick, double maxQuoteNanosPerTick) {

        static Summary of(String group, List<DecisionRecord> records) {
            int done = 0, partial = 0, failed = 0, unknown = 0, whiteRuns = 0;
            int interruptions = 0;
            long interruptionTicks = 0;
            int reservedSpent = 0;
            List<Double> durations = new ArrayList<>();
            List<Double> errors = new ArrayList<>();
            List<Double> quotePerTick = new ArrayList<>();
            for (DecisionRecord record : records) {
                for (Interruption segment : record.interruptions()) {
                    interruptions++;
                    interruptionTicks += Math.max(0, segment.backTick() - segment.beginTick());
                }
                for (Consumption entry : record.consumed()) {
                    reservedSpent += entry.fromReserved();
                }
                switch (record.outcome()) {
                    case "done" -> done++;
                    case "partial" -> partial++;
                    case "failed" -> {
                        failed++;
                        if (record.gained() == 0) whiteRuns++;
                    }
                    default -> {
                        unknown++;
                        continue;
                    }
                }
                if (record.hasDuration()) {
                    durations.add((double) record.durationTicks());
                    if (record.estimatedTicks() > 0) {
                        errors.add(Math.abs(record.durationTicks() - record.estimatedTicks()));
                    }
                    if (record.quoteNanos() > 0) {
                        quotePerTick.add(record.quoteNanos() / (double) record.durationTicks());
                    }
                }
            }
            durations.sort(Comparator.naturalOrder());
            errors.sort(Comparator.naturalOrder());
            quotePerTick.sort(Comparator.naturalOrder());
            int resolved = done + partial + failed;
            return new Summary(group, records.size(), durations.size(), done, partial, failed, unknown,
                    resolved == 0 ? 0 : (double) whiteRuns / resolved,
                    median(durations), slowestTenPercentMean(durations), median(errors),
                    records.isEmpty() ? 0 : (double) interruptions / records.size(),
                    interruptionTicks, reservedSpent,
                    median(quotePerTick), quotePerTick.isEmpty() ? 0
                            : quotePerTick.get(quotePerTick.size() - 1));
        }
    }

    /** 回放里一只箱子归并出的一份证据：位置、记忆年龄、定档、原始询问数。 */
    public record ChestEvidence(String at, String age, String stock, int asks) {

        /** 逐条证据往里归的草稿：归完再定稿。 */
        private static final class Builder {
            private final String at;
            private String age = "";
            private String stock = "";
            private boolean confirmed;
            private int asks;

            private Builder(String at) {
                this.at = at;
            }

            private ChestEvidence build() {
                return new ChestEvidence(at, age, stock.isEmpty() ? "unknown" : stock, asks);
            }
        }
    }

    private static String band(int requested) {
        if (requested <= 1) return "1件";
        if (requested <= 4) return "2-4件";
        if (requested <= 8) return "5-8件";
        return "9件以上";
    }

    private static double median(List<Double> sorted) {
        if (sorted.isEmpty()) return 0;
        int middle = sorted.size() / 2;
        return sorted.size() % 2 == 1 ? sorted.get(middle)
                : (sorted.get(middle - 1) + sorted.get(middle)) / 2;
    }

    private static double slowestTenPercentMean(List<Double> sorted) {
        if (sorted.isEmpty()) return 0;
        // 每条样本拆成十份，只拿最慢的十分之一。十一条记录要取最慢一条和次慢一条的十分之一。
        int shares = sorted.size();
        double sum = 0;
        for (int i = sorted.size() - 1; shares > 0; i--) {
            int take = Math.min(10, shares);
            sum += sorted.get(i) * take;
            shares -= take;
        }
        return sum / sorted.size();
    }
}
