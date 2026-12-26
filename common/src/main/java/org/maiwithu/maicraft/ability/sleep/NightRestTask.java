// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.sleep;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.state.properties.BedPart;

import org.maiwithu.maicraft.behavior.survival.beds.BedCandidate;
import org.maiwithu.maicraft.behavior.survival.beds.BedChooser;
import org.maiwithu.maicraft.behavior.survival.beds.BedScanner;
import org.maiwithu.maicraft.behavior.survival.beds.BedTrips;
import org.maiwithu.maicraft.behavior.survival.beds.RestCosts;
import org.maiwithu.maicraft.behavior.survival.beds.PlacesBed;
import org.maiwithu.maicraft.behavior.acquire.mining.CollectsBlocks;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemNeeds;
import org.maiwithu.maicraft.behavior.experience.AttemptCollector;
import org.maiwithu.maicraft.behavior.experience.AttemptEnd;
import org.maiwithu.maicraft.behavior.approach.ApproachTarget;
import org.maiwithu.maicraft.behavior.approach.BringsPlayerClose;
import org.maiwithu.maicraft.behavior.permission.ReadsRememberedPlaces;
import org.maiwithu.maicraft.game.interaction.OverlayMessages;
import org.maiwithu.maicraft.game.world.RespawnPoint;
import org.maiwithu.maicraft.game.world.WorldTime;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.interrupt.AnnouncesFinish;
import org.maiwithu.maicraft.kernel.interrupt.WakesForNewOrders;
import org.maiwithu.maicraft.kernel.result.Change;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.CloseReason;
import org.maiwithu.maicraft.kernel.task.Interruptibility;
import org.maiwithu.maicraft.kernel.task.Next;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 夜间自动休息的临时任务：记住现在的站位，找床睡下，等自然醒，收回自己放下的床，
 * 再回到原来的站位继续干活。睡不成也要回到站位，不能把角色留在别人屋里或半路上。
 * 夜里只去 32 格以内的床，更远的不去：身上带着床就就地放下睡，没有就结束，交给夜晚这项生存需求按处境分流（安全处或打得过接着干，露天又打不过去备一张床）。
 *
 * <p>醒来的实体包和时间包不在同一刻到达，醒来后先等它们对齐再动；去床途中夜晚被别人先睡过
 * （多人生存里常见），视为已经度过这一夜，直接结清回去干活。放在记住的"家"区域里的床不收：
 * 收床会让重生点失效，家里的床留着当重生点。收床被打断（自卫撤离、去吃东西）不算收不了：处理完回来，
 * 先重新走到床边再挖。实在收不了时如实结束，并交代床留在哪、重生点是不是改到了那里。
 * 睡着就是在做这件事，等多久都不算卡住；夜里被挨打、着火叫醒，处理完还是夜里就回床上接着睡，不收床、不回站位。
 * 觉已经睡成的，醒来后的收尾（收床、回站位）走不完只算没做完的遗留，不把整夜改判成失败。
 * 睡着时 LLM 换了主任务或取消了旧目标：起身让出身体，这一夜到此为止——时间冻结的夜里天亮永远等不到，
 * 干等只会把调用方的每一条指令都堵在后面。
 */
class NightRestTask extends SleepTask implements AnnouncesFinish, WakesForNewOrders {

    /**
     * 醒来后留出的同步时间：醒来的实体包与时间包不同刻到达，等它们对齐再走动。游戏事实。
     * 时间包每秒一个，两秒够对齐两次；原先等十秒，人醒了在床边干站，而且正好撞上 200 刻的卡住判断。
     */
    private static final int WAKE_SYNC_TICKS = 40;
    /**
     * 回站位的路连续这么多刻没有位移就算走不动，当场收场：走路每刻有位移就报进展，
     * 五秒一步都挪不动是原地沉浮、卡在够不着的岸边这类真走不动的现场，不必等全任务的
     * 卡住判断（三十秒）慢慢熬——实机一整夜回站位在水里沉浮，收场来得太晚，占着身体。
     * 类别：玩家常识（走路节奏）。
     */
    static final int WALK_BACK_NO_PROGRESS_TICKS = 100;

    /** 起身动作的接口：给服务器发"离开床"并确认不在睡了；测试给固定值。 */
    @FunctionalInterface
    interface GetsUp {
        Action rise();
    }

    private final BedTrips trips;
    private int walkingTicks;
    private boolean interruptedTrip;
    private boolean tryingCarried;
    private Problem placementFailed;
    private final CollectsBlocks collects;
    private final ReadsRememberedPlaces rememberedPlaces;
    private final ReadsSleepState sleepState;
    private final GetsUp getsUp;
    /** 失败上报的节流：同一夜同一句"没睡成"只报第一次，记忆跨任务活着。 */
    private final NightRestReports reports;
    /** 真实重生点的读数接口：收场句里"重生点改没改"按它说，读不到就说读不到，不拿本地推断冒充。 */
    private final Supplier<RespawnPoint.Reading> respawnReadings;

    /** 身上睡没睡着的读缝：生产实现读本地玩家，测试给固定值。 */
    @FunctionalInterface
    interface ReadsSleepState {
        boolean asleep(TickContext context);
    }

    /** 睡前记住的站位；睡醒后回到这里。 */
    private WorldPosition homeSpot;
    /** 自己放下的床的格子（床头在前）：醒后逐格收。 */
    private List<BlockPos> cellsToCollect = List.of();
    /** 睡着那天醒来的日期序号；日期变了就是睡到了天亮。 */
    private boolean sleptTillMorning;
    /** 等醒阶段的计数：醒来后还剩多少刻才起身。 */
    private int wakeCountdown = -1;
    /** 睡不成时先记下的失败：回到站位后再如实交代。 */
    private Problem deferredFailure;
    /** 自己放下的床已经收回来了。 */
    private boolean bedCollected;
    /** 回站位的路连续多少刻没有位移了：进回站位这段时清零，走一步清一次。 */
    private int walkBackIdleTicks;
    /** 被新指令叫醒了：起来就交出身体，不回床、不收床、不回站位。 */
    private boolean wokenByOrders;
    /** 本刻的上下文：收尾钩子要用它读现场，只在同一次推进里有效。 */
    private TickContext now;
    private final RestExperience rest;
    /** 当前这段走到尝试对应的床；换床时先结清旧床，不把后一张床的结果记到前一张名下。 */
    private BlockPos attemptedBed;
    /** 选中这张已知床时从扫描得到的距离；没记住出发站位时用它算完整往返先验。 */
    private double chosenBedDistance = -1;

    NightRestTask(SleepInput input, BedScanner scanner, PlacesBed placer,
            ItemNeeds obtain, BringsPlayerClose approaches, UsesBeds usesBeds,
            Supplier<OverlayMessages.Shown> actionBar, Supplier<Optional<String>> carriedBed,
            CollectsBlocks collects, ReadsRememberedPlaces rememberedPlaces, ReadsSleepState sleepState,
            SleepTask.ReadsSleepWindow sleepWindow, Set<BlockPos> sharedExclusions, NightRestReports reports,
            Supplier<RespawnPoint.Reading> respawnReadings) {
        this(input, scanner, placer, obtain, approaches, usesBeds, actionBar, carriedBed,
                collects, rememberedPlaces, sleepState, sleepWindow, sharedExclusions, reports, respawnReadings,
                null);
    }

    NightRestTask(SleepInput input, BedScanner scanner, PlacesBed placer,
            ItemNeeds obtain, BringsPlayerClose approaches, UsesBeds usesBeds,
            Supplier<OverlayMessages.Shown> actionBar, Supplier<Optional<String>> carriedBed,
            CollectsBlocks collects, ReadsRememberedPlaces rememberedPlaces, ReadsSleepState sleepState,
            SleepTask.ReadsSleepWindow sleepWindow, Set<BlockPos> sharedExclusions, NightRestReports reports,
            Supplier<RespawnPoint.Reading> respawnReadings, GetsUp getsUp) {
        this(input, scanner, placer, obtain, approaches, usesBeds, actionBar, carriedBed, collects,
                rememberedPlaces, sleepState, sleepWindow, sharedExclusions, reports, respawnReadings, getsUp,
                new BedTrips(), AttemptCollector.disabled());
    }

    NightRestTask(SleepInput input, BedScanner scanner, PlacesBed placer,
            ItemNeeds obtain, BringsPlayerClose approaches, UsesBeds usesBeds,
            Supplier<OverlayMessages.Shown> actionBar, Supplier<Optional<String>> carriedBed,
            CollectsBlocks collects, ReadsRememberedPlaces rememberedPlaces, ReadsSleepState sleepState,
            SleepTask.ReadsSleepWindow sleepWindow, Set<BlockPos> sharedExclusions, NightRestReports reports,
            Supplier<RespawnPoint.Reading> respawnReadings, GetsUp getsUp, BedTrips trips) {
        this(input, scanner, placer, obtain, approaches, usesBeds, actionBar, carriedBed, collects,
                rememberedPlaces, sleepState, sleepWindow, sharedExclusions, reports, respawnReadings, getsUp,
                trips, AttemptCollector.disabled());
    }

    NightRestTask(SleepInput input, BedScanner scanner, PlacesBed placer,
            ItemNeeds obtain, BringsPlayerClose approaches, UsesBeds usesBeds,
            Supplier<OverlayMessages.Shown> actionBar, Supplier<Optional<String>> carriedBed,
            CollectsBlocks collects, ReadsRememberedPlaces rememberedPlaces, ReadsSleepState sleepState,
            SleepTask.ReadsSleepWindow sleepWindow, Set<BlockPos> sharedExclusions, NightRestReports reports,
            Supplier<RespawnPoint.Reading> respawnReadings, GetsUp getsUp, BedTrips trips,
            AttemptCollector attempts) {
        super(input, scanner, placer, obtain, approaches, usesBeds, actionBar, carriedBed,
                sleepWindow, sharedExclusions);
        this.trips = Objects.requireNonNull(trips, "trips");
        this.collects = Objects.requireNonNull(collects, "collects");
        this.rememberedPlaces = Objects.requireNonNull(rememberedPlaces, "rememberedPlaces");
        this.sleepState = Objects.requireNonNull(sleepState, "sleepState");
        this.reports = Objects.requireNonNull(reports, "reports");
        this.respawnReadings = Objects.requireNonNull(respawnReadings, "respawnReadings");
        // 起身接口没接上时被新指令叫醒也照让位：收场里如实说没能主动起身，不干等。
        this.getsUp = getsUp;
        this.rest = new RestExperience(Objects.requireNonNull(attempts, "attempts"));
    }

    /** 控制循环叫起身（LLM 换了主任务或取消旧目标）：只有睡着等天亮在占身体，这时起身让位。 */
    @Override
    public boolean wakeForNewOrders() {
        if (phase() != Phase.WAIT_WAKE) {
            return false;
        }
        wokenByOrders = true;
        return true;
    }

    @Override
    protected Action enter(Phase phase) {
        return switch (phase) {
            // 被新指令叫醒后的起身：发"离开床"，确认人已经不在睡了。
            case GET_UP -> getsUp == null ? null : getsUp.rise();
            // 收床：走到床的那一格，挖掉、捡起掉出来的床。
            case COLLECT_BED -> collects.collect(cellsToCollect.getFirst(), permissions).orElse(null);
            // 回站位：走到睡前站的那一格附近。睡前没记下站位（整夜没落地过）：没处可回，就不开走路这段。
            case WALK_BACK -> {
                walkBackIdleTicks = 0;
                yield homeSpot == null ? null
                        : approaches.toward(ApproachTarget.ofBlock(
                                new BlockPos(homeSpot.x(), homeSpot.y(), homeSpot.z())), permissions);
            }
            default -> super.enter(phase);
        };
    }

    @Override
    protected Next<Phase> tick(Phase phase, TickContext context) {
        this.now = context;
        // 第一次站在干地上时记住站位：夜休从哪儿出发，干完活回哪儿去。人在半空（刚交回时开着喷气背包
        // 飘在上面、正往下掉）不记——实机记成半空一格，睡醒回不去，附近一千多个候选全是"脚下悬空"，人留在了床边。
        // 在水里也不记：水里的格不是能站的位，记成站位睡醒就得往水里走（载具的湿位是上船用的，
        // 回站位没有这个用途）；等角色站上干地再记，整夜没落地就当没处可回。
        if (homeSpot == null) {
            homeSpot = drySpot(context);
            if (phase == Phase.APPROACH) interruptedTrip = true;
        }
        // 只数动作真正推进的刻，睡眠、暂停和等时间包不算走路。中途换床不把几趟路记在最后一张床上。
        if (phase == Phase.APPROACH || phase == Phase.WALK_BACK) walkingTicks++;
        observeRest(phase, context);
        if (phase == Phase.CHOOSE_BED && walkingTicks > 0) interruptedTrip = true;
        Next<Phase> next = super.tick(phase, context);
        if (phase == Phase.PLACE_BED && tryingCarried && next instanceof Next.Fail<Phase> failed
                && action() instanceof PlacesBed.BedPlacement placement && placement.beforeClick()
                && (failed.problem().kind() == Problem.Kind.UNREACHABLE
                    || failed.problem().kind() == Problem.Kind.NEED_ITEM)) {
            // 没有可放的地方或床已经不在身上，重看已知床。点过但没确认的结果仍然交回。
            rest.finishNow(AttemptEnd.BLOCKED, "placement_failed");
            placementFailed = failed.problem();
            interruptedTrip = true;
            recordAttempt("就地放床", failed.problem().message());
            return Next.go(Phase.CHOOSE_BED, "就地放不了，重新找能走过去的床");
        }
        return next;
    }

    // 走去现成床和放随身床分开记。放床前还不知道床头坐标，等放成后再跟踪是否改用了别的床。
    private void observeRest(Phase phase, TickContext context) {
        if (rest.active() && attemptedBed != null && (!attemptedBed.equals(chosenBed)
                || phase == Phase.PLACE_BED)) {
            rest.finishNow(AttemptEnd.BLOCKED, "switched_bed");
            attemptedBed = null;
        }
        if (phase == Phase.PLACE_BED && !rest.active() && action() != null) {
            rest.beginCarried(homeSpot, context.gameTick());
        }
        if (phase == Phase.APPROACH && chosenBed != null) {
            if (!rest.active() && !chosenBed.equals(placedBed())) {
                rest.begin(chosenBed, dimension(context), context.gameTick(),
                        tripForBed(chosenBed, WorldTime.runningTicks(context.player(), context.gameTick())));
            }
            attemptedBed = chosenBed;
        }
        if (rest.active() && action() != null && (phase == Phase.APPROACH || phase == Phase.WALK_BACK
                || phase == Phase.PLACE_BED || phase == Phase.COLLECT_BED)) {
            rest.advance(context.gameTick());
        }
    }

    /** 只在脚下能站稳时记下要回去的地方，维度不同的同坐标不能共用走路经验。 */
    protected WorldPosition drySpot(TickContext context) {
        if (context.player() == null || context.player().player() == null
                || !spotWorthMemorizing(context.player().player().onGround(),
                        context.player().player().isInWater())) return null;
        var at = context.player().player().blockPosition();
        return new WorldPosition(at.getX(), at.getY(), at.getZ(), dimension(context));
    }

    private static String dimension(TickContext context) {
        return context.player() == null || context.player().gameLevel() == null ? null
                : context.player().gameLevel().dimension().location().toString();
    }

    /**
     * 此刻的脚下算不算值得记住的站位：站上干地才算。半空不记（落点未定），
     * 水里不记（水里的格站不住，回站位不是上船，没有湿位的用途）。
     */
    static boolean spotWorthMemorizing(boolean onGround, boolean inWater) {
        return onGround && !inWater;
    }

    /**
     * 躺在床上睡着时手上没有动作，按两个动作之间算，饿了这类找空当的事就能插进来把人叫起来，
     * 一下床这一夜就没睡成（实机 10-15 野外躺下 4 秒被饥饿叫醒）。睡着时报"正在干活"：只有挨打、着火这类
     * 要尽快处理的事和要命的事能叫醒，饿了等醒来再吃。醒了以后（起身、收床、回站位）照常按动作报。
     */
    @Override
    public Interruptibility interruptibility(TickContext context) {
        if (phase() == Phase.WAIT_WAKE && sleepState.asleep(context)) {
            return Interruptibility.WORKING;
        }
        return super.interruptibility(context);
    }

    // 可睡窗口关了：多半是别人先睡过了这一夜，视为已经度过，直接结清回去干活。
    // 已经睡过一觉、夜里被叫醒后回床的路上天亮了：照睡醒的样子起身，自己放的床照样收回来再回站位。
    @Override
    protected Next<Phase> onNoLongerSleepTime() {
        if (enteredSleep()) {
            return getUp(now);
        }
        return Next.done(TaskResult.builder(TaskResult.Status.DONE, "这一夜已经过去，不用睡了")
                .details(new SleepDetails(false, SleepDetails.BedSource.WORLD, null, false, true)).build());
    }

    // 夜里只去 32 格以内的床：更远的（包括自己睡过的家里那张）不去，身上有床就地放下睡。
    @Override
    protected double bedWalkLimit() {
        return BedChooser.NIGHT_WALK_LIMIT_BLOCKS;
    }

    // 夜休选床：已知的床与随身床都有时，按「睡醒回到站位接着干」的总耗时比——随身床放床按失手重放一次
    // 多算一次、收床也计一步，严格更快才换，打平照旧走去已知的床。就地放床会把绑着的重生点改丢的冲突不折秒数：
    // 快也不换，这笔账留在选床的结论里，收场交代为什么没放床；要这么做需要明确意图。
    @Override
    protected BedChooser.RoundTripChoice pickBed(BedScanner.BedScan scan, Set<BlockPos> excluded, TickContext context) {
        long tripNow = WorldTime.runningTicks(context.player(), context.gameTick());
        Optional<BedCandidate> known = BedChooser.choose(scan.candidates(), excluded, input.bedArea(), bedWalkLimit(),
                bed -> rest.preference(bed, dimension(context), rest.now(), tripFor(bed, tripNow)));
        known.ifPresent(bed -> chosenBedDistance = bed.distance());
        tryingCarried = false;
        if (known.isEmpty() || carriedBedNow().isEmpty() || placementFailed != null || !scan.complete()) {
            return BedChooser.RoundTripChoice.forKnownBed(known.orElse(null));
        }
        // 就地放床的格就是此刻的站位；放床处在家附近时这张床醒后不收、留在原地，绑定不丢，不算冲突。
        BlockPos feet = currentFeet(context);
        WorldPosition placedAt = feet == null ? null : new WorldPosition(feet.getX(), feet.getY(), feet.getZ(), dimension(context));
        boolean atRisk = BedChooser.respawnAtRisk(respawnReadings.get(), placedAt,
                rememberedPlaces.place("家").orElse(null));
        RestCosts trip = rest.compare(homeSpot, tripFor(known.get(), tripNow));
        var pick = BedChooser.chooseByRoundTrip(known.get(), trip, atRisk);
        tryingCarried = pick.placeCarriedInstead();
        return pick;
    }

    @Override protected void onSettled(TaskResult result, CloseReason reason) {
        AttemptEnd end = settledEnd(result, reason);
        // 留在家里的床和无法确认收回的床不能提供下一晚可复用的成功样本。
        if (rest.carried() && end == AttemptEnd.DONE && !bedCollected) {
            rest.finishNow(AttemptEnd.UNKNOWN, "bed_not_collected");
        } else {
            rest.finishNow(end, settledWhy(result, reason));
        }
    }

    /**
     * 把整夜结果折成一次走到尝试的终态：只有睡成并完成收尾才算完整往返；
     * 天亮前没睡上、别人先睡过这一夜或改令打断都不冒充成功，睡成但收床或回站位没做完算未达终点。
     */
    private AttemptEnd settledEnd(TaskResult result, CloseReason reason) {
        if (result.status() == TaskResult.Status.CANCELLED) return AttemptEnd.CANCELLED;
        if (result.details() instanceof SleepDetails details) {
            if (!details.enteredSleep()) {
                return result.status() == TaskResult.Status.DONE ? AttemptEnd.CANCELLED : AttemptEnd.BLOCKED;
            }
        }
        return switch (result.status()) {
            case DONE -> AttemptEnd.DONE;
            case CANCELLED -> AttemptEnd.CANCELLED;
            case PARTIAL, FAILED -> AttemptEnd.BLOCKED;
        };
    }

    private static String settledWhy(TaskResult result, CloseReason reason) {
        if (result.details() instanceof SleepDetails details && !details.enteredSleep()
                && result.status() == TaskResult.Status.DONE) {
            return details.sleepCompletedExternally() ? "night_completed_externally" : "night_ended";
        }
        return result.problem() == null ? reason.name() : result.problem().kind().name();
    }

    /** 按当前出发点和往返实绩估这张床的完整往返；还没记住站位时退回直线往返。 */
    private RestCosts tripFor(BedCandidate bed, long worldNow) {
        return homeSpot == null ? RestCosts.direct(bed) : trips.estimate(homeSpot, bed, worldNow);
    }

    /** 现成床按睡前站位到床头的完整往返估算。 */
    private RestCosts tripForBed(BlockPos bed, long tripNow) {
        double distance = homeSpot == null ? Math.max(0, chosenBedDistance) : distanceTo(homeSpot, bed);
        return tripFor(new BedCandidate(bed, false, false, false, distance), tripNow);
    }

    private static double distanceTo(WorldPosition from, BlockPos bed) {
        double dx = bed.getX() - from.x();
        double dy = bed.getY() - from.y();
        double dz = bed.getZ() - from.z();
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    @Override protected boolean canPlaceCarried() { return placementFailed == null; }

    // 近处没床、身上也没带：夜休任务不摸黑走远路去睡，如实结束；夜晚这项需求随后按"今晚没床"去备一张床来睡。
    // 筛选说明带上：是"没扫到床"还是"有床都开不出去、开不在哪"，两种情况下游要的区别对待（实机 10-16 有床被怪筛掉，被当成没床）。
    @Override
    protected Next<Phase> noBedNearby(String screening) {
        if (placementFailed != null) return onFail(placementFailed);
        return onFail(Problem.of(Problem.Kind.NOT_FOUND, (int) BedChooser.NIGHT_WALK_LIMIT_BLOCKS
                + " 格内没有能睡的床，身上也没带床（" + screening + "）：夜里不走远路去睡，也不摸黑去弄床", null));
    }

    // 躺下了：不在这里结束，转去等自然醒。
    @Override
    protected Next<Phase> afterFellAsleep(TickContext context) {
        return Next.go(Phase.WAIT_WAKE, "睡着了，等自然醒");
    }

    // 睡不成收场时（没床、床全睡不上、维度不对）：先回站位再交代失败，不把角色留在半路或别人屋里。
    // 自己放下的床没睡上、也没收：失败原因后面补一句床留在哪、重生点改没改。
    @Override
    protected Next<Phase> onFail(Problem failure) {
        String left = bedLeftBehind();
        Problem problem = left == null || failure.message().contains(left) ? failure
                : new Problem(failure.kind(), failure.message() + "；" + left, failure.suggestion());
        if (homeSpot == null || backAtHomeSpot()) {
            return Next.fail(problem);
        }
        deferredFailure = problem;
        return Next.go(Phase.WALK_BACK, "睡不成，先回到原来的站位");
    }

    // 睡已经睡成了，这一夜的主要目标已达成：醒来后的收尾（收床、回站位）走不完时，
    // 不再把整夜改判成失败——实机睡着跳了夜，收场句却是"睡觉没有完成：走向站位 600 刻无进展"，
    // 调用方会误以为没睡成而下重目标。收尾没做完的如实带在结论与遗留里。
    private Next<Phase> concludeSlept(Problem tailProblem) {
        return Next.done(TaskResult.builder(TaskResult.Status.PARTIAL, "醒来后收尾没做完：" + tailProblem.headline())
                .problem(tailProblem)
                .remaining("回到原来的站位")
                .build());
    }

    // 卡住、超时判下来时先问一次：觉已经睡完的就照睡成的样子收场，收尾没做完带在结论里；
    // 还没睡上就卡住的（去床的路上、点床之前）照常按失败交代。
    @Override
    protected Next<Phase> beforeGivingUp(Problem problem) {
        return enteredSleep() ? concludeSlept(problem) : null;
    }

    // 等自然醒：睡着时不动；醒来后等实体包与时间包对齐，再起身收床回位。
    @Override
    protected Next<Phase> tickWaitWake(TickContext context) {
        // 新指令在等身体：起身是几刻的事，起来就交出去，不再等天亮。
        if (wokenByOrders) {
            recordProgress("被新指令叫醒，起身");
            return Next.go(Phase.GET_UP, "被新指令叫醒，起身让出身体");
        }
        if (sleepState.asleep(context)) {
            // 睡着就是在做这件事：多人服务器上要等别人都躺下才跳夜，一等就是好几分钟，不能睡了三十秒就按"没进展"判卡住。
            recordProgress("睡着了，等天亮");
            return Next.stay();
        }
        // 日期变了说明一觉睡到了天亮，记下这个事实。
        sleptTillMorning = sleptTillMorning || nightSkippedBySleep();
        if (wakeCountdown < 0) {
            wakeCountdown = WAKE_SYNC_TICKS;
            recordProgress("醒了");
            return Next.stay();
        }
        wakeCountdown--;
        if (wakeCountdown <= 0) {
            // 醒了还是夜里（被挨打、着火叫醒，处理完回来）：不收床、不回站位，回床上接着睡。
            // 等对齐之后再看时间：醒来那一刻时间包可能还没到，早上自然醒也会被误当成还在夜里。
            if (!nightSkippedBySleep() && sleepWindowOpen(context)) {
                interruptedTrip = true;
                wakeCountdown = -1;
                recordProgress("夜里被叫醒");
                return Next.go(Phase.APPROACH, "夜里被叫醒，还没天亮，回床上接着睡");
            }
            return getUp(context);
        }
        return Next.stay();
    }

    // 被新指令叫醒后的起身：起来就把这一夜交出去——不回床接着睡，也不收床、不回站位，
    // 让新指令马上能动；床留在哪、重生点改没改由收场句交代。
    @Override
    protected Next<Phase> tickGetUp(TickContext context) {
        if (action() == null) {
            // 起身动作没接上：照让位收场，收场句里如实说没能主动起身。
            return concludeRoused(Problem.of(Problem.Kind.INTERNAL_ERROR, "起床动作没接上，没能主动离开床", null));
        }
        ActionStatus status = runAction(context);
        if (status instanceof ActionStatus.Running running) {
            if (running.progressed()) recordProgress("起身中");
            return Next.stay();
        }
        // 没能确认起来（超时、被不确定收尾）也照让位收场：能不能确认是一回事，新指令在等是另一回事。
        return concludeRoused(status instanceof ActionStatus.Failed failed ? failed.problem() : null);
    }

    // 被叫醒后的收场：觉是躺下了但夜还没过去，按部分完成交代，剩下的收床回站位写进遗留。
    private Next<Phase> concludeRoused(Problem wakeProblem) {
        String left = bedLeftBehind();
        String summary = "夜里被新指令叫醒，起身让出身体，这一夜到此为止"
                + (wakeProblem != null ? "；" + wakeProblem.message() : "")
                + (left == null ? "" : "；" + left);
        return Next.done(TaskResult.builder(TaskResult.Status.PARTIAL, summary)
                .remaining("收床、回到原来的站位")
                .details(new SleepDetails(enteredSleep(), bedSource(), null, nightSkippedBySleep(), false))
                .build());
    }

    // 起身：自己放的床先收回来，再回睡前的站位；没什么可收就直接回去。
    // 起身这一刻算进展：等对齐是有意的停顿，不能让回站位一出手就按"醒了之后没进展"判卡住
    // （实机醒来后走回站位第一刻就以卡住收场，人留在三十多格外的床边）。
    private Next<Phase> getUp(TickContext context) {
        recordProgress("起身");
        cellsToCollect = collectibleCells(context);
        if (!cellsToCollect.isEmpty() && collects.collect(cellsToCollect.getFirst(), permissions).isPresent()) {
            return Next.go(Phase.COLLECT_BED, "睡醒了，收回放下的床");
        }
        // 不是自己放的床、在"家"里、或床已经不在：没什么可收，直接回站位。
        return Next.go(Phase.WALK_BACK, "睡醒了，回到原来的站位");
    }

    // 收回自己放下的床：床头与床尾各收一格；收完回站位。收的中途被打断，回来由收方块的动作自己先走回床边再挖。
    @Override
    protected Next<Phase> tickCollectBed(TickContext context) {
        ActionStatus status = runAction(context);
        if (status instanceof ActionStatus.Running) {
            return Next.stay();
        }
        if (status instanceof ActionStatus.Failed failed) {
            Problem why = failed.problem();
            if (enteredSleep()) {
                // 床没收回来，但觉已经睡完：照睡成的样子收场；床留在哪、重生点改没改由收尾注记交代。
                return concludeSlept(new Problem(why.kind(), "床没收回来：" + why.message(), why.suggestion()));
            }
            // 实在收不了（走不到跟前、挖不下来）：如实结束，说清床留在哪、重生点改没改，
            // 不然 LLM 会以为床还在身上或放在了家里（实机 10-15 回家找了两次）。
            String left = bedLeftBehind();
            return Next.fail(new Problem(why.kind(), "床没收回来：" + why.message()
                    + (left == null ? "" : "；" + left), why.suggestion()));
        }
        List<BlockPos> rest = new ArrayList<>(cellsToCollect.subList(1, cellsToCollect.size()));
        if (rest.isEmpty()) {
            // 床收回来了：记一条收回的变化，和放床那条对上，LLM 不会照着放床那条去原地找床；
            // 也把这张床从"睡过的床"的记忆里忘掉——它已经不在世界里，留着会按记忆走个空。
            bedCollected = true;
            if (placedBed() != null) {
                recordChange(new Change(Change.Kind.BLOCK_BROKEN, placedBedId(), 1,
                        "收回了放在 " + placedBed().toShortString() + " 的床"));
                scanner().forgotBed(placedBed());
            }
            return Next.go(Phase.WALK_BACK, "床收好了，回到原来的站位");
        }
        cellsToCollect = rest;
        // 还有半张没收：重进本阶段，收下一格。
        return Next.go(Phase.COLLECT_BED, "继续收床的另一半");
    }

    // 回到睡前的站位：走回去了这一夜才算结束；回不去如实说，别让主任务在新地点悄悄续上。
    // 睡前没记下站位时没有走路这段：没处可回就当已经到了。
    @Override
    protected Next<Phase> tickWalkBack(TickContext context) {
        if (action() == null) {
            return deferredFailure != null ? Next.fail(deferredFailure)
                    : Next.done(TaskResult.done(sleptTillMorning ? "睡了一夜，醒来到回了原来的位置"
                            : "睡醒了，回到原来的位置"));
        }
        ActionStatus status = runAction(context);
        if (status instanceof ActionStatus.Running running) {
            // 走一步算进展；连续百刻一步都没挪（原地沉浮、卡在岸这头）就是走不动了，
            // 当场按"睡成了、收尾没做完"收场，报文带此刻停在哪、睡前的站位在哪。
            walkBackIdleTicks = running.progressed() ? 0 : walkBackIdleTicks + 1;
            if (walkBackIdleTicks >= WALK_BACK_NO_PROGRESS_TICKS) {
                return concludeSlept(stuckWalkingBack(currentFeet(context), homeSpot));
            }
            return Next.stay();
        }
        if (status instanceof ActionStatus.Failed failed) {
            // 觉已经睡完、回站位这步走不完：照睡成的样子收场，不再把整夜改判成失败；
            // 睡前就攒下的失败（deferredFailure）照旧如实交代。
            if (enteredSleep() && deferredFailure == null) {
                return concludeSlept(failed.problem());
            }
            return deferredFailure != null ? Next.fail(deferredFailure) : Next.fail(failed.problem());
        }
        // 睡成并且走回出发处才给下一晚留样本。回程卡住、被叫醒或换过床时保留原估算。
        if (homeSpot != null && enteredSleep() && deferredFailure == null && !interruptedTrip
                && bedSource() == SleepDetails.BedSource.WORLD && backAtHomeSpot()
                && Objects.equals(homeSpot.dimension(), dimension(context))) {
            trips.completed(homeSpot, chosenBed,
                    WorldTime.runningTicks(context.player(), context.gameTick()), walkingTicks);
        }
        return deferredFailure != null ? Next.fail(deferredFailure)
                : Next.done(TaskResult.done(sleptTillMorning ? "睡了一夜，醒来到回了原来的位置"
                        : "睡醒了，回到原来的位置"));
    }

    // 自己放下的床（自带的或现做的）才有得收：床头与床尾两格，放进"家"区域的不收。
    private List<BlockPos> collectibleCells(TickContext context) {
        if (bedSource() == SleepDetails.BedSource.WORLD || chosenBed == null) {
            return List.of();
        }
        if (insideHome(chosenBed)) {
            return List.of();
        }
        return readPlacedBedCells(chosenBed, context);
    }

    /**
     * 读自己放下的床此刻在世界里的格子（床头在前）：真实实现读角色所在世界的方块状态，
     * 床头不是床（已同步走样、只有半张）就收不了。独立的读口让「睡成但收床失败」的收场
     * 能用替身离线测到：替身改写这一步，不用构造真实的玩家与世界。
     */
    protected List<BlockPos> readPlacedBedCells(BlockPos bed, TickContext context) {
        if (context.player() == null || context.player().gameLevel() == null) {
            return List.of();
        }
        var level = context.player().gameLevel();
        var headState = level.getBlockState(bed);
        if (!headState.hasProperty(BedBlock.PART)) {
            return List.of();
        }
        BlockPos foot = headState.getValue(BedBlock.PART) == BedPart.HEAD
                ? bed.relative(headState.getValue(BedBlock.FACING).getOpposite())
                : bed;
        return List.of(bed.immutable(), foot.immutable());
    }

    // 床是不是在记住的"家"区域里：家记过且床离它很近就算。
    private boolean insideHome(BlockPos bed) {
        var at = new WorldPosition(bed.getX(), bed.getY(), bed.getZ(), now == null ? null : dimension(now));
        return BedChooser.atHome(at, rememberedPlaces.place("家").orElse(null));
    }

    // 角色此刻脚底在哪一格；读不到角色时为 null。
    private static BlockPos currentFeet(TickContext context) {
        if (context.player() == null || context.player().player() == null) {
            return null;
        }
        return context.player().player().blockPosition().immutable();
    }

    /**
     * 回站位的路走不动了的收场问题：带着此刻停在哪、睡前的站位在哪两样现场事实，
     * 收尾的话有处可对，不再只有一句"六百刻没有新进展"。读不到现场时只说走不动。
     */
    static Problem stuckWalkingBack(BlockPos nowFeet, WorldPosition homeSpot) {
        if (nowFeet == null || homeSpot == null) {
            return Problem.of(Problem.Kind.STUCK, "回站位的路走不动了", null);
        }
        return Problem.of(Problem.Kind.STUCK, "回站位的路走不动了：现在停在 "
                + nowFeet.toShortString() + "，睡前的站位在 "
                + new BlockPos(homeSpot.x(), homeSpot.y(), homeSpot.z()).toShortString(), null);
    }

    // 现在是不是已经站在睡前的位置附近：差一两格都算回来了。
    private boolean backAtHomeSpot() {
        if (now == null || now.player() == null) {
            return true;
        }
        var at = now.player().player().blockPosition();
        return at.distSqr(new BlockPos(homeSpot.x(), homeSpot.y(), homeSpot.z())) <= 4;
    }

    // 自己放的床还留在世界里时的一句交代：床在哪、重生点改没改。改没改以真实重生点读数为准：
    // 读到绑在这张床就说改到了，读到绑在别处就说没变；读不到时不冒充读数，但原版规则能推出的
    // 那句话照说——本任务观察到躺下成功（或被「不是晚上」「床边有怪」拒绝，原版在这两道检查前
    // 已设重生点）时，按原版规则重生点应已设到这张床，把推断与「读不到」分开讲。
    // 没放过床或已经收回来时为 null。
    private String bedLeftBehind() {
        BlockPos bed = placedBed();
        if (bed == null || bedCollected) {
            return null;
        }
        String where = "自己放的床留在 " + bed.toShortString();
        RespawnPoint.Reading reading = respawnReadings.get();
        if (reading != null && reading.status() == RespawnPoint.Status.READ) {
            RespawnPoint.Spot spot = reading.spot();
            if (spot.source() == RespawnPoint.Source.BED
                    && spot.x() == bed.getX() && spot.y() == bed.getY() && spot.z() == bed.getZ()) {
                return where + "，重生点已改到这张床";
            }
            return where + "，重生点没变，仍在 (" + spot.x() + ", " + spot.y() + ", " + spot.z() + ")";
        }
        if (bed.equals(spawnSetAt())) {
            return where + "，按原版规则重生点应已设到这张床，重生点读不到，没能确认";
        }
        return where + "，重生点读不到，改没改说不准";
    }

    // 夜里自己去睡了一觉要告诉 LLM：时间一下跳到天亮、人挪过地方，不说它就不知道。实机 10-14 角色夜里自己睡了两回，
    // 事件流里一条都没有，测试员下 sleep 只看到"现在睡不了"，前后对不上。没睡成也说一声为什么——
    // 但同一夜同一句失败只报第一次（实机 10-16 一晚 53 条），换了原因或换了夜再说。
    // 自己放的床没收回来（收不了、放在家里、没睡上就天亮了）也在这里说清床在哪、重生点改没改。
    @Override
    public String finishedNote(TaskResult result) {
        String note;
        if (result.details() instanceof SleepDetails details && details.enteredSleep()) {
            note = "天黑了，自己去床上睡了一觉" + (details.nightSkippedBySleep() ? "，一觉睡到了天亮" : "")
                    + "；" + result.summary();
        } else {
            note = result.status() == TaskResult.Status.DONE ? null : "天黑了想去睡，没睡成：" + result.summary();
        }
        if (note != null && !reports.shouldAnnounce(note)) {
            return null;
        }
        String left = bedLeftBehind();
        if (left == null || note != null && note.contains(left)) {
            return note;
        }
        return note == null ? "天黑了放下过一张床：" + left : note + "；" + left;
    }
}
