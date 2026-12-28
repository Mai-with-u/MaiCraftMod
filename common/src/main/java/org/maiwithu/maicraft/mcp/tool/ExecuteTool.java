// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.mcp.tool;

import com.google.gson.JsonObject;
import org.maiwithu.maicraft.behavior.perception.looking.LooksAfterReading;
import org.maiwithu.maicraft.behavior.perception.looking.PointsAt;
import org.maiwithu.maicraft.behavior.perception.looking.WhatWasRead;
import org.maiwithu.maicraft.game.world.ReadsLocalizedNames;
import org.maiwithu.maicraft.kernel.ability.AbilityRegistry;
import org.maiwithu.maicraft.kernel.ability.ExecutionMode;
import org.maiwithu.maicraft.kernel.ability.GoalEstimate;
import org.maiwithu.maicraft.kernel.ability.GoalEstimates;
import org.maiwithu.maicraft.kernel.ability.GoalEstimates.StepEstimate;
import org.maiwithu.maicraft.kernel.goal.DocumentGoalRunStore;
import org.maiwithu.maicraft.kernel.goal.Goal;
import org.maiwithu.maicraft.kernel.goal.GoalRequests;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.kernel.goal.GoalRun;
import org.maiwithu.maicraft.kernel.goal.GoalRunTable;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;

/**
 * execute：开始做一件事。不是 Minecraft 的 /execute 命令。
 *
 * <p>控制角色的目标交给目标运行表，核对主目标占用与明确替换的条件；马上返回目标编号，
 * 进展用 events 等、用 goal 查。只读分析、只改记忆的目标当场做完，结果直接返回，不打断手上的活。
 *
 * <p>{@code dry_run=true} 只检查目标、不动手，返回一个计划编号和一份估算（此刻要花多大功夫）；之后用 {@code plan_id}
 * 执行同一个目标。下达 sequence 时回复也带一份逐步的估算，不等附近扫完，LLM 看到后面某步便宜得多可以取消重排。
 */
public final class ExecuteTool implements McpTool {
    /** 检查过的计划最多留几份；LLM 一般检查完马上执行，留太多没有意义。 */
    static final int KEPT_PLANS = 32;
    /** dry_run 估算时附近还没扫完最多等多久：和拿东西动手前等扫描的五秒一样。 */
    static final long ESTIMATE_WAIT_MILLIS = 5_000;
    /** 等扫描时隔多久再估一次。 */
    static final long ESTIMATE_RETRY_MILLIS = 250;
    /** 跨真实游戏刻执行的只读旁路目标（如机器查看等 ME 网汇总）最多等待多久（毫秒）。 */
    static final long ASIDE_WAIT_MILLIS = 8_000;
    /** 在 MCP 工作线程上轮询异步旁路目标终态的间隔（约 1 游戏刻，避免空转占满客户端线程）。 */
    static final long ASIDE_POLL_MILLIS = 50;
    /** 旁路只读报告原样展开的字符预算：留出外层信封与 notes 余量，超预算自动折起大块证据防触发 too_large。 */
    static final int ASIDE_INLINE_CHAR_BUDGET = ToolDispatcher.MAX_REPLY_CHARS - 2_048;
    /** 旁路目标在客户端线程上的一次状态采样：未落定时 finishedJson 为 null，已落定时已在客户端线程序列化完毕。 */
    private record AsidePoll(long runId, String playId, JsonObject finishedJson) {}

    private final AbilityRegistry registry;
    private final GoalReader reader;
    private final GoalRunTable table;
    private final GameThread gameThread;
    private final GoalEstimates estimates;
    /** 只读能力出完报告告诉闲时看：报告指着世界里的地方（看的那片机器、读的那一栋），角色闲着时顺着看过去。 */
    private final LooksAfterReading looks;
    private final long asideWaitMillis;
    private final long asidePollMillis;
    /** 该账号此刻被服务端 MaiCraft 白名单拒绝时为真：控制角色的目标当场回 not_whitelisted。 */
    private final BooleanSupplier whitelistDenied;
    /** 计划只对应预检时的现场，不能照着前一个世界的观察编号动手。 */
    private record Plan(Goal goal, String playId) {}

    private final Map<String, Plan> plans = new LinkedHashMap<>() {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Plan> eldest) {
            return size() > KEPT_PLANS;
        }
    };

    public ExecuteTool(AbilityRegistry registry, GoalRunTable table, GameThread gameThread) {
        this(registry, table, gameThread, LooksAfterReading.NONE);
    }

    /** @param looks 只读能力出完报告告诉闲时看；不演的给 {@link LooksAfterReading#NONE} */
    public ExecuteTool(AbilityRegistry registry, GoalRunTable table, GameThread gameThread, LooksAfterReading looks) {
        this(registry, table, gameThread, looks, ReadsLocalizedNames.NONE);
    }

    /** @param localizedNames 当前游戏语言的名称读取接口：入参里写了中文名时自动反查标准英文 ID */
    public ExecuteTool(AbilityRegistry registry, GoalRunTable table, GameThread gameThread,
                       LooksAfterReading looks, ReadsLocalizedNames localizedNames) {
        this(registry, table, gameThread, looks, localizedNames, ASIDE_WAIT_MILLIS, ASIDE_POLL_MILLIS);
    }

    /**
     * @param whitelistDenied 该账号此刻是否被服务端 MaiCraft 白名单拒绝：拒绝时控制角色的目标当场回 not_whitelisted，
     *                        不下达注定失败的目标；纯服务端模式给 false
     */
    public ExecuteTool(AbilityRegistry registry, GoalRunTable table, GameThread gameThread,
                       LooksAfterReading looks, ReadsLocalizedNames localizedNames, BooleanSupplier whitelistDenied) {
        this(registry, table, gameThread, looks, localizedNames, ASIDE_WAIT_MILLIS, ASIDE_POLL_MILLIS, whitelistDenied);
    }

    ExecuteTool(AbilityRegistry registry, GoalRunTable table, GameThread gameThread, LooksAfterReading looks,
            long asideWaitMillis, long asidePollMillis) {
        this(registry, table, gameThread, looks, ReadsLocalizedNames.NONE, asideWaitMillis, asidePollMillis);
    }

    ExecuteTool(AbilityRegistry registry, GoalRunTable table, GameThread gameThread, LooksAfterReading looks,
            ReadsLocalizedNames localizedNames, long asideWaitMillis, long asidePollMillis) {
        this(registry, table, gameThread, looks, localizedNames, asideWaitMillis, asidePollMillis, () -> false);
    }

    private ExecuteTool(AbilityRegistry registry, GoalRunTable table, GameThread gameThread, LooksAfterReading looks,
            ReadsLocalizedNames localizedNames, long asideWaitMillis, long asidePollMillis,
            BooleanSupplier whitelistDenied) {
        this.looks = Objects.requireNonNull(looks, "looks");
        this.registry = Objects.requireNonNull(registry, "registry");
        this.reader = new GoalReader(registry, Objects.requireNonNull(localizedNames, "localizedNames"));
        this.table = Objects.requireNonNull(table, "table");
        this.gameThread = Objects.requireNonNull(gameThread, "gameThread");
        this.estimates = new GoalEstimates(registry);
        this.asideWaitMillis = Math.max(1L, asideWaitMillis);
        this.asidePollMillis = Math.max(1L, asidePollMillis);
        this.whitelistDenied = Objects.requireNonNull(whitelistDenied, "whitelistDenied");
    }

    @Override public String name() {
        return ToolCatalog.EXECUTE;
    }

    @Override public JsonObject call(JsonObject arguments) {
        RequestCheck check = new RequestCheck();
        check.rejectUnknownFields(arguments, "", List.of("goal", "dry_run", "plan_id", "request_key", "play_id", "replace"));
        Boolean dryRun = check.bool(arguments, "dry_run", "dry_run");
        String planId = check.text(arguments, "plan_id", "plan_id", false);
        String requestKey = check.text(arguments, "request_key", "request_key", false);
        GoalControl control = GoalControl.read(check, arguments, !Boolean.TRUE.equals(dryRun));
        if (planId != null && Boolean.TRUE.equals(dryRun)) {
            check.error("plan_id", "预检需要给出目标，不能执行已有计划", "goal");
        }
        boolean hasGoal = arguments.has("goal") && !arguments.get("goal").isJsonNull();
        if (hasGoal == (planId != null)) {
            check.error(hasGoal ? "plan_id" : "goal", "goal 和 plan_id 要给一个，且只给一个", "新目标给 goal；执行检查过的计划给 plan_id");
        }
        if (!check.ok()) {
            return ToolReply.error(ErrorCode.INVALID_PARAMETER, "参数有 " + check.errors().size() + " 处问题",
                    check.errors(), null);
        }
        String content = requestKey == null ? null : GoalControl.content(name(), arguments);
        if (planId != null) return start(null, planId, control, requestKey, content, check.notes());
        GoalReader.Reading reading = reader.read(arguments.get("goal"));
        List<String> notes = concat(check.notes(), reading.notes());
        if (!reading.ok()) {
            return ToolReply.error(reading.code(), "目标有 " + reading.errors().size() + " 处问题", reading.errors(), null);
        }
        // 控制角色的目标要存盘才能暂停、提问和重启后恢复：存不下的大图纸当场按参数问题拒，说清怎么改，
        // 不等下达后存盘失败只回一句程序错误。只读分析、只改记忆的（design 本身）当场做完，不受这条限制。
        if (controlsPlayer(reading.goal())) {
            Optional<String> tooLarge = DocumentGoalRunStore.tooLargeToSave(reading.goal());
            if (tooLarge.isPresent()) return ToolReply.error(ErrorCode.INVALID_PARAMETER, tooLarge.get());
        }
        if (Boolean.TRUE.equals(dryRun)) {
            JsonObject data = new JsonObject();
            data.addProperty("plan_id", keepPlan(reading.goal()));
            data.addProperty("ability", reading.goal().ability());
            data.addProperty("checked", "目标的写法、参数、目标对象与许可都没有问题");
            data.add("estimate", estimate(reading.goal(), true));
            return ToolReply.ok(data, notes, null);
        }
        return start(reading.goal(), null, control, requestKey, content, notes);
    }

    // 控制角色的目标：成为主目标的，和插一下做完就让回去的。按这一次的目标问能力，和下达时内核的判断一致。
    private boolean controlsPlayer(Goal goal) {
        ExecutionMode mode = registry.find(goal.ability()).orElseThrow().modeFor(goal);
        return mode == ExecutionMode.CONTROLS_PLAYER || mode == ExecutionMode.CUTS_IN;
    }

    /** 受理当刻只带出不可变的目标和已经序列化的处境。 */
    private record Start(Goal goal, JsonObject launch, AsidePoll aside, JsonObject error) {}

    private JsonObject start(Goal input, String planId, GoalControl control, String key, String content,
                             List<String> notes) {
        Start start = gameThread.call(context -> admit(context, input, planId, control, key, content));
        if (start.error() != null) return start.error();
        Goal goal = start.goal();
        if (start.aside() != null) {
            return ToolReply.ok(awaitAside(start.aside()), notes, null);
        }
        JsonObject data = start.launch();
        if (!goal.steps().isEmpty()) data.add("estimate", estimate(goal, false));
        JsonObject wait = new JsonObject();
        wait.add("goal_id", data.get("goal_id"));
        wait.addProperty("wait_ms", EventsTool.DEFAULT_WAIT_MS);
        return ToolReply.ok(data, notes, ToolReply.next(ToolCatalog.EVENTS, wait));
    }

    // 计划只在首次受理时取走。相同请求先返回原目标，不能重复执行记忆写入或插入动作。
    private Start admit(TickContext context, Goal input, String planId, GoalControl control, String key,
                        String content) {
        table.checkPlay(control.playId());
        Goal goal = planId == null ? input : peekPlan(planId);
        if (key == null || table.requests().disposition(key) == GoalRequests.Disposition.UNKNOWN) {
            if (goal == null) return new Start(null, null, null, ToolReply.error(ErrorCode.UNKNOWN_ID,
                    "没有编号为 " + planId + " 的计划，或者已经执行过；重新 dry_run 一次"));
            if (controlsPlayer(goal) && whitelistDenied.getAsBoolean()) {
                return new Start(null, null, null, ToolReply.error(ErrorCode.NOT_WHITELISTED,
                        ErrorCode.NOT_WHITELISTED.defaultMessage()));
            }
        }
        GoalRequests.Acceptance result = table.requests().apply(key, content, () -> {
            if (controlsPlayer(goal)) return table.launch(goal, control.replace()).run().id();
            if (control.replace() != null) throw new GoalRunTable.WrongGoalRunState("这次不控制角色，去掉 replace");
            return table.runAside(goal, context).id();
        }, true, control.replace());
        if (planId != null && !result.repeated()) takePlan(planId);
        GoalRun run = table.find(result.id()).orElseThrow(() -> new GoalRunTable.UnknownGoalRun(result.id()));
        if (!controlsPlayer(run.goal())) return new Start(run.goal(), null, snapshotAside(run), null);
        JsonObject data = GoalControl.effects(table, launchReply(run, result.repeated()), key, control.replace());
        return new Start(run.goal(), data, null, null);
    }

    // 重发请求可能命中早已做完的目标，插入的动作也可能当场被拒。报结束时要同时给出当次结果。
    private JsonObject launchReply(GoalRun run, boolean repeated) {
        JsonObject data;
        if (run.unfinished()) {
            data = new JsonObject();
            data.addProperty("goal_id", run.id());
            data.addProperty("ability", run.goal().ability());
            data.addProperty("state", ResultJson.lower(run.state()));
        } else {
            data = ResultJson.goalRunFolded(run, null, null);
        }
        GoalControl.describe(table, run, data);
        if (repeated) data.addProperty("repeated", true);
        return data;
    }

    // 启动旁路只读目标并在需要跨真实游戏刻等网回包时于 MCP 工作线程轮询至落定：
    // GoalRun 仅在游戏主线程读写与序列化；轮询期容忍瞬时 GameThread.Busy；超时或线程被中断时在游戏主线程
    // 显式取消并移出旁路运行表后再取终态 JSON，杜绝残留孤儿任务或返回未完结半成品。
    private JsonObject awaitAside(AsidePoll first) {
        if (first.finishedJson() != null) return first.finishedJson();
        long runId = first.runId();
        long deadline = System.currentTimeMillis() + asideWaitMillis;
        boolean interrupted = false;
        while (System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(asidePollMillis);
            } catch (InterruptedException caught) {
                interrupted = true;
                break;
            }
            try {
                AsidePoll polled = gameThread.call(context -> {
                    // 跨刻等待期间可能已换世界，不能读取另一个角色碰巧同号的结果。
                    table.checkPlay(first.playId());
                    return table.find(runId).map(this::snapshotAside).orElse(null);
                });
                if (polled == null) break;
                if (polled.finishedJson() != null) return polled.finishedJson();
            } catch (GameThread.Busy transientBusy) {
                // 游戏主线程瞬时繁忙：在截止时间前继续下一轮采样，不误中断正在等回包的旁路目标。
            }
        }
        // 中断退出时先在清除中断位状态下把取消请求送到游戏主线程，收尾完毕后再恢复当前线程中断标记。
        try {
            return cancelAsideOnGameThread(first);
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    // 在游戏主线程安全采样旁路目标：未完成时只带出编号，已完成时同步通知闲时看并当场序列化成不可变 JSON；
    // 回包超过单次上限预算时自动按 FoldedEvidence 折起大块明细，保留总数与分页路径而不整包触发 too_large。
    private AsidePoll snapshotAside(GoalRun run) {
        if (run.unfinished()) return new AsidePoll(run.id(), table.playId(), null);
        notifyLookIfFinished(run);
        JsonObject data = ResultJson.goalRunWithinBudget(run, null, null, ASIDE_INLINE_CHAR_BUDGET);
        return new AsidePoll(run.id(), table.playId(), GoalControl.describe(table, run, data));
    }

    // 只有游戏线程实际完成取消才能报告终态。离线、繁忙或详情回收由调用方按请求键核实。
    private JsonObject cancelAsideOnGameThread(AsidePoll first) {
        for (int attempt = 0; ; attempt++) {
            try {
                return gameThread.call(context -> {
                    table.checkPlay(first.playId());
                    GoalRun run = table.cancelAside(first.runId())
                            .orElseThrow(() -> new GoalRunTable.UnknownGoalRun(first.runId()));
                    return snapshotAside(run).finishedJson();
                });
            } catch (GameThread.Busy transientBusy) {
                if (attempt >= 2) throw transientBusy;
            }
        }
    }

    // 报告指着世界里的地方：角色闲着时从左到右扫过那片机器、那一栋，报告照旧当场返回。
    private void notifyLookIfFinished(GoalRun run) {
        if (!run.unfinished() && run.result() != null && run.result().details() instanceof PointsAt points) {
            WhatWasRead pointed = WhatWasRead.pointedAt(points);
            if (pointed != null) looks.justRead(pointed);
        }
    }

    // 估算在游戏主线程上问价；dry_run 时附近还没扫完就隔一会儿再估，最多等 5 秒（在 MCP 请求线程上等，不卡游戏）。
    // 角色不在世界里、游戏主线程忙时如实说估不了，不影响检查与下达。
    private JsonObject estimate(Goal goal, boolean waitForScans) {
        long deadline = System.currentTimeMillis() + ESTIMATE_WAIT_MILLIS;
        while (true) {
            JsonObject json;
            boolean stillLooking;
            try {
                if (goal.steps().isEmpty()) {
                    GoalEstimate single = gameThread.call(context -> estimates.single(goal, context));
                    json = EstimateJson.of(single);
                    stillLooking = single.stillLooking();
                } else {
                    List<StepEstimate> steps = gameThread.call(context -> estimates.steps(goal, 0, context));
                    json = EstimateJson.steps(steps);
                    stillLooking = steps.stream().anyMatch(StepEstimate::stillLooking);
                }
            } catch (GameThread.NotInWorld | GameThread.Busy unavailable) {
                return EstimateJson.of(GoalEstimate.unknown(goal.ability(), "此刻估不了：" + unavailable.getMessage()));
            }
            if (!waitForScans || !stillLooking || System.currentTimeMillis() >= deadline) return json;
            try {
                Thread.sleep(ESTIMATE_RETRY_MILLIS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return json;
            }
        }
    }

    private synchronized String keepPlan(Goal goal) {
        String id = "p" + UUID.randomUUID().toString().substring(0, 8);
        plans.put(id, new Plan(goal, table.playId()));
        return id;
    }

    private synchronized Goal peekPlan(String id) {
        Plan plan = plans.get(id);
        if (plan == null) return null;
        table.checkPlay(plan.playId());
        return plan.goal();
    }

    /** 计划只能执行一次：执行后从表里拿掉，重复执行要重新检查。 */
    private synchronized void takePlan(String id) {
        plans.remove(id);
    }

    private static List<String> concat(List<String> first, List<String> second) {
        if (first.isEmpty()) return second;
        if (second.isEmpty()) return first;
        return Stream.concat(first.stream(), second.stream()).toList();
    }
}
