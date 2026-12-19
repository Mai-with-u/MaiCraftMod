// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.observe;

import java.util.ArrayList;
import java.util.List;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** 决策旁路记录的 JSON 形状：一行一条，数组字段按原序写出，读回缺字段按未知收场。 */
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
        json.add("evidence", array(record.evidence()));
        json.add("candidates", array(record.candidates()));
        json.addProperty("source", record.source());
        json.addProperty("via", record.via());
        json.addProperty("selection_reason", record.selectionReason());
        json.addProperty("estimated_ticks", record.estimatedTicks());
        json.add("attempts", array(record.attempts()));
        json.addProperty("gained", record.gained());
        json.addProperty("outcome", record.outcome());
        json.addProperty("failure_type", record.failureType());
        json.add("fallbacks", array(record.fallbacks()));
        return json;
    }

    static DecisionRecord read(JsonObject json) {
        return new DecisionRecord(text(json, "id"), (long) number(json, "started_tick", -1),
                (long) number(json, "ended_tick", -1), text(json, "request"), (int) number(json, "requested", 0),
                text(json, "started_at"), text(json, "ended_at"),
                strings(json, "evidence"), strings(json, "candidates"), text(json, "source"), text(json, "via"),
                text(json, "selection_reason"), number(json, "estimated_ticks", 0), strings(json, "attempts"),
                (int) number(json, "gained", 0), text(json, "outcome"), text(json, "failure_type"),
                strings(json, "fallbacks"));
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
