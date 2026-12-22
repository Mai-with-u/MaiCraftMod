// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.observe;

import java.util.ArrayList;
import java.util.List;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * 决策旁路记录的 JSON 形状：一行一条，数组字段按原序写出，读回缺字段按未知收场。
 * 结构条目（证据、回退、消耗、中断）写成对象，旧格式里证据与回退还是字符串时也读得回；
 * 区间的两头现在只有下界，缺的一头记 -1，为什么缺写在 estimate_note 里。
 */
final class DecisionJson {

    private DecisionJson() {}

    static JsonObject write(DecisionRecord record) {
        JsonObject json = new JsonObject();
        json.addProperty("id", record.id());
        json.addProperty("started_tick", record.startedTick());
        json.addProperty("ended_tick", record.endedTick());
        json.addProperty("started_at", record.startedAt());
        json.addProperty("ended_at", record.endedAt());
        json.addProperty("request", record.request());
        json.addProperty("requested", record.requested());
        JsonArray evidence = new JsonArray();
        for (EvidenceEntry entry : record.evidence()) {
            JsonObject item = new JsonObject();
            item.addProperty("description", entry.description());
            item.addProperty("count", entry.count());
            item.addProperty("at", entry.at());
            item.addProperty("age", entry.age());
            item.addProperty("inventory_version", entry.inventoryVersion());
            // 一次未进货不能证明空箱，只有第一次同步有数字才写。
            if (entry.openedCount() >= 0) {
                item.addProperty("opened_count", entry.openedCount());
                item.addProperty("needed", entry.needed());
            }
            evidence.add(item);
        }
        json.add("evidence", evidence);
        json.add("candidates", array(record.candidates()));
        json.addProperty("source", record.source());
        json.addProperty("via", record.via());
        json.addProperty("selection_reason", record.selectionReason());
        json.addProperty("estimated_ticks", record.estimatedTicks());
        json.add("attempts", array(record.attempts()));
        json.addProperty("gained", record.gained());
        json.addProperty("outcome", record.outcome());
        json.addProperty("failure_type", record.failureType());
        JsonArray fallbacks = new JsonArray();
        for (Fallback fallback : record.fallbacks()) {
            JsonObject item = new JsonObject();
            item.addProperty("source", fallback.source());
            item.addProperty("at", fallback.at());
            item.addProperty("kind", fallback.kind());
            fallbacks.add(item);
        }
        json.add("fallbacks", fallbacks);
        JsonArray consumed = new JsonArray();
        for (Consumption entry : record.consumed()) {
            JsonObject item = new JsonObject();
            item.addProperty("kind", entry.kind());
            item.addProperty("what", entry.what());
            item.addProperty("count", entry.count());
            // 没动预留的就不写这一项；写了的才参与误花预留的统计。
            if (entry.fromReserved() > 0) item.addProperty("from_reserved", entry.fromReserved());
            consumed.add(item);
        }
        json.add("consumed", consumed);
        JsonArray interruptions = new JsonArray();
        for (Interruption interruption : record.interruptions()) {
            JsonObject item = new JsonObject();
            item.addProperty("begin_tick", interruption.beginTick());
            item.addProperty("back_tick", interruption.backTick());
            interruptions.add(item);
        }
        json.add("interruptions", interruptions);
        json.addProperty("estimate_lower_ticks", record.estimateLowerTicks());
        json.addProperty("estimate_upper_ticks", record.estimateUpperTicks());
        if (!record.estimateNote().isEmpty()) json.addProperty("estimate_note", record.estimateNote());
        json.addProperty("quote_nanos", record.quoteNanos());
        return json;
    }

    static DecisionRecord read(JsonObject json) {
        return new DecisionRecord(text(json, "id"), (long) number(json, "started_tick", -1),
                (long) number(json, "ended_tick", -1), text(json, "request"), (int) number(json, "requested", 0),
                text(json, "started_at"), text(json, "ended_at"),
                evidence(json), strings(json, "candidates"), text(json, "source"), text(json, "via"),
                text(json, "selection_reason"), number(json, "estimated_ticks", 0), strings(json, "attempts"),
                (int) number(json, "gained", 0), text(json, "outcome"), text(json, "failure_type"),
                fallbacks(json), consumption(json), interruptions(json),
                number(json, "estimate_lower_ticks", -1), number(json, "estimate_upper_ticks", -1),
                text(json, "estimate_note"), (long) number(json, "quote_nanos", 0));
    }

    // 证据：新格式是对象，旧格式是字符串——旧条目只有原句，位置、件数与年龄都空着。
    private static List<EvidenceEntry> evidence(JsonObject json) {
        List<EvidenceEntry> entries = new ArrayList<>();
        JsonElement raw = json.get("evidence");
        if (raw == null || !raw.isJsonArray()) return List.of();
        for (JsonElement item : raw.getAsJsonArray()) {
            if (item.isJsonPrimitive()) {
                entries.add(new EvidenceEntry(item.getAsString(), -1, "", "", ""));
            } else if (item.isJsonObject()) {
                JsonObject entry = item.getAsJsonObject();
                entries.add(new EvidenceEntry(text(entry, "description"), (int) number(entry, "count", -1),
                        text(entry, "at"), text(entry, "age"), text(entry, "inventory_version"),
                        (int) number(entry, "opened_count", -1), (int) number(entry, "needed", -1)));
            }
        }
        return entries;
    }

    // 回退：新格式是对象（来源、位置、种类），旧格式是只带来源名的字符串。
    private static List<Fallback> fallbacks(JsonObject json) {
        List<Fallback> entries = new ArrayList<>();
        JsonElement raw = json.get("fallbacks");
        if (raw == null || !raw.isJsonArray()) return List.of();
        for (JsonElement item : raw.getAsJsonArray()) {
            if (item.isJsonPrimitive()) {
                entries.add(new Fallback(item.getAsString(), "", ""));
            } else if (item.isJsonObject()) {
                JsonObject entry = item.getAsJsonObject();
                entries.add(new Fallback(text(entry, "source"), text(entry, "at"), text(entry, "kind")));
            }
        }
        return entries;
    }

    private static List<Consumption> consumption(JsonObject json) {
        List<Consumption> entries = new ArrayList<>();
        JsonElement raw = json.get("consumed");
        if (raw == null || !raw.isJsonArray()) return List.of();
        for (JsonElement item : raw.getAsJsonArray()) {
            if (!item.isJsonObject()) continue;
            JsonObject entry = item.getAsJsonObject();
            entries.add(new Consumption(text(entry, "kind"), text(entry, "what"),
                    (int) number(entry, "count", 0), (int) number(entry, "from_reserved", 0)));
        }
        return entries;
    }

    private static List<Interruption> interruptions(JsonObject json) {
        List<Interruption> entries = new ArrayList<>();
        JsonElement raw = json.get("interruptions");
        if (raw == null || !raw.isJsonArray()) return List.of();
        for (JsonElement item : raw.getAsJsonArray()) {
            if (!item.isJsonObject()) continue;
            JsonObject entry = item.getAsJsonObject();
            entries.add(new Interruption((long) number(entry, "begin_tick", -1),
                    (long) number(entry, "back_tick", -1)));
        }
        return entries;
    }

    private static JsonArray array(List<String> values) {
        JsonArray array = new JsonArray();
        for (String value : values) array.add(value);
        return array;
    }

    private static List<String> strings(JsonObject json, String key) {
        List<String> values = new ArrayList<>();
        JsonElement raw = json.get(key);
        if (raw == null || !raw.isJsonArray()) return List.of();
        for (JsonElement entry : raw.getAsJsonArray()) {
            if (entry.isJsonPrimitive()) values.add(entry.getAsString());
        }
        return values;
    }

    private static String text(JsonObject json, String key) {
        JsonElement raw = json.get(key);
        return raw != null && raw.isJsonPrimitive() ? raw.getAsString() : "";
    }

    private static double number(JsonObject json, String key, double fallback) {
        JsonElement raw = json.get(key);
        return raw != null && raw.isJsonPrimitive() && raw.getAsJsonPrimitive().isNumber()
                ? raw.getAsDouble() : fallback;
    }
}
