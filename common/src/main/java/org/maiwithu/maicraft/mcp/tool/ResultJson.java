// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.mcp.tool;

import com.google.gson.FieldNamingPolicy;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.google.gson.JsonSerializer;
import org.maiwithu.maicraft.kernel.event.TaskEvent;
import org.maiwithu.maicraft.kernel.event.TaskEventLog;
import org.maiwithu.maicraft.kernel.goal.GoalRun;
import org.maiwithu.maicraft.kernel.goal.GoalRunState;
import org.maiwithu.maicraft.kernel.goal.Question;
import org.maiwithu.maicraft.kernel.result.Attempt;
import org.maiwithu.maicraft.kernel.result.Change;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.ProblemAdvice;
import org.maiwithu.maicraft.kernel.result.ResultDetails;
import org.maiwithu.maicraft.kernel.result.TaskResult;

import java.util.List;
import java.util.Locale;

/**
 * 把内核里的任务结果、目标运行、问题和任务事件写成 LLM 看到的 JSON。
 *
 * <p>只换写法，不删事实：结果里的每一条变化、没能确认的交互、试过的办法都原样交出去。
 * 能力特有的结果细节是各能力自己的 record，字段名按下划线写法（{@code bedSource} → {@code bed_source}），
 * 枚举取值写成小写（{@code CRAFTED} → {@code crafted}）。
 */
public final class ResultJson {
    private static final Gson DETAILS = new GsonBuilder()
            .setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES)
            .registerTypeHierarchyAdapter(Enum.class,
                    (JsonSerializer<Enum<?>>) (value, type, context) -> new JsonPrimitive(lower(value)))
            .disableHtmlEscaping()
            .create();

    private ResultJson() {}

    /** 任务结果：status、summary、changes、remaining、problem、unconfirmed、attempts、details。 */
    public static JsonObject result(TaskResult result) {
        JsonObject json = new JsonObject();
        json.addProperty("status", lower(result.status()));
        json.addProperty("summary", result.summary());
        json.add("changes", changes(result.changes()));
        json.add("remaining", texts(result.remaining()));
        if (result.problem() != null) {
            json.add("problem", problem(result.problem()));
        }
        json.add("unconfirmed", changes(result.unconfirmed()));
        JsonArray attempts = new JsonArray();
        for (Attempt attempt : result.attempts()) {
            JsonObject item = new JsonObject();
            item.addProperty("tried", attempt.tried());
            item.addProperty("result", attempt.result());
            attempts.add(item);
        }
        json.add("attempts", attempts);
        if (result.details() != ResultDetails.NONE) {
            JsonElement details = DETAILS.toJsonTree(result.details());
            preserveChainMiningNullReason(details);
            json.add("details", details);
        }
        return json;
    }

    // 全部连上且无被拒时 chain_mining.not_chained_reason 显式保留为 null，不随 Gson 默认空值省略被删掉。
    private static void preserveChainMiningNullReason(JsonElement details) {
        if (!details.isJsonObject()) return;
        JsonElement chain = details.getAsJsonObject().get("chain_mining");
        if (chain != null && chain.isJsonObject() && !chain.getAsJsonObject().has("not_chained_reason")) {
            chain.getAsJsonObject().add("not_chained_reason", JsonNull.INSTANCE);
        }
    }

    /**
     * 目标运行的默认样子：结束了的结果只留结论、问题与小块事实，大块证据折起来列进 result.folded，
     * 用 goal(get, goal_id, path) 按路径读。goal 查到的、events 带 goal_id 附上的都是这一种；
     * execute 当场做完的只读报告是 LLM 要的那份报告本身，照原样整份给（{@link #goalRun}）。
     */
    static JsonObject goalRunFolded(GoalRun run, Question pending, String doing) {
        JsonObject json = goalRun(run, pending, doing);
        if (json.has("result")) {
            json.add("result", FoldedEvidence.fold(json.getAsJsonObject("result")));
        }
        return json;
    }

    /**
     * 当场返回的只读目标结果：整份装得进单次工具回包预算就原样交出，超出预算时按 {@link FoldedEvidence} 自动折起大块明细，
     * 让调用方凭返回的 {@code goal_id} 与 {@code folded} 路径分页读全，不再整包退回 {@code too_large}。
     */
    static JsonObject goalRunWithinBudget(GoalRun run, Question pending, String doing, int maxChars) {
        JsonObject json = goalRun(run, pending, doing);
        if (json.has("result") && ToolCatalog.GSON.toJson(json).length() > maxChars) {
            json.add("result", FoldedEvidence.fold(json.getAsJsonObject("result")));
        }
        return json;
    }

    /**
     * 目标运行：LLM 用 goal 查到的样子。
     *
     * @param pending 此刻在等的问题（sequence 时是正在跑的那一步的问题）；没有时为 null
     * @param doing   此刻在做什么的一句话；已经结束时为 null
     */
    public static JsonObject goalRun(GoalRun run, Question pending, String doing) {
        JsonObject json = new JsonObject();
        json.addProperty("goal_id", run.id());
        json.addProperty("ability", run.goal().ability());
        if (run.goal().purpose() != null) {
            json.addProperty("purpose", run.goal().purpose());
        }
        json.addProperty("state", lower(run.state()));
        if (run.stopUnconfirmed()) json.addProperty("stop_unconfirmed", true);
        if (run.unfinished() && !run.interrupted().isEmpty()) {
            JsonArray progress = new JsonArray();
            run.interrupted().forEach(item -> progress.add(result(item)));
            json.add("interrupted", progress);
        }
        if (!run.goal().steps().isEmpty()) {
            JsonObject step = new JsonObject();
            step.addProperty("index", run.stepIndex());
            step.addProperty("total", run.goal().steps().size());
            json.add("step", step);
        }
        if (pending != null) {
            json.add("question", question(pending));
        }
        if (doing != null && run.state() != GoalRunState.FINISHED) {
            json.addProperty("doing", doing);
        }
        if (run.result() != null) {
            json.add("result", result(run.result()));
        }
        return json;
    }

    /** 问题：为什么问、问什么、可选的回答（回答时交回选项的 id）。 */
    public static JsonObject question(Question question) {
        JsonObject json = new JsonObject();
        json.addProperty("reason", lower(question.reason()));
        json.addProperty("text", question.text());
        JsonArray options = new JsonArray();
        for (Question.Option option : question.options()) {
            JsonObject item = new JsonObject();
            item.addProperty("id", option.id());
            item.addProperty("meaning", option.meaning());
            options.add(item);
        }
        json.add("options", options);
        return json;
    }

    /** 任务事件：序号、发生了什么、哪个目标、一句话，结束时附结果状态与角色的一行自身摘要。 */
    public static JsonObject event(TaskEvent event) {
        JsonObject json = new JsonObject();
        json.addProperty("cursor", event.cursor());
        if (event.playId() != null) json.addProperty("play_id", event.playId());
        if (event.revision() > 0) json.addProperty("revision", event.revision());
        json.addProperty("kind", lower(event.kind()));
        // 与目标无关的事件不带 goal_id；死亡恢复决策的编号是负数（-2 起），也是一条能按编号回答的记录，照样带上。
        if (event.goalRunId() != TaskEventLog.NO_GOAL) {
            json.addProperty("goal_id", event.goalRunId());
        }
        // 目标的事件带上是哪个能力（和 execute 时传的一样，sequence 的一步是那一步的）：宿主按字段认，不解析消息开头。
        if (event.ability() != null) {
            json.addProperty("ability", event.ability());
        }
        json.addProperty("message", event.message());
        if (event.status() != null) {
            json.addProperty("status", lower(event.status()));
        }
        // 目标或某一步结束时附的一行自身摘要：在哪、血、饱食、氧气、主手、开着的界面；背包看 observe(self)。
        if (event.selfBrief() != null) {
            json.addProperty("self_brief", event.selfBrief());
        }
        // sequence 的一步做完时，后面此刻不用走路就能做的那几步：第几步、能力、目的、怎么弄。先后由 LLM 自己定。
        if (!event.readyNow().isEmpty()) {
            JsonArray ready = new JsonArray();
            for (TaskEvent.ReadyStep step : event.readyNow()) {
                JsonObject entry = new JsonObject();
                entry.addProperty("step", step.step());
                entry.addProperty("ability", step.ability());
                if (step.purpose() != null && !step.purpose().isBlank()) entry.addProperty("purpose", step.purpose());
                entry.addProperty("how", step.how());
                ready.add(entry);
            }
            json.add("ready_now", ready);
        }
        // 附带的结构化事实按发事件一侧给的字段名整份挂上，和结果细节同一种转法（小写下划线）；
        // 没给字段名的各字段直接铺在事件上（计时到点的 timer_id、note），宿主按字段认，不盖掉事件自己的字段。
        if (event.facts() != null) {
            JsonElement facts = DETAILS.toJsonTree(event.facts());
            if (event.facts().field() != null) {
                json.add(event.facts().field(), facts);
            } else {
                facts.getAsJsonObject().entrySet().forEach(entry -> {
                    if (!json.has(entry.getKey())) json.add(entry.getKey(), entry.getValue());
                });
            }
        }
        return json;
    }

    private static JsonObject problem(Problem problem) {
        JsonObject json = new JsonObject();
        json.addProperty("kind", problem.kind().name());
        json.addProperty("message", problem.message());
        // 任务层没写建议时按种类给一句通用的下一步：小模型看到"卡住了"后面没有话，会原样重发或当 MCP 坏了。
        json.addProperty("suggestion", ProblemAdvice.suggestionFor(problem));
        return json;
    }

    private static JsonArray changes(List<Change> changes) {
        JsonArray array = new JsonArray();
        for (Change change : changes) {
            JsonObject item = new JsonObject();
            item.addProperty("kind", lower(change.kind()));
            item.addProperty("what", change.what());
            item.addProperty("count", change.count());
            if (change.note() != null) {
                item.addProperty("note", change.note());
            }
            // 其中几件是调用方预留着的：下令的目标不够才动预留的，动了就说，预留也跟着扣了。
            if (change.fromReserved() > 0) {
                item.addProperty("from_reserved", change.fromReserved());
            }
            array.add(item);
        }
        return array;
    }

    private static JsonElement texts(List<String> values) {
        JsonArray array = new JsonArray();
        values.forEach(array::add);
        return array;
    }

    static String lower(Enum<?> value) {
        return value.name().toLowerCase(Locale.ROOT);
    }
}
