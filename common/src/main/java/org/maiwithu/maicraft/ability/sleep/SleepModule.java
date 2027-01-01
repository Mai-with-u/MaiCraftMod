// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.sleep;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.function.Supplier;

import java.util.List;

import net.minecraft.core.BlockPos;

import org.maiwithu.maicraft.behavior.survival.beds.BedCandidate;
import org.maiwithu.maicraft.behavior.survival.beds.BedChooser;
import org.maiwithu.maicraft.behavior.survival.beds.BedScanner;
import org.maiwithu.maicraft.behavior.survival.beds.BedTrips;
import org.maiwithu.maicraft.behavior.experience.AttemptCollector;
import org.maiwithu.maicraft.behavior.survival.beds.RestCosts;
import org.maiwithu.maicraft.behavior.survival.beds.ClientBedPlacer;
import org.maiwithu.maicraft.behavior.survival.beds.LiveBedFinder;
import org.maiwithu.maicraft.behavior.survival.beds.PlacesBed;
import org.maiwithu.maicraft.behavior.survival.beds.SleepRules;
import org.maiwithu.maicraft.behavior.acquire.mining.CollectsBlocks;
import org.maiwithu.maicraft.behavior.acquire.OffhandContents;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemNeeds;
import org.maiwithu.maicraft.behavior.approach.BringsPlayerClose;
import org.maiwithu.maicraft.behavior.permission.Protection;
import org.maiwithu.maicraft.behavior.permission.ReadsRememberedPlaces;
import org.maiwithu.maicraft.behavior.worldmemory.WorldMemory;
import org.maiwithu.maicraft.behavior.survival.night.AutoSleep;
import org.maiwithu.maicraft.behavior.survival.night.NightfallNeed;
import org.maiwithu.maicraft.behavior.inventory.hands.ClientMovesToMainhand;
import org.maiwithu.maicraft.behavior.travel.planning.DestinationResolver;
import org.maiwithu.maicraft.behavior.interaction.Interactions;
import org.maiwithu.maicraft.game.interaction.OverlayMessages;
import org.maiwithu.maicraft.game.player.BackpackView;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.world.BlockScanService;
import org.maiwithu.maicraft.game.world.BlockVisibilityTable;
import org.maiwithu.maicraft.game.world.RespawnPoint;
import org.maiwithu.maicraft.game.world.WorldTime;
import org.maiwithu.maicraft.kernel.ability.AbilityDoc;
import org.maiwithu.maicraft.kernel.ability.AbilityModule;
import org.maiwithu.maicraft.kernel.ability.AbilitySpec;
import org.maiwithu.maicraft.kernel.ability.EstimationState;
import org.maiwithu.maicraft.kernel.ability.EstimatesGoal;
import org.maiwithu.maicraft.kernel.ability.ExecutionMode;
import org.maiwithu.maicraft.kernel.ability.GoalEstimate;
import org.maiwithu.maicraft.kernel.ability.GoalEstimate.Effort;
import org.maiwithu.maicraft.kernel.ability.Listing;
import org.maiwithu.maicraft.kernel.goal.AfterTask;
import org.maiwithu.maicraft.kernel.goal.AbilityHooks;
import org.maiwithu.maicraft.kernel.goal.Goal;
import org.maiwithu.maicraft.kernel.goal.StepContext;
import org.maiwithu.maicraft.kernel.goal.StepDecision;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.goal.TargetKind;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.param.ParamSpec;
import org.maiwithu.maicraft.kernel.param.ParamSpecs;
import org.maiwithu.maicraft.kernel.param.ParamType;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.Task;
import org.maiwithu.maicraft.kernel.task.TaskFactories;
import org.maiwithu.maicraft.kernel.task.TaskInput;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 睡觉能力：找一张能用的床躺下，躺下即完成，不保证睡到天亮。白天不干等：先把今晚的床备好
 * （附近没有、身上没有，就走拿到物品引擎去弄一张），然后以"现在睡不了"结束；
 * 夜里附近没床时放下自带的床，或经拿东西的引擎现做一张（杀羊取毛、合成）再睡。
 * 下界与末地的床会爆炸，直接结束不尝试。
 *
 * <p>能力是薄的：选床、靠近、放床、拿床都组合玩家行为层已有的模型；这里的知识只有
 * 睡觉特有的判断——备不备床、现在睡不睡得、床从哪来。夜间自动休息（生存需求）复用
 * 同一套选床与躺下流程，从这里拿判断与任务。
 */
public final class SleepModule implements AbilityModule, EstimatesGoal, NightfallNeed.NightRestMoves,
        NightfallNeed.PreparesNightBed {

    private final Supplier<PlayerContext> context;
    private final BedTrips trips;
    private final LiveBedFinder beds;
    private final PlacesBed placer;
    private final ItemNeeds obtain;
    private final BringsPlayerClose approaches;
    private final CollectsBlocks collects;
    private final ReadsRememberedPlaces rememberedPlaces;
    private final DestinationResolver destinations;
    /** 动作栏的读取接口：原版拒绝入睡时把为什么写在这里，躺下的确认靠它认出这一下没生效。 */
    private final Supplier<OverlayMessages.Shown> actionBar;
    private final Interactions interactions;
    /** 夜里自动去睡的开关：operation=auto_off / auto_on 改它，夜晚生存需求读它。 */
    private final AutoSleep autoSleep;
    /** 可睡窗口的读缝：生产实现经双端世界入口读取，避免纯服务端模式下判可睡时间时报空。 */
    private final SleepTask.ReadsSleepWindow sleepWindow =
            moment -> moment.player() != null && moment.player().gameLevel() != null
                    && WorldTime.canAttemptSleep(moment.player().gameLevel());
    /** 本夜试过且睡不上的床：夜休任务来来去去，黑名单跟夜晚走，跨天清空。 */
    private final Set<BlockPos> nightTriedBeds = new HashSet<>();
    private long nightTriedDayIndex = -1;
    /** 白天结论的宽限账：每个睡觉目标上一次白天评估所在的刻（按目标实例记账，结论即清）。 */
    private final Map<Goal, Long> daytimeEvaluatedAt = new IdentityHashMap<>();
    /** 夜休失败上报的节流：同一夜同一句"没睡成"只报第一次（实机 10-16 一晚灌了 53 条），记忆跨任务活着。 */
    private final NightRestReports nightRestReports;
    /** 真实重生点的读数接口：选床比较、估算的 how 与夜休收场都按它说，读不到就说读不到。 */
    private final Supplier<RespawnPoint.Reading> respawnReadings;
    private final AttemptCollector attempts;

    public SleepModule(Supplier<PlayerContext> context, BlockScanService scans, Protection protection,
            BackpackView backpack, OffhandContents offhand,
            Interactions interactions, BringsPlayerClose approaches, CollectsBlocks collects,
            WorldMemory rememberedPlaces, DestinationResolver destinations,
            ItemNeeds obtain, Supplier<OverlayMessages.Shown> actionBar, BlockVisibilityTable blockSight) {
        this(context, scans, protection, backpack, offhand, interactions, approaches, collects, rememberedPlaces,
                destinations, obtain, actionBar, new AutoSleep(), blockSight, () -> null, new BedTrips());
    }

    /** @param autoSleep 夜里自动去睡的开关，与夜晚生存需求共用一份 */
    public SleepModule(Supplier<PlayerContext> context, BlockScanService scans, Protection protection,
            BackpackView backpack, OffhandContents offhand,
            Interactions interactions, BringsPlayerClose approaches, CollectsBlocks collects,
            WorldMemory rememberedPlaces, DestinationResolver destinations,
            ItemNeeds obtain, Supplier<OverlayMessages.Shown> actionBar, AutoSleep autoSleep,
            BlockVisibilityTable blockSight) {
        this(context, scans, protection, backpack, offhand, interactions, approaches, collects, rememberedPlaces,
                destinations, obtain, actionBar, autoSleep, blockSight, () -> null, new BedTrips());
    }

    /** @param respawnReadings 真实重生点的读数接口：客户端由本机集成服务端线程读，纯服务端按角色直接读 */
    public SleepModule(Supplier<PlayerContext> context, BlockScanService scans, Protection protection,
            BackpackView backpack, OffhandContents offhand,
            Interactions interactions, BringsPlayerClose approaches, CollectsBlocks collects,
            WorldMemory rememberedPlaces, DestinationResolver destinations,
            ItemNeeds obtain, Supplier<OverlayMessages.Shown> actionBar, AutoSleep autoSleep,
            BlockVisibilityTable blockSight, Supplier<RespawnPoint.Reading> respawnReadings, BedTrips trips) {
        this(context, scans, protection, backpack, offhand, interactions, approaches, collects, rememberedPlaces,
                destinations, obtain, actionBar, autoSleep, blockSight, respawnReadings, trips,
                AttemptCollector.disabled());
    }

    /** 生产路径另接夜休尝试收集入口；默认构造保留给只测原行为的离线替身。 */
    public SleepModule(Supplier<PlayerContext> context, BlockScanService scans, Protection protection,
            BackpackView backpack, OffhandContents offhand,
            Interactions interactions, BringsPlayerClose approaches, CollectsBlocks collects,
            WorldMemory rememberedPlaces, DestinationResolver destinations,
            ItemNeeds obtain, Supplier<OverlayMessages.Shown> actionBar, AutoSleep autoSleep,
            BlockVisibilityTable blockSight, Supplier<RespawnPoint.Reading> respawnReadings, BedTrips trips,
            AttemptCollector attempts) {
        // 夜休走完的路要能在下次进世界时继续给选床和估算共用。
        this.trips = Objects.requireNonNull(trips);
        this.autoSleep = Objects.requireNonNull(autoSleep, "autoSleep");
        this.context = Objects.requireNonNull(context, "context");
        this.nightRestReports = new NightRestReports(() -> {
            PlayerContext current = context.get();
            return current == null || current.gameLevel() == null
                    ? -1 : WorldTime.dayIndexOf(current.gameLevel().getDayTime());
        });
        // 找床也看世界记忆里自己睡过的床，躺下后记住这一张；现场扫描命中的床先过视线闸。
        this.beds = new LiveBedFinder(context, scans, protection, backpack, offhand, rememberedPlaces, blockSight);
        this.interactions = Objects.requireNonNull(interactions, "interactions");
        this.placer = new ClientBedPlacer(interactions,
                new ClientMovesToMainhand(context), context, protection);
        this.obtain = Objects.requireNonNull(obtain, "obtain");
        this.approaches = Objects.requireNonNull(approaches, "approaches");
        this.collects = Objects.requireNonNull(collects, "collects");
        this.rememberedPlaces = Objects.requireNonNull(rememberedPlaces, "rememberedPlaces");
        this.destinations = Objects.requireNonNull(destinations, "destinations");
        this.actionBar = Objects.requireNonNull(actionBar, "actionBar");
        this.respawnReadings = Objects.requireNonNull(respawnReadings, "respawnReadings");
        this.attempts = Objects.requireNonNull(attempts, "attempts");
    }

    @Override
    public AbilitySpec spec() {
        return new AbilitySpec("maicraft:sleep", "找一张床躺下睡觉，白天会先备好今晚的床再报告睡不了；"
                        + "也能开、关、查夜里自动去睡（默认开）",
                AbilityDoc.forAbility("sleep"),
                ParamSpecs.of(
                        ParamSpec.of("operation", ParamType.CHOICE).defaultValue("sleep")
                                .choices("sleep", "auto_on", "auto_off", "auto_status")
                                .doc("sleep 现在去睡（默认）/ auto_off 临时关掉夜里自动去睡（有人说晚上别睡或今晚守夜时用，到期自己恢复）"
                                        + " / auto_on 打开 / auto_status 查开没开与剩余秒数").build(),
                        ParamSpec.of("max_seconds", ParamType.INTEGER)
                                .range(AutoSleep.MIN_OFF_SECONDS, AutoSleep.MAX_OFF_SECONDS)
                                .defaultValue(AutoSleep.DEFAULT_OFF_SECONDS)
                                .doc("配合 operation=auto_off：临时关掉多少秒（游戏时间，默认 1200 秒即一个完整昼夜，到期自动恢复为开）").build()),
                Set.of(TargetKind.HERE, TargetKind.LANDMARK, TargetKind.POSITION, TargetKind.SEEN),
                ExecutionMode.CONTROLS_PLAYER,
                Set.of(), List.of(), Listing.LISTED);
    }

    @Override
    public StepDecision decide(StepContext step) {
        // 开关夜里自动去睡：当场改好就结束，不用进游戏动手；已经躺下的不叫醒，只管以后的夜里。
        String operation = step.goal().params().has("operation") ? step.goal().params().text("operation") : "sleep";
        switch (operation) {
            case "auto_off" -> {
                long requested = step.goal().params().has("max_seconds")
                        ? step.goal().params().integer("max_seconds")
                        : AutoSleep.DEFAULT_OFF_SECONDS;
                OptionalLong tickNow = currentTick(step);
                long applied = tickNow.isPresent()
                        ? autoSleep.disableForSeconds(tickNow.getAsLong(), requested)
                        : fallbackDisable(requested);
                return finished(TaskResult.builder(TaskResult.Status.DONE,
                                "夜里自动去睡已临时关掉 " + applied + " 秒（游戏时间，到期自己恢复为开）："
                                        + "期间天黑了不会自己找床睡；要提前睡下达 sleep，或用 auto_on 打开")
                        .details(new AutoSleepDetails(false, applied))
                        .build());
            }
            case "auto_on" -> {
                autoSleep.enable();
                return finished(TaskResult.builder(TaskResult.Status.DONE,
                                "夜里自动去睡已开：天黑了有床就在干活间隙自己去睡")
                        .details(new AutoSleepDetails(true, null))
                        .build());
            }
            case "auto_status" -> {
                OptionalLong tickNow = currentTick(step);
                tickNow.ifPresent(autoSleep::tick);
                OptionalLong left = tickNow.isPresent()
                        ? autoSleep.remainingSeconds(tickNow.getAsLong())
                        : OptionalLong.empty();
                Long leftBoxed = left.isPresent() ? left.getAsLong() : null;
                String statusText = autoSleep.enabled() ? "夜里自动去睡开着"
                        : leftBoxed != null ? "夜里自动去睡临时关着（约 " + leftBoxed + " 秒后自动恢复为开）"
                        : "夜里自动去睡关着";
                return finished(TaskResult.builder(TaskResult.Status.DONE, statusText)
                        .details(new AutoSleepDetails(autoSleep.enabled(), leftBoxed))
                        .build());
            }
            default -> {
            }
        }
        PlayerContext current = context.get();
        if (current == null || current.gameLevel() == null) {
            return StepDecision.NOT_READY;
        }
        // 在下界、末地睡会爆炸：不尝试，直接结束并说明，不提问。
        if (SleepRules.bedsExplodeHere(current.gameLevel())) {
            return finished(TaskResult.builder(TaskResult.Status.FAILED, "睡不了：这个维度的床会爆炸")
                    .problem(Problem.of(Problem.Kind.NOT_POSSIBLE_HERE, "这个维度的床会爆炸，睡不了", null))
                    .build());
        }
        // 这一夜已经在这条目标身上睡着过（夜里临时休息代睡了这一觉）：按睡觉动作的实际结算收场，
        // 不再按醒来后的白天现场重新判——醒来当然是白天，会把真睡着误报成"现在睡不了"。
        Optional<TaskResult> slept = sleptSettlement(step.tempTaskResults());
        if (slept.isPresent()) {
            return finished(sleptResult(slept.get()));
        }
        // 白天被叫去睡不干等：先把今晚的床备好，然后报告"现在睡不了"，天黑后夜间自动休息自己去睡。
        if (!WorldTime.canAttemptSleep(current.gameLevel())) {
            return decideForDaytime(step, current);
        }
        Optional<WorldPosition> area = bedArea(step.goal());
        if (area.isEmpty() && step.goal().target() != null) {
            // 给了目标对象却解析不出（地标没记过、观察编号失效）：如实结束，换个说法重新下达。
            return finished(bedAreaUnclear(step));
        }
        // 没给目标对象就在全范围找：夜里附近有床就该去睡，不强迫说清床区。
        return new StepDecision.Run(new SleepInput(area.orElse(null), step.goal().permissions()));
    }

    // 白天的两步：先备床（跑一次备床任务），备好了或备不成，都以"现在睡不了"收场并交代床备好没有。
    private StepDecision decideForDaytime(StepContext step, PlayerContext current) {
        // /time 改动刚交给服务端时，客户端的日子同步晚一拍：第一次评估先不结论，
        // 隔一拍读到新时刻再定，免得拿改动前的白天旧值把夜里睡觉误判成白天睡觉。
        // 同刻的重复评估算同一拍；结论时清账。
        Long evaluatedAt = daytimeEvaluatedAt.get(step.goal());
        long tick = step.tick().gameTick();
        if (!daytimeGraceOver(evaluatedAt, tick)) {
            daytimeEvaluatedAt.put(step.goal(), tick);
            return StepDecision.NOT_READY;
        }
        daytimeEvaluatedAt.remove(step.goal());
        long minutes = SleepRules.minutesUntilSleepable(current.gameLevel());
        String notYet = "现在睡不了，约 " + minutes + " 分钟后可睡";
        boolean bedReady = beds.bedReady(step.tick(), step.goal().permissions().protectedLandmarks());
        if (bedReady) {
            return finished(daytimeResult(notYet, true, null));
        }
        if (step.taskResults().isEmpty()) {
            // 还没备过床：先跑备床，跑完回来重新决定这一步。
            return new StepDecision.Run(new PrepareBedInput(step.goal().permissions()), true);
        }
        // 备床已经跑过：成了就报备好，不成带着备床给的原因结束。
        TaskResult prepare = step.taskResults().get(step.taskResults().size() - 1);
        if (prepare.status() == TaskResult.Status.DONE && beds.bedReady(step.tick(), step.goal().permissions().protectedLandmarks())) {
            return finished(daytimeResult(notYet, true, null));
        }
        return finished(daytimeResult("现在睡不了，也没弄到今晚要睡的床", false,
                prepare.problem() != null ? prepare.problem()
                        : Problem.of(Problem.Kind.NEED_ITEM, "没有床，做床还缺材料", null)));
    }

    /** 白天结论的宽限：首次评估、同刻的重复评估、或与上次隔了不止一拍的（中间跑过别的任务），
     * 都再等一拍；只有恰好隔一拍的复核才带着（已同步的）新读数结论。 */
    static boolean daytimeGraceOver(Long evaluatedAt, long tick) {
        return evaluatedAt != null && tick - evaluatedAt == 1L;
    }

    /**
     * 已经睡着过的结算：结果细节里确认躺下的那一条，取最新的一条。睡没睡着只信睡觉动作的实际结算，
     * 不拿睡前或醒来后的可睡窗口判断冒充——临时休息代睡的那一觉、任务自己睡着的那一觉都在这里认出来。
     */
    static Optional<TaskResult> sleptSettlement(List<TaskResult> results) {
        TaskResult slept = null;
        for (TaskResult result : results) {
            if (result.details() instanceof SleepDetails details && details.enteredSleep()) {
                slept = result;
            }
        }
        return Optional.ofNullable(slept);
    }

    /** 睡着了的收场结论：任务做成了没有，以它实际睡着的事实为准；细节原样带上。 */
    static TaskResult sleptResult(TaskResult sleep) {
        String summary = sleep.details() instanceof SleepDetails details && details.nightSkippedBySleep()
                ? "已经睡过一觉了，夜晚也跳过了"
                : "已经睡过一觉了";
        return TaskResult.builder(TaskResult.Status.DONE, summary)
                .details(sleep.details())
                .build();
    }

    @Override
    public AbilityHooks hooks() {
        return new AbilityHooks() {
            @Override
            public AfterTask afterTask(StepContext step, TaskInput input, TaskResult result) {
                // 任务自己睡着了的：按它自己的结果收场，不动。
                if (result.details() instanceof SleepDetails details && details.enteredSleep()) {
                    return AfterTask.accept(result);
                }
                // 任务没睡着就结束了（醒来后可睡窗口已关这类），但这一夜已经由临时休息睡着过：
                // 目标按实际睡着收场，不拿醒来后的"现在睡不了"冒充结论。
                Optional<TaskResult> slept = sleptSettlement(step.tempTaskResults());
                return slept
                        .map(s -> (AfterTask) AfterTask.replace(new StepDecision.Finish(sleptResult(s))))
                        .orElseGet(() -> AfterTask.accept(result));
            }
        };
    }

    // 白天的收场：以时间不对结束，remaining 写明入睡，细节交代今晚的床备好没有。
    private TaskResult daytimeResult(String summary, boolean bedReady, Problem problem) {
        TaskResult.Builder builder = TaskResult.builder(TaskResult.Status.PARTIAL, summary)
                .remaining("入睡")
                .details(new SleepDetails(false, SleepDetails.BedSource.WORLD, bedReady, false, false));
        if (problem != null) {
            builder.problem(problem);
        }
        return builder.build();
    }

    // 目标对象落成床区：给了就在这片里选床，没给全范围找。
    private Optional<WorldPosition> bedArea(Goal goal) {
        if (goal.target() == null) {
            return Optional.empty();
        }
        var resolution = destinations.resolve(goal.target(), BedChooser.BED_AREA_RADIUS_BLOCKS);
        if (resolution instanceof DestinationResolver.Resolution.Ready ready) {
            return Optional.of(ready.destination().position());
        }
        if (resolution instanceof DestinationResolver.Resolution.AlreadyThere there) {
            return Optional.of(there.spot());
        }
        return Optional.empty();
    }

    // 目标对象说不清（地标没记过、观察编号失效）：如实结束，换个说法重新下达。
    private TaskResult bedAreaUnclear(StepContext step) {
        return TaskResult.failed("睡觉的地方说不清",
                Problem.of(Problem.Kind.NOT_FOUND, "目标对象解析不出在哪：用坐标、地点名或观察编号说明在哪片床区睡",
                        "重新下达并给 target"));
    }

    private StepDecision finished(TaskResult result) {
        return new StepDecision.Finish(result);
    }

    @Override
    public void registerTasks(TaskFactories factories) {
        factories.register(SleepInput.class, input ->
                new SleepTask(input, beds, placer, obtain, approaches,
                        interactions::useBlock, actionBar, beds::carriedBed, sleepWindow,
                        new HashSet<>()));
        factories.register(PrepareBedInput.class, input ->
                new PrepareBedTask(obtain, input.permissions(), beds::carriedBed));
    }

    /** 夜间自动休息怎么落地：读床、放床、拿床、收床与回站位都从这里组合。 */
    @Override
    public Task nightRest(TickContext tick) {
        // 跨夜清黑名单：新的一夜，试过的床重新可试；日期读不出（角色不在）时保持原样。
        if (tick.player() != null) {
            long day = WorldTime.dayIndexOf(tick.player().gameLevel().getDayTime());
            if (day != nightTriedDayIndex) {
                nightTriedDayIndex = day;
                nightTriedBeds.clear();
            }
        }
        return new NightRestTask(new SleepInput(null, Permissions.DEFAULT), beds, placer, obtain, approaches,
                interactions::useBlock, actionBar, beds::carriedBed, collects, rememberedPlaces,
                moment -> moment.player() != null && moment.player().player() != null
                        && moment.player().player().isSleeping(),
                sleepWindow, nightTriedBeds, nightRestReports, respawnReadings, interactions::getOutOfBed, trips,
                attempts);
    }

    /** 夜晚这项生存需求读的"今晚有没有床"：附近有能用的床或身上带着床。 */
    public NightfallNeed.ReadsBedAvailability bedAvailability() {
        return beds;
    }

    // 估算：开关类操作当场改好；下界、末地睡不了；和实际任务一样先选世界里的床（按距离分档），
    // 附近还没扫完 → 估不了；都没有再看身上带着的床，最后才按备床的同一个请求估一张床（附近没羊时是弄不到，备原料不出门找）。
    @Override
    public GoalEstimate estimate(Goal goal, TickContext tick) {
        return estimate(goal, tick, EstimationState.empty());
    }

    @Override
    public GoalEstimate estimate(Goal goal, TickContext tick, EstimationState before) {
        String what = goal.ability();
        String operation = goal.params().has("operation") ? goal.params().text("operation") : "sleep";
        if (!"sleep".equals(operation)) {
            return new GoalEstimate(Effort.READY, what, "当场改开关，不动手", null, GoalEstimate.SECONDS_STEP, List.of(), false);
        }
        PlayerContext current = context.get();
        if (current != null && current.gameLevel() != null && SleepRules.bedsExplodeHere(current.gameLevel())) {
            return new GoalEstimate(Effort.BLOCKED, what, "这个维度的床会爆炸，睡不了", null, null, List.of(), false);
        }
        // 指定床区解析失败时，不能拿脚下能用的床冒充目标地点的报价。
        Optional<WorldPosition> area = bedArea(goal);
        if (goal.target() != null && area.isEmpty()) {
            return GoalEstimate.unknown(what, "睡觉的地方说不清，无法估计要走多远");
        }
        WorldPosition here = current == null || current.player() == null ? null
                : new WorldPosition(current.player().blockPosition().getX(),
                        current.player().blockPosition().getY(), current.player().blockPosition().getZ(),
                        current.gameLevel() == null ? null : current.gameLevel().dimension().location().toString());
        // 只能重算当前已经知道的床与预计落脚点的距离，不从未来的位置扫描未见过的方块。
        BedScanner.BedScan scan = fromPreviousStep(beds.preview(goal.permissions().protectedLandmarks(), area.isPresent()), before);
        // 前面步骤估算会拿到床时，按推演里已经带着床来估，不把同一张床再估一遍要现做。
        WorldPosition home = rememberedPlaces.place("家").orElse(null);
        return estimateSleep(goal, scan, carriedIncludingProjection(before), area.orElse(null),
                () -> obtain.estimate(PrepareBedTask.TONIGHTS_BED, goal.permissions(), before),
                before.position().orElse(here), home, before.positionSpreadBlocks(), respawnReadings.get(),
                trips, arrivalTick(WorldTime.runningTicks(current, -1), tick.gameTick(), before.elapsedTicks()), attempts);
    }

    // 现场的世界运行刻还没加推演耗时，离线传入的步骤刻则已走到这一步。
    static long arrivalTick(long worldTick, long stepTick, long elapsed) {
        return worldTick < 0 ? stepTick : Math.addExact(worldTick, elapsed);
    }

    // 保留已知的占用、保护和威胁。只从新的起点重算远近，再交给实际选床规则。
    static BedScanner.BedScan fromPreviousStep(BedScanner.BedScan scan, EstimationState before) {
        if (before.position().isEmpty()) return scan;
        GoalEstimate.Ending from = GoalEstimate.Ending.within(before.position().orElseThrow(),
                before.positionSpreadBlocks(), 0);
        List<BedCandidate> projected = scan.candidates().stream().map(bed -> {
            BlockPos cell = bed.cell();
            double distance = from.distanceTo(WorldPosition.here(cell.getX(), cell.getY(), cell.getZ()));
            return new BedCandidate(cell, bed.occupied(), bed.protectedLand(), bed.hostileNear(), distance,
                    bed.unverified());
        }).toList();
        return new BedScanner.BedScan(projected, scan.complete());
    }

    // 身上的床优先按真实背包读；真实背包没有时再看前面步骤估算会拿到的床（只是估算推演）。
    private Optional<String> carriedIncludingProjection(EstimationState before) {
        Optional<String> live = beds.carriedBed();
        if (live.isPresent()) return live;
        for (Map.Entry<String, Long> entry : before.itemChanges().entrySet()) {
            if (entry.getValue() <= 0) continue;
            String specifier = entry.getKey();
            if (LiveBedFinder.bedItem(specifier) || specifier.equals("#minecraft:beds")) {
                return Optional.of(specifier);
            }
        }
        return Optional.empty();
    }

    // 选床估算与实际睡觉共用同一份候选与结论：有已知的床就走过去睡（公开睡觉的任务没有距离上限，
    // 也不因随身床更快改道），随身床这条路只在 how 里写代价。按「睡醒回到站位」的总耗时比较
    // （重生点冲突不折秒数）只给自动夜休用；抽成静态纯判断，方便离线钉住估算与任务走向一致。
    static GoalEstimate estimateSleep(Goal goal, BedScanner.BedScan scan, Optional<String> carried,
            WorldPosition bedArea, Supplier<GoalEstimate> missingBed, WorldPosition here, WorldPosition home,
            double spread, RespawnPoint.Reading respawn) {
        return estimateSleep(goal, scan, carried, bedArea, missingBed, here, home, spread, respawn, new BedTrips(), 0);
    }

    static GoalEstimate estimateSleep(Goal goal, BedScanner.BedScan scan, Optional<String> carried,
            WorldPosition bedArea, Supplier<GoalEstimate> missingBed, WorldPosition here, WorldPosition home,
            double spread, RespawnPoint.Reading respawn, BedTrips trips, long tick) {
        return estimateSleep(goal, scan, carried, bedArea, missingBed, here, home, spread, respawn, trips, tick,
                AttemptCollector.disabled());
    }

    // 推演里只有工地位置明确时才借用同一地点的放收实绩，公开睡觉的终点仍由已知床决定。
    private static GoalEstimate estimateSleep(Goal goal, BedScanner.BedScan scan, Optional<String> carried,
            WorldPosition bedArea, Supplier<GoalEstimate> missingBed, WorldPosition here, WorldPosition home,
            double spread, RespawnPoint.Reading respawn, BedTrips trips, long tick, AttemptCollector attempts) {
        String what = goal.ability();
        Optional<BedCandidate> bed = BedChooser.choose(scan.candidates(), Set.of(), bedArea);
        if (bed.isPresent()) {
            double distance = bed.get().distance();
            // 身上带着床时算一算另一条已有合法路径的代价，只在 how 里说，不改走过去的结论。
            // 就地放床的格是此刻站位；放床处在家附近时这张床醒后留着不收，重生点绑定不丢，不算冲突。
            RestCosts trip = spread > 0 ? RestCosts.direct(bed.get())
                    : RestExperience.compare(attempts, here, tick, trips.estimate(here, bed.get(), tick));
            Optional<String> alternative = Optional.empty();
            if (carried.isPresent()) {
                boolean atRisk = BedChooser.respawnAtRisk(respawn, here, home);
                BedChooser.RoundTripChoice pick = BedChooser.chooseByRoundTrip(bed.get(), trip, atRisk);
                alternative = Optional.of(carriedAlternative(pick, carried.get(), respawn));
            } else if (bedArea == null && scan.complete() && trip.carriedFaster() && !BedChooser.atHome(here, home)) {
                // 每晚放收已比往返慢时再便宜的材料也追不上。能省时才沿同一份许可与推演账问备床的价。
                String note = trip.preparation(missingBed.get(), here, spread);
                if (BedChooser.respawnAtRisk(respawn, here, home)) {
                    note += "；" + RESPAWN_WARNING + "，需要明确意图";
                }
                alternative = Optional.of(note + "；这次仍走过去睡");
            }
            // 走过去睡完还在这张床边，位置是确切的；睡到天亮多久由世界定，不按粗估秒数往后面的钟上加。
            BlockPos cell = bed.get().cell();
            GoalEstimate.Ending ending = GoalEstimate.Ending.at(
                    new WorldPosition(cell.getX(), cell.getY(), cell.getZ(), null),
                    Math.round((distance / GoalEstimate.BLOCKS_PER_SECOND + 3) * 20));
            // 扑空了怎么办也写进 how：床到跟前没了或被占，换下一张；身上有床还能改放随身床。
            String fallback = "；床若到跟前没了或被占，换下一张" + (carried.isPresent() ? "，或改放随身床" : "");
            return new GoalEstimate(GoalEstimate.byDistance(distance), what,
                    withHome("附近有能用的床（" + Math.round(distance) + " 格外），走过去躺下，"
                            + "睡前后走过去再走回来约 "
                            + Math.round(trip.roundTripTicks() / 20) + " 秒"
                            + (trip.observed() ? "（含过去实际往返的经验）" : "")
                            + alternative.orElse("") + fallback, home),
                    distance,
                    GoalEstimate.roughSeconds(distance / GoalEstimate.BLOCKS_PER_SECOND + 3), List.of(), false,
                    false, ending);
        }
        if (!scan.complete()) return GoalEstimate.stillLooking(what, "附近的床还没扫完");
        if (carried.isPresent()) {
            GoalEstimate.Ending ending = here == null ? GoalEstimate.Ending.NONE
                    : GoalEstimate.Ending.within(here, spread + GoalEstimate.READY_WITHIN_BLOCKS, GoalEstimate.SECONDS_STEP * 20L);
            return new GoalEstimate(Effort.READY, what,
                    withHome("身上带着 " + carried.get() + "，就地放下睡；" + respawnNow(respawn)
                            + "；" + RESPAWN_WARNING, home), null,
                    GoalEstimate.SECONDS_STEP, List.of(), false, false, ending);
        }
        GoalEstimate made = missingBed.get();
        // 备床算到拿进背包为止，还要和自带床一样放下并躺下。原料未定时不能保证备得齐。
        Integer seconds = made.roughSeconds() == null ? null
                : Math.addExact(made.roughSeconds(), GoalEstimate.SECONDS_STEP);
        // 备床成功才有放床这一步。若走到了别处取床，就从那里继续，不能凭空回到原来的工地。
        GoalEstimate.Ending ending = GoalEstimate.Ending.NONE;
        if (made.effort().timed() && !made.uncertainQuantity() && !made.stillLooking()) {
            WorldPosition at = made.ending().at() == null ? here : made.ending().at();
            double radius = made.ending().at() == null ? spread : made.ending().withinBlocks();
            long setup = made.ending().ticks();
            if (setup == 0 && made.roughSeconds() != null) setup = made.roughSeconds() * 20L;
            if (at != null) ending = GoalEstimate.Ending.within(at, radius + GoalEstimate.READY_WITHIN_BLOCKS,
                    setup + GoalEstimate.SECONDS_STEP * 20L);
        }
        // 备床的报价落空时（羊毛不够这类）说清缺什么、还要走多远：缺什么在备床的 how 里，走多远按它的最远取货距离。
        String shortage = made.farthestBlocks() == null ? ""
                : "；缺的料最远要走约 " + Math.round(made.farthestBlocks()) + " 格";
        return new GoalEstimate(made.effort(), what,
                withHome("附近没有能用的床，要备一张：" + made.how() + shortage + "；" + RESPAWN_WARNING, home),
                made.farthestBlocks(), seconds, made.items(), made.stillLooking(), made.uncertainQuantity(), ending);
    }

    // 身上带着床时的另一条路径只写代价：两条各多少秒、重生点冲突时为什么不能拿秒数抵消；
    // 结论仍按任务会走的路（走过去），这里不改。重生点此刻的读数一并写明，读不到就说读不到。
    private static String carriedAlternative(BedChooser.RoundTripChoice pick, String bedName,
            RespawnPoint.Reading respawn) {
        if (pick.carriedBedSeconds() == null) {
            // 没跑比较（身上刚有床、或结论来自不带重生点读数的旧调用）：只写有这条路径与它的风险。
            return "；身上带着 " + bedName + "，也可就地放下睡；" + RESPAWN_WARNING;
        }
        // 公开睡觉的任务仍走过去睡：就地放床的比较只是另一条已有路径的账，不在这里改走向。
        return "；身上带着 " + bedName + "，也可就地放下睡——" + pick.note()
                + "；这只是另一条路的账，这次仍走过去睡；" + respawnNow(respawn);
    }

    // 重生点此刻的读数一句：读得到说绑在哪；读不到时原版规则能推出的照说（睡下新床会把重生点
    // 设到新床），并写明这条推断没法用读数确认，不冒充读数。
    private static String respawnNow(RespawnPoint.Reading respawn) {
        if (respawn == null || respawn.status() != RespawnPoint.Status.READ) {
            return "重生点读不到，按原版规则睡下新床会把重生点设到新床，这条推断没法用读数确认";
        }
        RespawnPoint.Spot spot = respawn.spot();
        if (spot.source() == RespawnPoint.Source.WORLD_SPAWN) {
            return "重生点还在世界出生点，没有绑过床";
        }
        return "重生点现在绑在 (" + spot.x() + ", " + spot.y() + ", " + spot.z() + ")";
    }

    // 家记过但没核实路线和返程时，不拿直线距离冒充回家的秒数，只把这条最关键的未知讲给模型。
    private static String withHome(String how, WorldPosition home) {
        if (home == null) return how;
        return how + "；家记在 (" + home.x() + ", " + home.y() + ", " + home.z()
                + ")，回家的路线与返程还没核实，不计秒数";
    }

    /** 放新床睡前的关键提示：可能改绑重生点，收床不保证恢复旧绑定，不能默默拿秒数抵消。 */
    static final String RESPAWN_WARNING = "野外放新床会把重生点改到这张床，收床不保证恢复原来的重生点";

    /** 备今晚的床此刻多费事：和备床任务同一个请求、同一份许可。夜里该先备武器还是先备床拿它来比。 */
    public GoalEstimate tonightsBed() {
        return obtain.estimate(PrepareBedTask.TONIGHTS_BED, Permissions.DEFAULT);
    }

    /** 没床时怎么备一张：经拿东西的引擎去弄一张床到身上（杀羊取毛、合成都由引擎按途径挑）。 */
    @Override
    public Task prepareBed(TickContext tick) {
        return new PrepareBedTask(obtain, Permissions.DEFAULT, beds::carriedBed);
    }

    // 优先取步骤上下文的游戏刻，离线替身没传每刻上下文时退回玩家上下文的游戏刻。
    private OptionalLong currentTick(StepContext step) {
        if (step.tick() != null) {
            return OptionalLong.of(step.tick().gameTick());
        }
        PlayerContext current = context.get();
        if (current != null && current.gameLevel() != null) {
            return OptionalLong.of(current.gameLevel().getGameTime());
        }
        return OptionalLong.empty();
    }

    private long fallbackDisable(long requested) {
        autoSleep.disable();
        return Math.max(AutoSleep.MIN_OFF_SECONDS, Math.min(AutoSleep.MAX_OFF_SECONDS, requested));
    }
}
