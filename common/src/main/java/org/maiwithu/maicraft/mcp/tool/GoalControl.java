// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.mcp.tool;

import com.google.gson.JsonObject;
import com.google.gson.JsonElement;
import com.google.gson.JsonArray;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import org.maiwithu.maicraft.kernel.goal.GoalRun;
import org.maiwithu.maicraft.kernel.goal.GoalRunTable;
import org.maiwithu.maicraft.kernel.goal.MainGoalReplacement;

import java.util.List;

/** 下达和恢复共用的现场条件。只有看过主目标及其修订号，才能明确要求放下它。 */
record GoalControl(String playId, MainGoalReplacement replace) {

    static GoalControl read(RequestCheck check, JsonObject arguments, boolean mayReplace) {
        boolean replacing = arguments.has("replace");
        String play = check.text(arguments, "play_id", "play_id", replacing || arguments.has("request_key"));
        if (!replacing) return new GoalControl(play, null);
        if (!mayReplace || !arguments.get("replace").isJsonObject()) {
            check.error("replace", "只有下达和恢复主目标才能指定替换", "带 goal_id 和 revision 的对象");
            return new GoalControl(play, null);
        }
        JsonObject expected = arguments.getAsJsonObject("replace");
        check.rejectUnknownFields(expected, "replace", List.of("goal_id", "revision"));
        Integer id = check.integer(expected, "goal_id", "replace.goal_id", true);
        Integer revision = check.integer(expected, "revision", "replace.revision", true);
        return new GoalControl(play, id == null || revision == null ? null : new MainGoalReplacement(id, revision));
    }

    // 参数名的书写顺序不影响同一次操作。长图纸只保留摘要，步骤的先后顺序必须保留。
    static String content(String tool, JsonObject arguments) {
        try {
            byte[] bytes = (tool + ordered(arguments)).getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }

    private static JsonElement ordered(JsonElement value) {
        if (value.isJsonObject()) {
            JsonObject result = new JsonObject();
            JsonObject object = value.getAsJsonObject();
            object.keySet().stream().sorted().forEach(key -> result.add(key, ordered(object.get(key))));
            return result;
        }
        if (value.isJsonArray()) {
            JsonArray result = new JsonArray();
            value.getAsJsonArray().forEach(item -> result.add(ordered(item)));
            return result;
        }
        return value;
    }

    // 受理与事后核实都附上被换下或正在收尾的原目标，详情回收后仍能找到编号。
    static JsonObject effects(GoalRunTable table, JsonObject data, String key, MainGoalReplacement replace) {
        long id = key == null && replace != null ? replace.goalId() : table.requests().affected(key);
        String reason = table.requests().reason(key);
        if (reason != null) data.addProperty("reason", reason);
        if (id != 0) {
            data.addProperty("affected_goal_id", id);
            table.find(id).ifPresent(run -> data.add("affected_goal", describe(table, run,
                    ResultJson.goalRunFolded(run, table.pendingQuestion(id).orElse(null), table.doing(id).orElse(null)))));
        }
        return data;
    }

    // 回复来自同一刻的运行记录。插一下和暂停的存盘目标也能查到，只有主目标可以被换掉。
    static JsonObject describe(GoalRunTable table, GoalRun run, JsonObject data) {
        data.addProperty("play_id", table.playId());
        data.addProperty("revision", run.revision());
        data.addProperty("active_ticks", run.activeTicks());
        if (run.question() != null) data.add("question", ResultJson.question(run.question()));
        if (run.stopUnconfirmed()) data.addProperty("stop_unconfirmed", true);
        table.mode(run.goal()).ifPresent(mode -> data.addProperty("mode", ResultJson.lower(mode)));
        data.addProperty("main", table.mainGoal().orElse(null) == run);
        table.stoppingFor(run.id()).ifPresent(intent -> data.addProperty("stopping_for", ResultJson.lower(intent)));
        return data;
    }
}
