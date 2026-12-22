// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.fish;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BooleanSupplier;

import net.minecraft.core.BlockPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.spi.WantedItem;
import org.maiwithu.maicraft.behavior.approach.ProtectedCells;
import org.maiwithu.maicraft.behavior.navigation.TerrainPermit;
import org.maiwithu.maicraft.behavior.navigation.WalkReport;
import org.maiwithu.maicraft.behavior.navigation.WalkRun;
import org.maiwithu.maicraft.behavior.navigation.goal.GoalCompiler;
import org.maiwithu.maicraft.behavior.navigation.util.BlockPassability;
import org.maiwithu.maicraft.game.interaction.InteractionConfirmation;
import org.maiwithu.maicraft.game.interaction.PendingInteraction;
import org.maiwithu.maicraft.game.player.BackpackStack;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.progress.ProgressTracker;
import org.maiwithu.maicraft.kernel.result.Change;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.CloseReason;
import org.maiwithu.maicraft.kernel.task.Interruptibility;
import org.maiwithu.maicraft.kernel.task.Next;
import org.maiwithu.maicraft.kernel.task.PhasedTask;
import org.maiwithu.maicraft.kernel.task.Standing;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.behavior.experience.AttemptCollector;
import org.maiwithu.maicraft.behavior.experience.AttemptEnd;

/**
 * 钓鱼任务：备竿 → 找钓位 → 走到 → 瞄准抛竿 → 等咬钩 → 收竿取获，钓满收竿或一直钓。
 *
 * <p>钓上来的东西照单全收（鱼、垃圾、宝藏都算一次），以背包实际增长如实记账，不挑拣不伪造；
 * 鱼钩消失、钩住实体、抛出没入水、一竿没咬钩、收竿成功却整竿没进包都是失败重抛，连续五次结束（成功一次清零并清排除集）。
 * 等咬钩是正常干活，可以被打断；抛竿、收竿等游戏确认以及收竿后捡获记账期间停下不安全。
 */
class FishTask extends PhasedTask<FishTask.Phase> {

    /** 鱼竿的注册 ID：只认原版鱼竿。 */
    static final String FISHING_ROD = "minecraft:fishing_rod";
    /** 收竿后先等约 1 秒让原版把战利品抛向玩家，再走近去捡。F 游戏事实（收线冲量窗口）。 */
    private static final int LOOT_RETURN_GRACE_TICKS = 20;
    /** 连续 5 次失败抛竿就结束；成功一次清零。C 玩家常识。 */
    static final int MAX_FAILED_CASTS = 5;
    /** 两竿之间的短暂冷却。F 游戏事实。 */
    private static final int COOLDOWN_TICKS = 10;
    /** 抛竿、收竿各等游戏确认的期限。 */
    private static final int CONFIRM_TICKS = 30;
    /** 连续多少刻没有真实进展算卡住：比一竿最长的静默期（等咬钩 60 秒加收抛确认）长一截。 */
    private static final long STUCK_AFTER_TICKS = 1400;
    /** 瞄准收敛的角度余弦阈值（约 2°）：真实视线与抛投方向差得比这小才算瞄准到位。 */
    private static final double AIM_TOLERANCE_COS = 0.99939;
    /** 瞄准方向连续保持这么多刻才出手。 */
    private static final int AIM_SETTLE_TICKS = 2;
    /** 浮漂正常浮在水面等咬钩时，每隔这么多刻刷新一次等待态进度与状态描述（10 秒），避免正当等鱼 30-55 秒被外层误判无进展唤醒。 */
    static final int WAIT_BITE_PROGRESS_STEP_TICKS = 200;

    enum Phase { CHECK_ROD, GET_ROD, TAKE_ROD, FIND_SPOT, APPROACH, AIM, CAST, WAIT_BITE, REEL, COLLECT, COOLDOWN }

    /** 收竿是为了什么：钓到了要捡获，还是这一竿报废了要重抛。 */
    private enum ReelReason { KEEP, ABANDON }

    /** 收获段的内部次序：等冲量 → 捡 → 腾一格再捡。 */
    private enum CollectStep { GRACE, PICKUP, MAKEROOM }

    /** 一次抛竿到收竿的挂起事实：提交的确认、为什么收竿、报废时怎么交代。 */
    private static final class CastRun {
        PendingInteraction castPending;
        PendingInteraction reelPending;
        ReelReason reelReason;
        /** 报废这一竿的原因与水面要不要进排除集：收竿确认后照它交代。 */
        String scrapWhy;
        boolean scrapRejects;
        int aimSettled;
        /** 等咬钩推进了几刻：被打断的时间天然不计。 */
        int waitTicks;
        /** 最近一刻钩还挂着。 */
        boolean hookSeen;
        /** 最近一刻浮漂确实落在水里：仅浮漂在水中正常等鱼时按步长汇报等待态，防止卡在岸上也被当成正常等待。 */
        boolean hookInWater;
    }

    /** 收获段的现场：背包基线、动手前的掉落物、捡与腾的动作。 */
    private static final class CollectRun {
        CollectStep step = CollectStep.GRACE;
        int waited;
        Action pickup;
        Action makeRoom;
        /** 收竿确认那一刻的背包按物品计数：增长部分按差集归到这一竿名下。 */
        Map<String, Integer> baseline = Map.of();
        /** 收竿确认那一刻脚边已有的掉落物：捡拾动作只捡这一竿新冒出来的。 */
        Set<Integer> lootBefore = Set.of();
    }

    private final FishInput input;
    private final FishServices services;
    private final Permissions permissions;
    private final FishExperience experience;
    private final CastRun cast = new CastRun();
    private final CollectRun collect = new CollectRun();
    private final Set<BlockPos> excludedStances = new HashSet<>();
    private final Set<BlockPos> excludedLandings = new HashSet<>();
    /** 钓位重算只清一次排除集：清空再算仍找不到就如实结束，不来回打转。 */
    private boolean retriedAfterClear;
    private BlockPos spot;
    private BlockPos landing;
    /** 走向钓位的这一趟：看它报的是到了还是"已停下"。 */
    private WalkRun approachWalk;
    private int failedCasts;
    private int casts;
    private int caught;
    private int cooldownWaited;
    /** 跨竿累计的渔获明细（物品 ID → 总数）：终态摘要里带一份，外部不用翻逐竿记录。 */
    private final Map<String, Integer> totalGains = new HashMap<>();

    FishTask(FishInput input, FishServices services, Permissions permissions) {
        this(input, services, permissions, Phase.CHECK_ROD, AttemptCollector.disabled());
    }

    FishTask(FishInput input, FishServices services, Permissions permissions, Phase startPhase) {
        this(input, services, permissions, startPhase, AttemptCollector.disabled());
    }

    FishTask(FishInput input, FishServices services, Permissions permissions, Phase startPhase,
             AttemptCollector attempts) {
        super("钓鱼", startPhase, new ProgressTracker(STUCK_AFTER_TICKS,
                input.maxSeconds() > 0 ? input.maxSeconds() * 20 : Long.MAX_VALUE));
        this.input = input;
        this.services = services;
        this.permissions = permissions;
        this.experience = new FishExperience(Objects.requireNonNull(attempts, "attempts"));
    }

    @Override protected Action enter(Phase phase) {
        return switch (phase) {
            // 缺竿走拿到物品的引擎（身上、记得的容器、合成），弄不到以 NEED_ITEM 结束
            case GET_ROD -> services.obtain().actionFor(
                    new ItemRequest(WantedItem.ofItem(FISHING_ROD), 1, "钓鱼"), permissions, records());
            case TAKE_ROD -> services.toMainhand().moveToMainhand(FISHING_ROD).orElse(null);
            case APPROACH -> approachWalk = services.walks().start(GoalCompiler.standOn(spot),
                    TerrainPermit.of(permissions));
            // 冲量等待不需要动作，捡拾走拾取掉落物动作，背包满需要腾格时返回腾格动作，避免进入 MAKEROOM 时动作缺失抛异常。
            case COLLECT -> switch (collect.step) {
                case GRACE -> null;
                case PICKUP -> nextPickup();
                case MAKEROOM -> collect.makeRoom;
            };
            default -> null;
        };
    }

    @Override protected Next<Phase> tick(Phase phase, TickContext context) {
        if (phase == Phase.CAST && spot != null && !experience.active()) {
            experience.begin(spot, dimension(context), context.gameTick());
        }
        if (experience.active() && (phase == Phase.CAST || phase == Phase.WAIT_BITE || phase == Phase.REEL
                || phase == Phase.COLLECT)) {
            experience.advance(context.gameTick());
        }
        // 竿是唯一会耗尽的用具：耐久打空消灭（gear_broken 事件照发）或被拿走后如实结束，已钓到的照算。
        if (phase != Phase.CHECK_ROD && phase != Phase.GET_ROD && !hasRod(context)) {
            return Next.fail(Problem.of(Problem.Kind.NEED_ITEM,
                    "钓着钓着竿没了（耐久耗尽或不在身上了），已钓到 " + caught + " 次、抛了 " + casts + " 竿"));
        }
        return switch (phase) {
            case CHECK_ROD -> Next.go(hasRod(context) ? Phase.TAKE_ROD : Phase.GET_ROD,
                    hasRod(context) ? "鱼竿在身上" : "身上没有鱼竿，先弄一根");
            case GET_ROD -> runActionThen(context, () -> Next.go(Phase.TAKE_ROD, "弄到了鱼竿"));
            case TAKE_ROD -> takeRod(context);
            case FIND_SPOT -> findSpot(context);
            case APPROACH -> approach(context);
            case AIM -> aim(context);
            case CAST -> castAndConfirm(context);
            case WAIT_BITE -> waitBite(context);
            case REEL -> reel(context);
            case COLLECT -> collect(context);
            case COOLDOWN -> coolDown(context);
        };
    }

    private Next<Phase> takeRod(TickContext context) {
        // 鱼竿已经拿在主手（换手对已在主手的给空）：不用换，直接去找钓点。实机 10-14 现做的鱼竿正拿在手上，
        // 回回报"换不到主手，换手这条路还没接上"，一竿没抛。
        var player = context.player().player();
        if (action() == null && player != null && player.getMainHandItem().is(Items.FISHING_ROD)) {
            return Next.go(Phase.FIND_SPOT, "鱼竿已经在主手上");
        }
        if (action() == null) {
            // 身上有竿（上一阶段核对过）却换不到主手：换手这条还没接上，如实交代。
            return Next.fail(Problem.of(Problem.Kind.UNSUPPORTED, "鱼竿换不到主手，换手这条路还没接上"));
        }
        return runActionThen(context, () -> Next.go(Phase.FIND_SPOT, "鱼竿换到主手了"));
    }

    private Next<Phase> findSpot(TickContext context) {
        // 上一次被排除过的落点在小池塘里可能是唯一落点：全试过一轮后清空再算一次，不因一次不走运判这里钓不了。
        FishingSpot.Search search = FishingSpot.search(world(context), feet(context),
                excludedStances, excludedLandings, stance -> experience.preference(stance, dimension(context),
                        context.gameTick()));
        if (search instanceof FishingSpot.Search.NoLandingFromHere && !excludedLandings.isEmpty() && !retriedAfterClear) {
            retriedAfterClear = true;
            excludedLandings.clear();
            search = FishingSpot.search(world(context), feet(context), excludedStances, excludedLandings,
                    stance -> experience.preference(stance, dimension(context), context.gameTick()));
        }
        if (!(search instanceof FishingSpot.Search.Found found)) {
            return Next.fail(Problem.of(Problem.Kind.UNREACHABLE, FishingSpot.messageOf(search),
                    "沿着岸走到更开阔的水边再试，或先 travel 去别的水域"));
        }
        spot = found.stance();
        landing = found.landing();
        recordProgress("选定钓位与落点");
        return feet(context).equals(spot) ? Next.go(Phase.AIM, "就站在钓位上") : Next.go(Phase.APPROACH, "选定钓位");
    }

    private Next<Phase> approach(TickContext context) {
        ActionStatus status = runAction(context);
        if (status instanceof ActionStatus.Running) return Next.stay();
        // 走路报"已停下"不是到了钓位：收尾叫的停、落地了就站着等外层停下；
        // 被暂停、被让路的停让同一趟运行从原地接着走到钓位，不在半路瞄准下竿，也不重开一趟丢账本。
        if (approachWalk.report().state() == WalkReport.State.STOPPED) {
            if (approachWalk.report().stopCause() == WalkReport.StopCause.REQUESTED) return Next.stay();
            approachWalk.resume();
            return Next.stay();
        }
        if (status instanceof ActionStatus.Done) return Next.go(Phase.AIM, "到钓位了");
        // 走不到这个钓位：换下一个候选（不撞同一条路），找不到就按钓位搜索的三分流如实结束。
        excludedStances.add(spot);
        spot = null;
        landing = null;
        return Next.go(Phase.FIND_SPOT, "这个钓位走不过去，换下一个");
    }

    private Next<Phase> aim(TickContext context) {
        if (!landingStillClear(context)) {
            return scrapCast(context, "选中的水面被挡住了", true);
        }
        Vec3 eye = context.player().player().getEyePosition();
        Vec3 aim = CastTrajectory.aimPoint(eye, landing);
        context.player().input().lookAt(context.player().player(), aim);
        // 等真实视角转到位再出手：按这个俯仰角抛出去的钩子才会落到选中的水面。
        if (aimOnTarget(context, eye, aim)) {
            cast.aimSettled++;
            if (cast.aimSettled >= AIM_SETTLE_TICKS) return Next.go(Phase.CAST, "瞄准到位");
        } else {
            cast.aimSettled = 0;
        }
        return Next.stay();
    }

    private Next<Phase> castAndConfirm(TickContext context) {
        if (cast.castPending == null) {
            if (!landingStillClear(context)) return scrapCast(context, "选中的水面被挡住了", true);
            if (!context.player().canInteractThisTick()) return Next.stay();
            PendingInteraction submitted = context.player().interactionSender().useItem(context.player(), InteractionHand.MAIN_HAND,
                    new HookConfirmation(services.hooks()::hasHook), CONFIRM_TICKS);
            // 提交入口这一刻不收：竿下一刻再抛，选好的水面与瞄准都还在。
            if (submitted == null) return Next.stay();
            cast.castPending = submitted;
            return Next.stay();
        }
        cast.castPending = context.player().interactionSender().poll(context.player(), cast.castPending);
        if (!cast.castPending.terminal()) return Next.stay();
        PendingInteraction settled = cast.castPending;
        cast.castPending = null;
        if (settled.status() == PendingInteraction.Status.CONFIRMED_APPLIED) {
            casts++;
            recordProgress("抛出第 " + casts + " 竿");
            cast.waitTicks = 0;
            return Next.go(Phase.WAIT_BITE, "抛竿确认，角色关联上了新的鱼钩");
        }
        if (settled.status() == PendingInteraction.Status.UNCERTAIN) {
            // 抛没抛出去都没能确认：记录事实后结束，不盲目再抛一次把状态搅浑。
            recordUnconfirmed(new Change(Change.Kind.OTHER, "抛竿", 1, "提交后没能确认鱼钩有没有关联上"));
            return Next.fail(Problem.of(Problem.Kind.STUCK, "抛竿没能确认结果，不再重抛"));
        }
        return scrapCast(context, "游戏没有确认抛竿", false);
    }

    private Next<Phase> waitBite(TickContext context) {
        cast.hookSeen = services.hooks().hasHook();
        cast.hookInWater = services.hooks().hookInWater();
        cast.waitTicks++;
        // 中间被别的事插过队、错过了一口，不用收竿重抛：原版鱼跑了会再来咬，钩还在水里就接着等，像人一样。
        // 原先按世界时间隔了一截就当"让位期间咬了没收"，收竿重抛；服务器同步时间一跳就误判，
        // 实机 10-14 一竿刚抛下就收、收了又抛，像右键连点器，连着五次就判抛竿失败收场。
        BiteWatch.Decision decision = BiteWatch.judge(new BiteWatch.BiteFacts(cast.hookSeen,
                services.hooks().isBiting(), services.hooks().hookedEntity(),
                cast.hookInWater, cast.waitTicks));
        return switch (decision.step()) {
            case WAIT -> {
                // 浮漂确实落水且在正常等咬钩窗口内：每 10 秒记一次等待态进展，避免正当钓鱼 33-55 秒被站桩看门狗误判无进展唤醒。
                if (cast.hookSeen && cast.hookInWater && cast.waitTicks % WAIT_BITE_PROGRESS_STEP_TICKS == 0) {
                    recordProgress("浮漂在水面等咬钩（已等 " + (cast.waitTicks / 20) + " 秒）");
                }
                yield Next.stay();
            }
            case REEL_IN -> {
                recordProgress("咬钩了，正在收竿");
                yield beginReel(ReelReason.KEEP, null, false);
            }
            case REEL_AND_SCRAP -> beginReel(ReelReason.ABANDON,
                    BiteWatch.reason(decision.step(), cast.waitTicks), decision.rejectsLanding());
            case SCRAP_GONE -> scrapCast(context, BiteWatch.reason(decision.step(), cast.waitTicks), false);
        };
    }

    private Next<Phase> reel(TickContext context) {
        if (cast.reelPending == null) {
            if (!context.player().canInteractThisTick()) return Next.stay();
            PendingInteraction submitted = context.player().interactionSender().useItem(context.player(), InteractionHand.MAIN_HAND,
                    new HookConfirmation(() -> !services.hooks().hasHook()), CONFIRM_TICKS);
            // 提交入口这一刻不收：收竿下一刻再发，钩还在水里就还收得回来。
            if (submitted == null) return Next.stay();
            cast.reelPending = submitted;
            return Next.stay();
        }
        cast.reelPending = context.player().interactionSender().poll(context.player(), cast.reelPending);
        if (!cast.reelPending.terminal()) return Next.stay();
        PendingInteraction settled = cast.reelPending;
        cast.reelPending = null;
        if (settled.status() == PendingInteraction.Status.CONFIRMED_APPLIED) {
            if (cast.reelReason == ReelReason.KEEP) return startCollect(context);
            // 报废的一竿收干净了：按暂存的原因排除水面并计数，连续五次结束。
            return finishScrap(cast.scrapWhy, cast.scrapRejects);
        }
        if (settled.status() == PendingInteraction.Status.UNCERTAIN) {
            recordUnconfirmed(new Change(Change.Kind.OTHER, "收竿", 1, "提交后没能确认鱼钩消失"));
            return Next.fail(Problem.of(Problem.Kind.STUCK, "收竿没能确认结果，不再重发"));
        }
        return scrapCast(context, "收竿没有生效", false);
    }

    private Next<Phase> collect(TickContext context) {
        return switch (collect.step) {
            case GRACE -> {
                // 先等约 1 秒：原版收线把战利品抛向玩家，这段时间多半已经被拾取包络吸进包；
                // 基线在收竿确认那一刻就记好了，这里飞进来的照样算这一竿的。
                if (++collect.waited < LOOT_RETURN_GRACE_TICKS) yield Next.stay();
                collect.step = CollectStep.PICKUP;
                yield Next.go(Phase.COLLECT, "冲量窗口过了，开始捡这一竿的钓获");
            }
            case PICKUP -> {
                ActionStatus status = runAction(context);
                if (status instanceof ActionStatus.Running) yield Next.stay();
                if (status instanceof ActionStatus.Done) yield settleLoot(context);
                // 捡不动多半是背包放不下：先腾一格再来一轮；腾不动以原问题如实结束，已钓到的照算。
                if (backpackFreeSlots(context) > 0) yield Next.fail(((ActionStatus.Failed) status).problem());
                collect.step = CollectStep.MAKEROOM;
                collect.makeRoom = services.space().makeRoom(1, "捡起钓获", Set.of(FISHING_ROD), permissions, records());
                yield Next.go(Phase.COLLECT, "背包放不下钓获，先腾一格");
            }
            case MAKEROOM -> runActionThen(context, () -> {
                collect.step = CollectStep.PICKUP;
                collect.pickup = null;
                return Next.go(Phase.COLLECT, "腾出了地方，接着捡");
            });
        };
    }

    /** 捡拾结算：以背包实际增长确认拿到；对得上才记一次收获，整竿没进包记一次失败竿重抛，不冒充钓到。 */
    private Next<Phase> settleLoot(TickContext context) {
        collect.pickup = null;
        Map<String, Integer> now = itemCounts(context);
        int growth = 0;
        Map<String, Integer> gains = new HashMap<>();
        for (Map.Entry<String, Integer> entry : now.entrySet()) {
            int before = collect.baseline.getOrDefault(entry.getKey(), 0);
            if (entry.getValue() > before) {
                gains.put(entry.getKey(), entry.getValue() - before);
                growth += entry.getValue() - before;
            }
        }
        experience.finish(growth > 0 ? AttemptEnd.DONE : AttemptEnd.BLOCKED, "");
        if (growth <= 0) {
            // 收竿确认了、钓获却一件都没进包：整竿钓获没进包是正常游戏事件（鱼没上钩时收线、东西掉进水里捞不到），
            // 记一次失败竿接着钓；连续多次都这样才结束，不把一次不走运当成钓不了。
            recordAttempt("抛竿", "收竿成功了，但没有钓获进背包");
            failedCasts++;
            ZeroLootOutcome outcome = zeroLootOutcome(failedCasts, caught, casts);
            if (outcome.stop()) {
                return Next.fail(Problem.of(Problem.Kind.STUCK, outcome.message()));
            }
            cooldownWaited = 0;
            return Next.go(Phase.COOLDOWN, outcome.message());
        }
        // 钓到什么记什么：按背包差集一条 item_gained，垃圾和宝藏与鱼同样记账，并立刻纳入短期保护防顺手消耗。
        gains.forEach((itemId, count) -> recordChange(Change.of(Change.Kind.ITEM_GAINED, itemId, count)));
        services.protectLoot().accept(gains);
        caught++;
        accumulateGains(gains);
        // 成功一竿清零失败计数并清排除集：小池塘的落点重新可用，清空重算的限额也重新给一次。
        failedCasts = 0;
        excludedLandings.clear();
        excludedStances.clear();
        retriedAfterClear = false;
        if (input.count() > 0 && caught >= input.count()) {
            return Next.done(TaskResult.done(finalSummary(caught, casts, totalGains)));
        }
        cooldownWaited = 0;
        return Next.go(Phase.COOLDOWN, "第 " + caught + " 次收获进了背包");
    }

    private Next<Phase> coolDown(TickContext context) {
        if (++cooldownWaited < COOLDOWN_TICKS) return Next.stay();
        return Next.go(Phase.CHECK_ROD, "短暂冷却，来下一竿");
    }

    /** 整竿钓获没进包的结算结论：到失败竿上限就停，其余重抛。 */
    record ZeroLootOutcome(boolean stop, String message) {}

    /**
     * 零获竿的结算判断（纯函数，离线可测）：记一次失败竿接着钓；
     * 连续五次都这样才按卡住结束——和抛竿失败共用同一个计数，成功一次清零。
     */
    static ZeroLootOutcome zeroLootOutcome(int failedCasts, int caught, int casts) {
        if (failedCasts >= MAX_FAILED_CASTS) {
            return new ZeroLootOutcome(true,
                    "连续 " + failedCasts + " 次收竿都没有钓获进背包（已钓到 " + caught + " 次、抛了 " + casts + " 竿）");
        }
        return new ZeroLootOutcome(false, "这一竿没有钓获进背包，重抛");
    }

    /** 一竿的钓获并入跨竿累计账：终态摘要按这份账念明细。 */
    void accumulateGains(Map<String, Integer> gains) {
        gains.forEach((itemId, count) -> totalGains.merge(itemId, count, Integer::sum));
    }

    /** 终态摘要：次数、竿数，再附上按数量降序的累计渔获明细；一件没钓到时保持原句。 */
    static String finalSummary(int caught, int casts, Map<String, Integer> gains) {
        return "钓到了 " + caught + " 次，抛了 " + casts + " 竿" + lootDetail(gains);
    }

    /** 把累计渔获折成"（minecraft:cod ×2、minecraft:salmon ×1）"附在摘要尾部；一件没钓到时返回空串。 */
    static String lootDetail(Map<String, Integer> gains) {
        if (gains.isEmpty()) return "";
        List<Map.Entry<String, Integer>> sorted = new ArrayList<>(gains.entrySet());
        // 数量多的排前头；同数的按物品 ID 排，保证同一份账每次念出来都一样。
        sorted.sort((left, right) -> !left.getValue().equals(right.getValue())
                ? right.getValue() - left.getValue() : left.getKey().compareTo(right.getKey()));
        StringBuilder out = new StringBuilder("（");
        for (Map.Entry<String, Integer> entry : sorted) {
            if (out.length() > 1) out.append('、');
            out.append(entry.getKey()).append(" ×").append(entry.getValue());
        }
        return out.append('）').toString();
    }

    /** 报废这一竿：钩还挂着先收掉（收竿确认后再交代），钩已经没了直接结算。 */
    private Next<Phase> scrapCast(TickContext context, String why, boolean rejectLanding) {
        if (services.hooks().hasHook()) {
            cast.scrapWhy = why;
            cast.scrapRejects = rejectLanding;
            return beginReel(ReelReason.ABANDON, why, rejectLanding);
        }
        return finishScrap(why, rejectLanding);
    }

    /** 报废的结算：水面按原因进排除集，计数加一；连续五次结束（UNREACHABLE，建议换开阔的岸边）。 */
    private Next<Phase> finishScrap(String why, boolean rejectLanding) {
        experience.finish(AttemptEnd.BLOCKED, why);
        recordAttempt("抛竿", why);
        if (rejectLanding && landing != null) excludedLandings.add(landing);
        failedCasts++;
        if (failedCasts >= MAX_FAILED_CASTS) {
            return Next.fail(Problem.of(Problem.Kind.UNREACHABLE,
                    why + "，连续 " + failedCasts + " 次抛竿失败；建议换到开阔的岸边再试"));
        }
        spot = null;
        landing = null;
        return Next.go(Phase.FIND_SPOT, why + "，重找钓位");
    }

    private Next<Phase> beginReel(ReelReason reason, String scrapWhy, boolean scrapRejects) {
        cast.reelReason = reason;
        cast.scrapWhy = scrapWhy;
        cast.scrapRejects = scrapRejects;
        return Next.go(Phase.REEL, reason == ReelReason.KEEP ? "咬钩，收竿" : "先收掉挂着的钩");
    }

    private Next<Phase> startCollect(TickContext context) {
        collect.step = CollectStep.GRACE;
        collect.waited = 0;
        collect.pickup = null;
        collect.makeRoom = null;
        // 收竿确认这一刻记背包与脚边掉落物：鱼获大约半秒就飞到身上被吸进包，
        // 等飞回来再记，基线里已经有这条鱼，就会把钓到了当成没钓到。
        collect.baseline = itemCounts(context);
        collect.lootBefore = services.pickups().nearby();
        return Next.go(Phase.COLLECT, "收竿确认，等战利品飞回来");
    }

    /** 落点此刻还开不开阔：水没了或弹道被挡住的落点不再抛第二次。 */
    private boolean landingStillClear(TickContext context) {
        if (landing == null) return false;
        FishingSpot.World world = world(context);
        return world.castableWater(landing)
                && CastTrajectory.clearsTerrain(context.player().player().getEyePosition(), landing,
                        world::terrainBlocked);
    }

    /** 真实视线是否已对准抛投方向：方向点积过线才算瞄准到位。 */
    private boolean aimOnTarget(TickContext context, Vec3 eye, Vec3 aim) {
        Vec3 wanted = aim.subtract(eye).normalize();
        var player = context.player().player();
        Vec3 looking = Vec3.directionFromRotation(player.getXRot(), player.getYRot());
        return wanted.dot(looking) >= AIM_TOLERANCE_COS;
    }

    private boolean hasRod(TickContext context) {
        WantedItem rod = WantedItem.ofItem(FISHING_ROD);
        for (BackpackStack stack : context.player().backpack().stacks()) {
            if (rod.matches(stack.itemId(), Set.of())) return true;
        }
        // 离线替身没有角色对象：副手查不了就只认背包，实机上有角色时连副手一起认。
        var player = context.player().player();
        return player != null && player.getOffhandItem().is(Items.FISHING_ROD);
    }

    private int backpackFreeSlots(TickContext context) {
        return context.player().backpack().freeSlots();
    }

    private Map<String, Integer> itemCounts(TickContext context) {
        Map<String, Integer> counts = new HashMap<>();
        for (BackpackStack stack : context.player().backpack().stacks()) {
            counts.merge(stack.itemId(), stack.count(), Integer::sum);
        }
        return counts;
    }

    private FishingSpot.World world(TickContext context) {
        return new LiveFishingWorld(context.player(), services.protectedCells());
    }

    private BlockPos feet(TickContext context) {
        return context.player().player().blockPosition();
    }

    private Action nextPickup() {
        collect.pickup = services.pickups().pickUpNewSince(collect.lootBefore);
        return collect.pickup;
    }

    /** 暴露当前阶段给同包测试核对防打断与阶段流转。 */
    Phase currentPhase() {
        return phase();
    }

    /** 等咬钩可以被打断；抛竿、收竿等游戏确认以及收竿后捡获记账期间停下不安全。 */
    @Override public Interruptibility interruptibility(TickContext context) {
        if (phase() == Phase.REEL && cast.reelPending != null) return Interruptibility.UNSAFE_TO_STOP;
        if (phase() == Phase.CAST && cast.castPending != null) return Interruptibility.UNSAFE_TO_STOP;
        // 收竿后正在等战利品飞回、捡拾并核对背包增长记账：此时被打断会改变背包内容，
        // 导致本竿钓获对不上账，需等记完账再允许低优生存需求插队。
        if (phase() == Phase.COLLECT) return Interruptibility.UNSAFE_TO_STOP;
        return super.interruptibility(context);
    }

    @Override protected String doing() {
        if (phase() == Phase.WAIT_BITE && cast.hookSeen && cast.hookInWater) {
            int bucketSeconds = (cast.waitTicks / WAIT_BITE_PROGRESS_STEP_TICKS) * (WAIT_BITE_PROGRESS_STEP_TICKS / 20);
            String elapsed = bucketSeconds <= 0 ? "刚落水" : "已等 " + bucketSeconds + " 秒";
            return "第 " + Math.max(1, casts) + " 竿浮漂在水面等咬钩（" + elapsed + "，正常等鱼中）";
        }
        return super.doing();
    }

    @Override protected String describePhase(Phase value) {
        return switch (value) {
            case CHECK_ROD -> "检查鱼竿";
            case GET_ROD -> "去拿鱼竿";
            case TAKE_ROD -> "换鱼竿到主手";
            case FIND_SPOT -> "找钓位";
            case APPROACH -> "走到钓位";
            case AIM -> "瞄准水面";
            case CAST -> "抛竿";
            case WAIT_BITE -> "等鱼咬钩";
            case REEL -> "收竿";
            case COLLECT -> "收钓获";
            case COOLDOWN -> "短暂冷却";
        };
    }

    @Override protected FishDetails details() {
        return new FishDetails(caught, casts);
    }

    private static String dimension(TickContext context) {
        if (context.player() == null || context.player().gameLevel() == null) return "unknown";
        return context.player().gameLevel().dimension().location().toString();
    }

    @Override protected void onSettled(TaskResult result, CloseReason reason) {
        AttemptEnd end = switch (result.status()) {
            case DONE -> AttemptEnd.DONE;
            case CANCELLED -> AttemptEnd.CANCELLED;
            case PARTIAL, FAILED -> AttemptEnd.BLOCKED;
        };
        experience.finish(end, result.problem() == null ? reason.name() : result.problem().kind().name());
    }

    /** 抛出后钩要挂上、收线后钩要消失：以角色关联的鱼钩出现与消失确认这两下交互。 */
    private record HookConfirmation(BooleanSupplier expected) implements InteractionConfirmation {
        @Override public Outcome observe(PlayerContext context) {
            return expected.getAsBoolean() ? Outcome.APPLIED : Outcome.PENDING;
        }

        @Override public int stableTicksRequired() {
            return 1;
        }
    }

    /** 不给次数就一直钓：常驻任务豁免内核的兜底时限，卡没卡住由进度跟踪负责。 */
    static final class StandingFish extends FishTask implements Standing {
        StandingFish(FishInput input, FishServices services, Permissions permissions) {
            super(input, services, permissions);
        }

        StandingFish(FishInput input, FishServices services, Permissions permissions, AttemptCollector attempts) {
            super(input, services, permissions, Phase.CHECK_ROD, attempts);
        }
    }

    /** 钓位判断的生产读取实现：站位、水面、保护与弹道碰撞都从当刻的角色现场读。 */
    private static final class LiveFishingWorld implements FishingSpot.World {
        private final PlayerContext context;
        private final ProtectedCells protectedCells;

        LiveFishingWorld(PlayerContext context, ProtectedCells protectedCells) {
            this.context = context;
            this.protectedCells = protectedCells;
        }

        @Override public boolean isLoaded(BlockPos pos) {
            return context.gameLevel().isLoaded(pos);
        }

        @Override public boolean dryStance(BlockPos pos) {
            var level = context.gameLevel();
            return level.getFluidState(pos).isEmpty()
                    && level.getFluidState(pos.above()).isEmpty()
                    && BlockPassability.canWalkThrough(level, pos)
                    && BlockPassability.canWalkThrough(level, pos.above())
                    && BlockPassability.canWalkOn(level, pos.below());
        }

        @Override public boolean castableWater(BlockPos pos) {
            var level = context.gameLevel();
            var fluid = level.getFluidState(pos);
            if (!fluid.is(FluidTags.WATER) || !fluid.isSource()) return false;
            if (level.getFluidState(pos.above()).is(FluidTags.WATER)) return false;
            return level.getBlockState(pos.above()).getCollisionShape(level, pos.above()).isEmpty();
        }

        @Override public boolean protectedCell(BlockPos pos) {
            return protectedCells.contains(pos);
        }

        @Override public boolean terrainBlocked(Vec3 from, Vec3 to) {
            var hit = context.gameLevel().clip(new ClipContext(from, to,
                    ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, context.player()));
            return hit.getType() != HitResult.Type.MISS;
        }
    }
}
