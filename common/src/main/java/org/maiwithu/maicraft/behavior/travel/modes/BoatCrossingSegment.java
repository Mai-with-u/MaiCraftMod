// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.travel.modes;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.vehicle.Boat;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import org.maiwithu.maicraft.behavior.navigation.TerrainPermit;
import org.maiwithu.maicraft.behavior.navigation.WalkReport;
import org.maiwithu.maicraft.behavior.navigation.WalkRun;
import org.maiwithu.maicraft.behavior.navigation.goal.GoalCompiler;
import org.maiwithu.maicraft.behavior.travel.spi.TravelSegment;
import org.maiwithu.maicraft.game.interaction.InteractionConfirmation;
import org.maiwithu.maicraft.game.interaction.InteractionSubmission;
import org.maiwithu.maicraft.game.interaction.PendingInteraction;
import org.maiwithu.maicraft.game.player.BackpackStack;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.player.PlayerInput;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.result.Change;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.Interruptibility;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.behavior.travel.modes.WaterCrossing;
import org.maiwithu.maicraft.game.world.InteractionRange;

/**
 * 划一段船：备船（身上有船换到主手，岸边停着的船直接走过去用）→ 走到岸边能放船的站位 →
 * 对着水面放船、确认附近真的出现一条新船 → 右键坐上去、确认坐的正是它 → 按住前进、左右转向朝靠岸点划，
 * 每刻看前方避障（顶到岸、搁浅、睡莲、冰先倒退再转向，连着几个观察窗没真近靠岸点换下一个；
 * 到冲滩距离以内岸不算障碍，故意往岸上蹭到够得着下船的地方）→
 * 贴岸按住潜行下船、确认人不在船上、脚下站得住 → 船留在岸边不收，位置记进世界记忆，站稳交还行程。
 *
 * <p>路上饿了、被打照常让生存需求打断：松开按键、船停在原地，回来接着划。
 * 没划到（船碎了、被人拉下船、连着倒退也转不过去）如实说停在哪、为什么，行程从落点重新规划。
 */
final class BoatCrossingSegment implements TravelSegment {

    /** 划一段的几步。 */
    enum Step { PREP, WALK, PLACE, MOUNT, ROW, DISMOUNT, SETTLE }

    /** 放船等服务器确认的期限。 */
    private static final int CONFIRM_TIMEOUT_TICKS = 30;
    /** 放船前转头对准最多等这么多刻（2 秒）；再对不准就照当前落点出手，让原版自己结算，不替它预判。 */
    private static final int AIM_PATIENCE_TICKS = 40;
    /** 下了船这么多刻还站不到地上（也没站得住的地方）就按落水收场。 */
    private static final int DISMOUNT_SETTLE_LIMIT_TICKS = 60;
    /** 离靠岸点这么近（格）就开始贴岸下船。 */
    private static final double ARRIVAL_DISTANCE = 2.0;
    /** 上岸后脚下这么多刻没动算站稳。 */
    private static final int STILL_TICKS = 10;

    private final BoatCrossing.Plan plan;
    private final Permissions permissions;
    private final DimensionTravelServices services;

    private Step step = Step.PREP;
    private Action current;
    private WalkRun walk;
    private UUID boatId;
    private int landingIndex;
    private Set<UUID> boatsBefore = Set.of();
    private int boatItemsBefore;
    private boolean boatPlaced;
    /** 放船那一下的提交与确认：收下、逐刻结算与边界收尾都由它推进。 */
    private final InteractionSubmission boatPlacement = new InteractionSubmission();
    private long lastTick = Long.MIN_VALUE;
    private int afterDismountTicks;
    /** 放船前转头对准已经等了几刻。 */
    private int aimTicks;
    /** 这一窗的进展账：离靠岸点记过的最好成绩；刚开划或刚换靠岸点为负，第一个观察窗先立账。 */
    private double bestDistance = -1;
    private long windowStart;
    private int stalledWindows;
    private int reverseTicksLeft;
    private boolean stopRequested;
    private BlockPos lastFeet;
    private int still;
    private BlockPos leftTheBoatAt;
    private final List<Change> changes = new ArrayList<>();

    BoatCrossingSegment(BoatCrossing.Plan plan, Permissions permissions, DimensionTravelServices services) {
        this.plan = plan;
        this.permissions = permissions;
        this.services = services;
    }

    /** 这一段朝哪划、在哪上岸：靠岸点挨个换，全换完还没到就停在这里如实说。 */
    private BlockPos landing() {
        return plan.landings().get(Math.min(landingIndex, plan.landings().size() - 1));
    }

    private Function<BlockPos, Optional<BlockState>> reader() {
        return services.world()::stateAt;
    }

    @Override public ActionStatus tick(TickContext context) {
        PlayerContext live = services.context().get();
        if (live == null || live.player() == null) {
            return failed("角色不在世界里，划不了船", Problem.Kind.INTERNAL_ERROR, null);
        }
        if (lastTick == live.gameTick()) return ActionStatus.running();
        lastTick = live.gameTick();
        if (live.input().humanTookOver()) {
            releaseKeys(live);
            return failed("划船途中人接回了角色，这一段停下", Problem.Kind.STUCK, null);
        }
        // 放船提交未取走（含当刻同步达终态）时先结算，确保不会跳过阶段推进或卡住占位。
        if (boatPlacement.hasPending()) {
            ActionStatus settled = settlePending(live);
            if (settled != null) return settled;
        }
        // 被要求停下、还没坐上船（备船、走到岸边、放船、走过去坐上）：停在原地，不再放船、上船、划出去；
        // 手上那一下要先收尾（走路跳在半空）就先推进它到落地站稳，再收掉它停下。放船等确认的那一下等完再停；
        // 正好这一刻已经坐进船里的，照划船时被叫停的样子在水面停下。
        if (stopRequested && !boatPlacement.awaitingConfirmation() && step != Step.ROW && step != Step.DISMOUNT && step != Step.SETTLE
                && !(live.player().getVehicle() instanceof Boat)) {
            if (current != null && !current.stoppedSafely()) {
                current.tick(context);
                return ActionStatus.running();
            }
            dropCurrent();
            return failed("按要求停下，停在 " + live.player().blockPosition().toShortString() + "，还没坐上船",
                    Problem.Kind.STUCK, null);
        }
        // 手上没有动作：按步骤起下一步；走到那一步先看停稳的运行能不能从原地接着走。
        if (current == null) {
            if (step == Step.WALK) return resumeWalk();
            return switch (step) {
                case PREP -> prep(live);
                case PLACE -> place(live);
                case MOUNT -> mount(live);
                case ROW -> row(live);
                case DISMOUNT -> dismount(live);
                case SETTLE -> settleDown(live);
                default -> ActionStatus.running();
            };
        }
        // 推进手上的动作（换主手、走到、坐上船、下船）；做完按步骤接下一步，走不到如实失败。
        ActionStatus status = current.tick(context);
        // 走到被停下（暂停或让路）：先把手松开，回来让停稳的运行从原地接着走；收尾叫的停不在此列。
        if (current == walk && walk.report().state() == WalkReport.State.STOPPED
                && walk.report().stopOutcome() == WalkReport.StopOutcome.RESUME) current = null;
        if (status instanceof ActionStatus.Running) return status;
        dropCurrent();
        Problem problem = status instanceof ActionStatus.Failed failed ? failed.problem() : null;
        if (step == Step.PREP) return afterPrep(problem, live);
        if (step == Step.WALK) return afterWalk(problem, live);
        // 放船前补的那次换手：换好了下一刻接着放，换不成如实说。
        if (step == Step.PLACE) return afterRearm(problem);
        // 坐上船、潜行下船的动作自己有了结论：没做成如实把原因交上去，做成了下一步由各自的步骤接着看。
        if (problem != null) return failed(problem.message(), problem.kind(), problem.suggestion());
        return ActionStatus.running();
    }

    // 备船：已经坐在原版船里（上一段没划完接着划）直接去划；岸边停着的船走过去坐；身上有船换到主手去放。
    private ActionStatus prep(PlayerContext live) {
        if (live.player().getVehicle() instanceof Boat riding) {
            boatId = riding.getUUID();
            return startRowing();
        }
        if (plan.existingBoat() != null) {
            // 船浮在水面上，"船旁"得站在岸边的干地上：站位按干地事实挑（与放船站位、靠岸点同一份），
            // 一柱都挑不出才退回原来的邻格清单，让走到照常去试、到不了如实说。
            List<BlockPos> stances = BoatCrossing.moorSideStances(reader(), plan.existingBoat());
            return walkTo(plan.existingBoat(), stances.isEmpty() ? neighborsOf(plan.existingBoat()) : stances);
        }
        if (plan.boatItem() != null) {
            Optional<Action> move = services.toMainhand().moveToMainhand(plan.boatItem());
            if (move.isEmpty()) {
                // 换手动作给空分两种：船物品已在主手，照常去放；开跑这一刻身上已经没有它（报价与开跑之间背包变了）
                // 就如实早停、说明现场，不走到岸边对着别的东西空站到停滞闸。身上有没有它，
                // 与报价用同一份身上清单认，两条路径认的是同一批东西。
                Optional<String> reason = missingBoatReason(plan.boatItem(),
                        stillCarried(plan.boatItem()), mainHandItemId(live));
                if (reason.isPresent()) return failed(reason.get(), Problem.Kind.UNSUPPORTED, null);
                return walkTo(plan.launchFeet(), List.of(plan.launchFeet()));
            }
            current = move.get();
            return ActionStatus.progressed();
        }
        return failed("身上没有船物品，岸边也没有停着的空船，划不了这一段", Problem.Kind.UNSUPPORTED, null);
    }

    // 换好主手：走到放船的岸边站位。
    private ActionStatus afterPrep(Problem problem, PlayerContext live) {
        if (problem != null) {
            return failed("船物品换不到主手：" + problem.message(), problem.kind(), problem.suggestion());
        }
        return walkTo(plan.launchFeet(), List.of(plan.launchFeet()));
    }

    // 到了岸边发现船不在手上补的那次换手：换好了下一刻接着放船，换不成如实说。
    private ActionStatus afterRearm(Problem problem) {
        if (problem != null) {
            return failed("到岸边后船物品换不到主手：" + problem.message(), problem.kind(), problem.suggestion());
        }
        return ActionStatus.running();
    }

    /** 这格水面在格内的高度：读得到流体就按它的，读不到按满格活水的。 */
    private double surfaceHeight(BlockPos water) {
        return services.world().stateAt(water)
                .map(BlockState::getFluidState)
                .filter(fluid -> !fluid.isEmpty())
                .map(fluid -> (double) fluid.getOwnHeight())
                .orElse(BoatLaunchSpots.SOURCE_WATER_SURFACE);
    }

    // 走到岸边站位（或停着的船旁）：交给走到；被让路停稳后由运行自己从原地接着走。
    private ActionStatus walkTo(BlockPos target, List<BlockPos> stances) {
        step = Step.WALK;
        walk = services.walks().start(GoalCompiler.interactionStances(target, stances),
                TerrainPermit.of(permissions));
        current = walk;
        return ActionStatus.progressed();
    }

    // 走到被暂停或让路后回来：停稳的运行从原地接着走（收尾叫的停不续）；还没来得及停的重新接上手上的运行照旧走。
    private ActionStatus resumeWalk() {
        if (current != null) return ActionStatus.running();
        if (walk != null && walk.report().state() == WalkReport.State.STOPPED
                && walk.report().stopOutcome() == WalkReport.StopOutcome.RESUME) walk.resume();
        current = walk;
        return ActionStatus.progressed();
    }

    private ActionStatus afterWalk(Problem problem, PlayerContext live) {
        if (problem != null) {
            return failed("走不到岸边" + (plan.existingBoat() != null ? "停着的船旁" : "能放船的站位")
                    + "：" + problem.message(), problem.kind(), problem.suggestion());
        }
        return plan.existingBoat() != null ? mount(live) : place(live);
    }

    // 放船：先确认船真在主手，再对准勘测好的那格水面上离岸够远的一点，准星真落到那一点附近才出手；
    // 附近恰好新出现一条普通船才算放成了。
    private ActionStatus place(PlayerContext live) {
        step = Step.PLACE;
        var player = live.player();
        // 走到岸边这一路，寻路引擎垫路、挖路会切快捷栏、把备好的船顶回背包，到了岸边手上拿的是圆石：
        // 放船前先看主手是不是船，不是就再换一次手；船已经不在身上了如实说，不拿着别的东西对水面右键等一个不会来的确认。
        if (!BoatCrossing.isBoatItem(mainHandItemId(live))) {
            Optional<Action> move = services.toMainhand().moveToMainhand(plan.boatItem());
            if (move.isEmpty()) {
                Optional<String> reason = missingBoatReason(plan.boatItem(),
                        stillCarried(plan.boatItem()), mainHandItemId(live));
                if (reason.isPresent()) return failed(reason.get(), Problem.Kind.UNSUPPORTED, null);
                return failed("船物品（" + plan.boatItem() + "）在身上却换不到主手，手上拿着的是 " + mainHandItemId(live),
                        Problem.Kind.INTERNAL_ERROR, null);
            }
            current = move.get();
            return ActionStatus.progressed();
        }
        // 原版把船放在准星命中的那一点，船体 1.375 宽：对着水格正中心放，命中点离岸只有三分之一格，
        // 船体压回脚下的岸方块、也压到自己，服务端判碰撞不放、什么也不说，这边只等到确认窗到期。
        // 落点要离岸边那条线够远，船体才落在水里。
        Vec3 aim = BoatLaunchSpots.launchAim(plan.launchFeet(), plan.launchWater(), surfaceHeight(plan.launchWater()));
        look(live, aim, false);
        Vec3 eye = player.getEyePosition();
        if (eye.distanceTo(aim) > InteractionRange.blockReach(player)) return ActionStatus.running();
        // 准星得正落在那格水面上：没对准下一刻接着转，不出手。
        var hit = live.gameLevel().clip(new ClipContext(eye, eye.add(player.getViewVector(1)
                .scale(InteractionRange.blockReach(player))), ClipContext.Block.OUTLINE, ClipContext.Fluid.ANY, player));
        if (hit.getType() != HitResult.Type.BLOCK || !hit.getBlockPos().equals(plan.launchWater())) {
            return ActionStatus.running();
        }
        // 转头还没转到位时落点偏向岸边，出手船体会压到岸：再等一刻；等得太久就照现在的落点出手，让原版自己结算。
        if (!BoatLaunchSpots.aimedWell(hit.getLocation(), aim) && ++aimTicks < AIM_PATIENCE_TICKS) {
            return ActionStatus.running();
        }
        if (!live.canInteractThisTick()) return ActionStatus.running();
        boatsBefore = new HashSet<>();
        for (Boat boat : live.gameLevel().getEntitiesOfClass(Boat.class, new AABB(plan.launchWater()).inflate(2))) {
            boatsBefore.add(boat.getUUID());
        }
        PendingInteraction submitted = boatPlacement.submit(live, c -> c.interactionSender().useItem(c,
                InteractionHand.MAIN_HAND,
                InteractionConfirmation.serverObservedEntity(this::observePlacement), CONFIRM_TIMEOUT_TICKS));
        // 提交入口这一刻不收：船下一刻原样再放，现场记账下一刻随真的提交重新来。
        if (submitted == null) return ActionStatus.running();
        boatItemsBefore = countBoatItems(live);
        return ActionStatus.progressed();
    }

    // 放下去的船：放的位置附近恰好新出现一条普通船就是它；同时冒出两条说不清是哪条，按对不上收场。
    private InteractionConfirmation.Outcome observePlacement(PlayerContext live) {
        List<UUID> fresh = new ArrayList<>();
        for (Boat boat : live.gameLevel().getEntitiesOfClass(Boat.class, new AABB(plan.launchWater()).inflate(0.5))) {
            if (!boatsBefore.contains(boat.getUUID())) fresh.add(boat.getUUID());
        }
        if (fresh.size() != 1) {
            return fresh.size() > 1 ? InteractionConfirmation.Outcome.DIVERGED : InteractionConfirmation.Outcome.PENDING;
        }
        boatId = fresh.getFirst();
        boatPlaced |= countBoatItems(live) < boatItemsBefore;
        return InteractionConfirmation.Outcome.APPLIED;
    }

    // 上船：先认出是哪条船、上面还有没有人；坐上去交给共有的那份"成为乘客"——走近、对准、右键，
    // 以角色真是这条船的乘客为准，连点几次没坐上如实放弃。
    private ActionStatus mount(PlayerContext live) {
        step = Step.MOUNT;
        var player = live.player();
        // 已经坐在这条船上（上一段没下船、或刚才坐上了）：直接开划。
        if (player.getVehicle() instanceof Boat riding && riding.getUUID().equals(boatId)) {
            return startRowing();
        }
        Boat boat = findBoat(live);
        if (boat == null && boatId == null && plan.existingBoat() != null) {
            for (Boat nearby : live.gameLevel().getEntitiesOfClass(Boat.class,
                    new AABB(plan.existingBoat()).inflate(3))) {
                if (nearby.isAlive() && nearby.getPassengers().isEmpty()) {
                    boatId = nearby.getUUID();
                    boat = nearby;
                    break;
                }
            }
        }
        if (boat == null) {
            return failed("要坐的那条船不见了", Problem.Kind.UNREACHABLE, null);
        }
        if (!boat.getPassengers().isEmpty()) {
            return failed("那条船被人坐了，这一段坐不成", Problem.Kind.UNREACHABLE, null);
        }
        if (current == null) {
            current = new BoardsVehicle(services.walks(), services.usesEntities(), boat,
                    TerrainPermit.of(permissions), v -> v.getPassengers().isEmpty(), "那条船");
        }
        return ActionStatus.running();
    }

    // 坐稳开划：从当前位置朝靠岸点划，每刻看前方避障、每个观察窗看离靠岸点近没近。
    private ActionStatus startRowing() {
        step = Step.ROW;
        PlayerContext live = services.context().get();
        bestDistance = -1;
        windowStart = lastTick;
        return ActionStatus.progressed();
    }

    // 划：船没了、人不在船里都如实失败；靠岸点到了就贴岸下船。
    private ActionStatus row(PlayerContext live) {
        var player = live.player();
        Boat boat = findBoat(live);
        if (boat == null) {
            releaseKeys(live);
            return failed("船没了（被打碎或漂走了），人停在 " + player.blockPosition().toShortString(),
                    Problem.Kind.UNREACHABLE, null);
        }
        if (!(player.getVehicle() instanceof Boat riding) || !riding.getUUID().equals(boatId)) {
            releaseKeys(live);
            return failed("半路不在船上了（被人或生物拉下船），船停在 " + boat.blockPosition().toShortString(),
                    Problem.Kind.UNREACHABLE, null);
        }
        // 被要求停下：松开按键如实说停在哪；人还在船里，行程下一轮会由"非它不可"接着送回岸上。
        if (stopRequested) {
            releaseKeys(live);
            return failed("按要求停下：船停在水面 " + boat.blockPosition().toShortString() + "，人还在船上",
                    Problem.Kind.STUCK, null);
        }
        Vec3 boatPos = boat.position();
        Vec3 target = Vec3.atCenterOf(landing());
        double distance = Math.sqrt(boatPos.distanceToSqr(target.x, boatPos.y, target.z));
        if (distance <= ARRIVAL_DISTANCE) {
            releaseKeys(live);
            if (plan.stayAfloat()) {
                // 本段只是划到已加载水面的前缘航点：人留在船上直接交还行程，下一轮接着往前找对岸。
                return ActionStatus.done();
            }
            step = Step.DISMOUNT;
            return ActionStatus.progressed();
        }
        float error = BoatSteering.yawError(boat.getYRot(), boatPos, target);
        // 靠岸点近在眼前（冲滩距离以内）时岸不算障碍：最后几格是故意往岸上蹭的，蹭上去才够得着下船。
        boolean blocked = BoatSteering.obstacleAhead(reader(), boatPos, boat.getYRot(), distance);
        // 观察窗结算：这一窗离靠岸点没比记过的最好成绩真近四分之三格算没前进，
        // 倒退再划回来的来回蹭动攒不出新纪录，连着几个窗没前进就换靠岸点。
        if (live.gameTick() - windowStart >= BoatSteering.WINDOW_TICKS) {
            if (BoatSteering.approachingLanding(distance, bestDistance)) {
                bestDistance = distance;
                stalledWindows = 0;
            } else {
                stalledWindows++;
            }
            windowStart = live.gameTick();
        }
        BoatSteering.Decision decision = BoatSteering.decide(error, blocked,
                new BoatSteering.Pace(stalledWindows, reverseTicksLeft));
        if (decision.switchLanding()) {
            if (landingIndex >= plan.landings().size() - 1) {
                releaseKeys(live);
                return failed("连着 " + BoatSteering.MAX_STALLED_WINDOWS + " 个观察窗没前进，靠岸点都换过了，停在水面 "
                        + boat.blockPosition().toShortString(), Problem.Kind.UNREACHABLE, null);
            }
            landingIndex++;
            stalledWindows = 0;
            reverseTicksLeft = 0;
            bestDistance = -1;
            windowStart = live.gameTick();
            return ActionStatus.progressed();
        }
        if (blocked && reverseTicksLeft == 0) reverseTicksLeft = BoatSteering.REVERSE_TICKS;
        if (reverseTicksLeft > 0) reverseTicksLeft--;
        look(live, target, false);
        live.input().applyMovement(new PlayerInput.Movement(decision.forward(), decision.strafe(),
                false, false, false), live.gameTick());
        return ActionStatus.running();
    }

    // 下船：交给共有的那份"下车"——贴岸按住潜行，真的不坐在船上了再看脚下站不站得住；船留在水里不收。
    private ActionStatus dismount(PlayerContext live) {
        var player = live.player();
        if (player.isPassenger()) {
            if (current == null) {
                current = new GetsOffVehicle(services.sneaks());
            }
            return ActionStatus.running();
        }
        if (!player.onGround()) return ActionStatus.running();
        // 脚下站得住：那一柱地表是实地（不是水、不是悬空）。
        if (WaterCrossing.standFeet(reader(), player.blockPosition().getX(), player.blockPosition().getZ(),
                player.blockPosition().getY()).isEmpty()) {
            return failed("下了船但脚下没有支撑，站在 " + player.blockPosition().toShortString(),
                    Problem.Kind.UNREACHABLE, null);
        }
        // 船留在岸边不收：位置记下来，下次从这一侧回去先用它。
        Boat boat = findBoat(live);
        leftTheBoatAt = boat != null ? boat.blockPosition() : player.blockPosition();
        changes.add(Change.of(Change.Kind.OTHER, "船留在 " + leftTheBoatAt.toShortString() + "，没有收回来", 1));
        services.memory().remember(BoatCrossing.LEFT_BOAT_PLACE, new WorldPosition(leftTheBoatAt.getX(),
                leftTheBoatAt.getY(), leftTheBoatAt.getZ(), services.world().currentDimension()));
        step = Step.SETTLE;
        still = 0;
        lastFeet = player.blockPosition();
        return ActionStatus.progressed();
    }

    // 上岸站稳：脚下半秒没动这段就算完成，交还行程从岸上接着走。
    private ActionStatus settleDown(PlayerContext live) {
        BlockPos feet = live.player().blockPosition();
        still = feet.equals(lastFeet) ? still + 1 : 0;
        lastFeet = feet;
        return still >= STILL_TICKS ? ActionStatus.done() : ActionStatus.running();
    }

    // 等放船的确认：确认过了接着去坐船，没确认如实失败，不放第二条、不右键别的东西。回了非空表示这段有了结论。
    private ActionStatus settlePending(PlayerContext live) {
        PendingInteraction settled = boatPlacement.poll(live);
        if (settled == null) return null;
        Problem problem = settled.status() == PendingInteraction.Status.CONFIRMED_APPLIED ? null
                : Problem.of(Problem.Kind.UNREACHABLE, settled.detail());
        if (problem != null) {
            return failed("放船没得到服务器确认：" + problem.message(), problem.kind(), null);
        }
        if (boatId == null) {
            return failed("放了船但没认出哪条是新放的，不冒认", Problem.Kind.UNREACHABLE, null);
        }
        if (boatPlaced) {
            changes.add(Change.of(Change.Kind.ITEM_CONSUMED,
                    plan.boatItem() + "（放到水里 " + plan.launchWater().toShortString() + " 附近）", 1));
        }
        step = Step.MOUNT;
        return null;
    }

    private Boat findBoat(PlayerContext live) {
        if (boatId == null) return null;
        for (Boat boat : live.gameLevel().getEntitiesOfClass(Boat.class,
                live.player().getBoundingBox().inflate(32))) {
            if (boatId.equals(boat.getUUID())) return boat;
        }
        return null;
    }

    /** 身上的船物品一共几件：与报价用同一份身上清单，两条路径认的是同一批东西。 */
    private int countBoatItems(PlayerContext ignored) {
        int count = 0;
        for (BackpackStack stack : services.world().carriedStacks()) {
            if (BoatCrossing.isBoatItem(stack.itemId())) count += stack.count();
        }
        return count;
    }

    /**
     * 船不在主手时拦不拦路（纯判断）：换手动作给空有两种含义——船物品已在主手（身上还有它，照常去放），
     * 与这一刻身上已经没有报价认下的船物品（报价与开跑之间、或走到岸边的路上背包变了）。后者如实拦下，
     * 把现场说明白：船物品不在身上、手上拿的是什么、岸边也没有停着的空船；不对着别的东西空等确认。
     */
    static Optional<String> missingBoatReason(String boatItem, boolean stillCarried, String mainHandItemId) {
        if (stillCarried) return Optional.empty();
        return Optional.of("身上已经没有船物品（" + boatItem + "），手上拿着的是 " + mainHandItemId
                + "，岸边也没有停着的空船，放不了船");
    }

    /** 这种物品此刻还在不在身上：与报价的备船办法用同一份身上清单，两条路径认的是同一批东西。 */
    private boolean stillCarried(String itemId) {
        for (BackpackStack stack : services.world().carriedStacks()) {
            if (stack.itemId().equals(itemId)) return true;
        }
        return false;
    }

    /** 主手上此刻拿的物品 id；读不到给 "minecraft:air"。 */
    private String mainHandItemId(PlayerContext live) {
        var stack = live.player().getMainHandItem();
        if (stack == null || stack.isEmpty()) return "minecraft:air";
        return BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
    }

    /** 站到船旁的落脚格：四邻加上船所在那格，走得到哪个算哪个。 */
    private static List<BlockPos> neighborsOf(BlockPos center) {
        return List.of(center.north(), center.south(), center.west(), center.east(), center);
    }

    // 转头看向一点：平滑地转，不打断身体。
    private static void look(PlayerContext live, Vec3 point, boolean urgent) {
        var player = live.player();
        Vec3 delta = point.subtract(player.getEyePosition());
        double flat = Math.hypot(delta.x, delta.z);
        float yaw = flat < .001 ? player.getYRot() : (float) (Math.toDegrees(Math.atan2(delta.z, delta.x)) - 90);
        float pitch = (float) -Math.toDegrees(Math.atan2(delta.y, flat));
        if (urgent) live.input().requestImmediateLook(yaw, pitch, live.gameTick());
        else live.input().requestLook(yaw, pitch, live.gameTick());
    }

    // 松开身体：船上的前进与平移都停，船自己滑行减速。
    private void releaseKeys(PlayerContext live) {
        live.input().applyMovement(PlayerInput.Movement.STOPPED, live.gameTick());
    }

    private ActionStatus failed(String message, Problem.Kind kind, String suggestion) {
        releaseKeysIfPossible();
        return ActionStatus.failed(Problem.of(kind, message, suggestion));
    }

    private void releaseKeysIfPossible() {
        PlayerContext live = services.context().get();
        if (live != null && live.player() != null) releaseKeys(live);
    }

    // 松手收掉手上的动作；走到运行留在 walk 里，停稳了还能从原地接着走，这一段整个结束时才一并收掉。
    private void dropCurrent() {
        if (current != null) current.close();
        current = null;
    }

    @Override public Interruptibility interruptibility() {
        return current == null ? Interruptibility.WORKING : current.interruptibility();
    }

    // 要求先到安全的地方再停：坐上船以后划在半路停不下来，等这一段把人送上岸或如实停下；
    // 还没坐上船时手上那一下转给它，走路跳在半空的先落地站稳，再停在岸上。
    @Override public void requestSafeStop() {
        stopRequested = true;
        if (current != null) current.stopSafely();
    }

    // 让给生存需求：松开按键船停原地，回来接着划；手上的走到先松开，停稳后由运行自己从原地接着走。
    @Override public void pause() {
        releaseKeysIfPossible();
        if (current == walk) current = null;
        else dropCurrent();
    }

    @Override public void close() {
        releaseKeysIfPossible();
        dropCurrent();
        if (walk != null) {
            walk.close();
            walk = null;
        }
        // 放船那一下还等在确认窗里这段就被替换或取消：等待记录写明「到期限或玩家变更时结算」，
        // 玩家变更就是现在。到什么算什么地如实结算并放掉等待占位，新任务的第一次出手不被它挡住。
        PlayerContext live = services.context().get();
        if (live != null) {
            boatPlacement.settleForTaskBoundary(live, "行程段被替换，放船的确认不再等");
        }
    }

    @Override public List<Change> changes() {
        return List.copyOf(changes);
    }

    @Override public String summary() {
        StringBuilder text = new StringBuilder("划船：");
        if (leftTheBoatAt != null) {
            text.append("上了岸，船留在 ").append(leftTheBoatAt.toShortString());
        } else {
            text.append("还没划到岸");
            PlayerContext live = services.context().get();
            if (live != null && live.player() != null) {
                text.append("，人在 ").append(live.player().blockPosition().toShortString());
            }
        }
        return text.toString();
    }

    @Override public String describe() {
        return switch (step) {
            case PREP -> "备船（换主手或去找停着的船）";
            case WALK -> "走到岸边" + (plan.existingBoat() != null ? "停着的船旁" : "能放船的站位");
            case PLACE -> "对着水面放船";
            case MOUNT -> "坐上船";
            case ROW -> "朝靠岸点划（当前靠岸点 " + landing().toShortString() + "）";
            case DISMOUNT -> "贴岸下船";
            case SETTLE -> "上岸站稳";
        };
    }
}
