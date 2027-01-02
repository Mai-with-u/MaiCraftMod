// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.create;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

import net.minecraft.world.level.Level;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Player;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

import org.maiwithu.maicraft.behavior.approach.ApproachTarget;
import org.maiwithu.maicraft.behavior.interaction.AimCheck;
import org.maiwithu.maicraft.behavior.interaction.FirstPersonScene;
import org.maiwithu.maicraft.behavior.spi.PlayerServices;
import org.maiwithu.maicraft.behavior.travel.spi.TravelSegment;
import org.maiwithu.maicraft.game.interaction.InteractionConfirmation;
import org.maiwithu.maicraft.game.interaction.PendingInteraction;
import org.maiwithu.maicraft.game.interaction.UseKeyPress;
import org.maiwithu.maicraft.game.player.FallDamage;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.Interruptibility;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 挂锁链滑行的一段：走到能望见锁链的站位 → 对准挂点真按一下使用键挂上去 → 沿线跟着滑
 * （岔路口朝选定连接的方向，由 Create 按视线切出去；走过的线不回头）→ 到尽头挑矮的下索台
 * → 按住潜行脱手 → 落地站稳，落差与摔落伤害照实交账。
 *
 * <p>报价按远近排好的挂点候选整份带进来：走到某一档的站位被寻路判走不到（站位几何合格不等于
 * 走得过去）时回退到下一个还没试过的挂点重走，全都走不到才如实收场，收场话术带上试过的档数。
 *
 * <p>岔口的传动轮身上挂着几条链段，准星射线常被挂点环旁的链段抢先命中：Create 选中的属于这条
 * 网络（环或段都收）就按下去，挂上哪一点不挑，骑乘以实际挂乘的位置接着走线。
 *
 * <p>挂上没挂上以 Create 客户端的挂乘状态为准，按了键状态没变就是没挂上，照实结束不连点。
 * 骑乘中扳手不离手（不动背包、不换手）、不潜行、不自己挪步；手里没了扳手或离锁链太远被自动脱手
 * 时先落地站稳再如实交代。骑乘段不就地处理打断：一律先潜行下索、落地站稳，再交身体处理。
 */
final class ChainRide implements TravelSegment {

    /** 这一段的几步。 */
    enum Step { WALK, HANG, RIDE, LOWER, DROP, FALL, SETTLE }

    /** 对准锁链等 Create 选中、等眼前关界面的耐心（刻）。 */
    static final int AIM_PATIENCE_TICKS = 40;
    /** 等选中期间隔多久续期一次 Create 的选中缓存（刻）：续期当刻就生效，间隔只省重算。 */
    static final int CACHE_REFRESH_INTERVAL_TICKS = 10;
    /** 按完使用键等挂乘状态回话的期限（刻）：挂上是当刻的事，半秒没挂上就是没挂上。 */
    static final int CONFIRM_TIMEOUT_TICKS = 10;
    /** 按住潜行等 Create 脱手的期限（刻）。 */
    static final int LET_GO_TICKS = 40;
    /** 挂着多久一格没挪算线停了（刻）：环上转、段上走都会挪，不动就是转速没了。 */
    static final int STALL_TICKS = 100;
    /** 脱手后等落地的期限（刻）。 */
    static final int LANDING_LIMIT_TICKS = 200;
    /** 落地站稳要连着站这么多刻。 */
    static final int SETTLE_TICKS = 3;
    /** 下索挑低的落差估算最多往下查多少格。 */
    private static final int DAMAGE_ESTIMATE_DROP = 64;
    /** 挑矮的那台最多挑几次（岔路切错线就骑到头重新挑），超了就地不挑。 */
    private static final int MAX_LOWER_ATTEMPTS = 3;

    private final CreateCompat compat;
    private final PlayerServices services;
    private final Permissions permissions;
    /** 眼前有没有挡着的界面：原版和模组只在世界画面处理使用键，判断独立传入，离线测试好作答。 */
    private final Predicate<PlayerContext> worldInFront;
    /** 这条滑索网络的台位集合（报价时沿线读出的）：准星选中的锁链属于这张网才按下去挂。 */
    private final Set<BlockPos> networkNodes;
    /** 挂点候选，按报价时的远近排：走到站位的路走不到时按这份次序往后回退。 */
    private final List<ChainHangSpots.HangPoint> hangs;
    private final BlockPos destination;
    private final UseKeyPress keys = new UseKeyPress();

    private Step step = Step.WALK;
    /** 正在试第几档挂点：起步是报价挑中的第一档，走不到往后挪，试过的档不回头。 */
    private int hangCursor;
    private ChainHangSpots.HangPoint hang;
    private Action current;
    /** 按了使用键还在等回话的那一下。 */
    private PendingInteraction pending;
    private boolean stopRequested;
    /** 走过的连接（这台，那条），整段不回头。 */
    private final Set<ChainRoutes.Hop> traversed = new HashSet<>();
    /** 尽头挑低要挪去的那台（绝对位）与朝它走的那条连接（相对位），挑了几次。 */
    private BlockPos lowerTarget;
    private BlockPos lowerLink;
    private int lowerAttempts;
    /** 挂着不动看了多久：一格没挪的起始时刻与上次的脚位。 */
    private long lastMoveTick = Long.MIN_VALUE;
    private Vec3 lastPos;
    /** 对准锁链从哪一刻开始等：超了耐心就是站位对不准。 */
    private long aimStart = Long.MIN_VALUE;
    /** 上次续期选中缓存的时刻：进对准就先续一次，之后按间隔续，换挂点重来时清零。 */
    private long cacheRefreshedAt = Long.MIN_VALUE;
    /** 开始下索（或被脱手）那一刻：落地期限按它算。 */
    private long fellAt = Long.MIN_VALUE;
    /** 开始下索那一刻的脚位高度与血量：落地后算落差与摔落伤害的实账。 */
    private double dropStartY;
    private float dropStartHealth;
    private int settled;
    /** 下索之后要如实交代的问题（线停了、被自动脱手）：落地站稳了再按它失败，不冒充下索成功。 */
    private Problem endingProblem;
    /** 下索的实账：落差几格、摔掉多少血，进这段的 summary。 */
    private double dropBlocks;
    private float dropDamage;

    ChainRide(CreateCompat compat, PlayerServices services, Permissions permissions,
            Predicate<PlayerContext> worldInFront, Set<BlockPos> networkNodes,
            List<ChainHangSpots.HangPoint> hangs, BlockPos destination) {
        this.compat = Objects.requireNonNull(compat, "compat");
        this.services = Objects.requireNonNull(services, "services");
        this.permissions = Objects.requireNonNull(permissions, "permissions");
        this.worldInFront = Objects.requireNonNull(worldInFront, "worldInFront");
        this.networkNodes = Set.copyOf(Objects.requireNonNull(networkNodes, "networkNodes"));
        this.hangs = List.copyOf(Objects.requireNonNull(hangs, "hangs"));
        if (this.hangs.isEmpty()) throw new IllegalArgumentException("挂点候选不能为空");
        this.hang = this.hangs.get(0);
        this.destination = Objects.requireNonNull(destination, "destination");
    }

    @Override public ActionStatus tick(TickContext tick) {
        PlayerContext context = services.context().get();
        Level level = context == null ? null : context.gameLevel();
        Player player = context == null ? null : context.player();
        if (level == null || player == null || context.input() == null) {
            return fail(context, Problem.of(Problem.Kind.INTERNAL_ERROR, "角色不在，挂不了锁链"));
        }
        long now = level.getGameTime();
        if (current != null) {
            ActionStatus status = current.tick(tick);
            if (status instanceof ActionStatus.Running) return status;
            current.close();
            current = null;
            if (status instanceof ActionStatus.Failed failed) {
                // 走位失败按走近运行报的问题分类：走不到（线下没有能走的路线）就回退下一档挂点，
                // 别的（寻路程序出错等不是走不到）照原样上交；收尾中的失败不回退，照旧如实收场。
                if (step == Step.WALK && !stopRequested
                        && failed.problem().kind() == Problem.Kind.UNREACHABLE) {
                    double reach = player.getAttributeValue(Attributes.BLOCK_INTERACTION_RANGE) + 1;
                    return walkFailed(context, level, player, reach, failed.problem());
                }
                return fail(context, failed.problem());
            }
            return afterStep(context);
        }
        if (pending != null) return awaitPress(context);
        return switch (step) {
            case WALK -> walkToSpot(context, level, player);
            case HANG -> aimAndPress(context, player, now);
            case RIDE -> ride(context, level, player, now);
            case LOWER -> lower(context, level, player, now);
            case DROP -> letGo(context, player, now);
            case FALL -> fall(context, player, now);
            case SETTLE -> settle(context, player, now);
        };
    }

    // 走到能望见锁链的站位：交互距离加一以内、中间没有方块挡住视线（Create 的选中就是拿视线做射线）。
    private ActionStatus walkToSpot(PlayerContext context, Level level, Player player) {
        if (stopRequested) return done(context);
        double reach = player.getAttributeValue(Attributes.BLOCK_INTERACTION_RANGE) + 1;
        Optional<BlockPos> spot = ChainHangSpots.standSpot(level, player, hang.aim(), reach);
        if (spot.isEmpty()) {
            return walkFailed(context, level, player, reach, Problem.of(Problem.Kind.UNREACHABLE,
                    "线下找不到够得着、看得见这条锁链的站位（线下是水或墙挡着）"));
        }
        current = services.approach().toward(ApproachTarget.ofBlock(spot.get()), permissions);
        return ActionStatus.progressed();
    }

    // 这一档挂点走不到（报价后站位没了，或走近了走路层说没有能走的路线）：按报价时的远近次序
    // 回退到下一个还没试过的挂点重新挑站位；全都试过才如实收场，试过的档数带上（只有一档可试时
    // 话术与不回退时一致）。报的问题以走近动作给的原因为准，这里不自己数刻。
    private ActionStatus walkFailed(PlayerContext context, Level level, Player player, double reach,
            Problem problem) {
        while (hangCursor + 1 < hangs.size()) {
            hang = hangs.get(++hangCursor);
            Optional<BlockPos> spot = ChainHangSpots.standSpot(level, player, hang.aim(), reach);
            // 这档报价后线下站不了了：换下一档，游标记账，试过的档不重复。
            if (spot.isEmpty()) continue;
            current = services.approach().toward(ApproachTarget.ofBlock(spot.get()), permissions);
            return ActionStatus.progressed();
        }
        int tried = hangCursor + 1;
        if (tried == 1) return fail(context, problem);
        return fail(context, Problem.of(Problem.Kind.UNREACHABLE,
                "线下找不到走得到的站位（试过 " + tried + " 处）：" + problem.headline()));
    }

    // 对准挂点按一下使用键：先站着不潜行、转头看向瞄准点，Create 客户端选中这段锁链了才按。
    private ActionStatus aimAndPress(PlayerContext context, Player player, long now) {
        if (stopRequested) return done(context);
        context.input().halt(player);
        context.input().lookAt(player, hang.aim());
        FirstPersonScene scene = FirstPersonScene.of(context);
        if (!AimCheck.settled(scene.viewVector(), scene.eyePosition(), hang.aim())) return ActionStatus.running();
        if (!worldInFront.test(context)) return ActionStatus.running();
        // Create 逐刻选中的这段就是我们要挂的这段，才按；选不中先等——等待期里对这条网络的各台
        // 主动续期 Create 的选中缓存（Create 自己的缓存刷新会被懒惰刻类优化压掉，选不中常是缓存
        // 过期不是站位不好），续期后同刻或次刻应能选到；耐心尽头还没选中才按站位看不见或够不着收场。
        if (!selectedMatches()) {
            if (aimStart == Long.MIN_VALUE) aimStart = now;
            if (now - aimStart >= AIM_PATIENCE_TICKS) {
                return fail(context, Problem.of(Problem.Kind.UNREACHABLE,
                        "准星对不准这条锁链（站位看不见或够不着），没挂"));
            }
            if (cacheRefreshedAt != Long.MIN_VALUE && now - cacheRefreshedAt < CACHE_REFRESH_INTERVAL_TICKS) {
                return ActionStatus.running();
            }
            cacheRefreshedAt = now;
            compat.refreshSelectionCache(List.copyOf(networkNodes));
            if (!selectedMatches()) return ActionStatus.running();
        }
        PendingInteraction submitted = context.interactionSender().submitControlProtocol(
                context, "对着锁链按一下使用键", () -> keys.press(context), hungConfirmation(),
                CONFIRM_TIMEOUT_TICKS);
        // 本刻交互机会刚被占：下一刻再按，不算按过。
        if (submitted == null) return ActionStatus.running();
        pending = submitted;
        return ActionStatus.progressed();
    }

    // 等挂索的回话：挂乘状态变了就是挂上了；到期没挂上按没生效收场，照实结束这一段，不连点。
    private ActionStatus awaitPress(PlayerContext context) {
        if (!pending.terminal()) pending = context.interactionSender().poll(context, pending);
        return switch (pending.status()) {
            case PENDING -> ActionStatus.running();
            case CONFIRMED_APPLIED -> {
                pending = null;
                yield go(Step.RIDE);
            }
            case CONFIRMED_NOT_APPLIED -> {
                pending = null;
                yield fail(context, Problem.of(Problem.Kind.REFUSED_BY_GAME,
                        "按了一下使用键，没挂上（没对准或被别的处理截走了），照实结束，不连点"));
            }
            default -> {
                pending = null;
                yield fail(context, Problem.of(Problem.Kind.STUCK, "按了使用键，没能确认挂没挂上"));
            }
        };
    }

    // 骑着：线带着人走，本层不自己挪步；在环上朝选定连接的方向（Create 按视线切出去），在段上保持朝向。
    private ActionStatus ride(PlayerContext context, Level level, Player player, long now) {
        context.input().halt(player);
        Optional<CreateChainRiding.Hang> riding = compat.chainRiding();
        if (riding.isEmpty()) return detached(context, player, now);
        if (stalled(player, now)) return stoppedLine(context, player);
        // 打断一律先下索：段上、环上都就地潜行脱手。
        if (stopRequested) return go(Step.DROP);
        if (riding.get().connection() != null) {
            // 走过一段记一段（这台，那条），整段不回头，防在环与段之间绕圈。
            traversed.add(new ChainRoutes.Hop(riding.get().conveyor(), riding.get().connection()));
            return ActionStatus.running();
        }
        // 到了一台：挑那头更接近目的地的没走过的连接，朝向它，环转到切出角就切出去。
        Set<BlockPos> links = compat.chainConnections(level, riding.get().conveyor()).orElse(Set.of());
        Optional<BlockPos> next = ChainRoutes.nextBranch(riding.get().conveyor(), links, destination, traversed);
        if (next.isEmpty()) return go(Step.LOWER);
        face(context, player, next.get());
        return ActionStatus.running();
    }

    // 尽头挑低：下索台自己与隔壁几台按估算摔落伤害挑不扣血的；要挪到隔壁台就朝它，到了就下；没有更矮的就地下索。
    private ActionStatus lower(PlayerContext context, Level level, Player player, long now) {
        context.input().halt(player);
        Optional<CreateChainRiding.Hang> riding = compat.chainRiding();
        if (riding.isEmpty()) return detached(context, player, now);
        if (stalled(player, now)) return stoppedLine(context, player);
        // 打断一律先下索：段上、环上都就地潜行脱手。
        if (stopRequested) return go(Step.DROP);
        if (lowerTarget == null) {
            BlockPos here = riding.get().conveyor();
            BlockPos picked = pickLower(level, player, here);
            if (picked.equals(here)) return go(Step.DROP);
            lowerTarget = picked.immutable();
            lowerLink = lowerTarget.subtract(here);
            lowerAttempts++;
            face(context, player, lowerLink);
            return ActionStatus.progressed();
        }
        // 挪去矮的那台：切出去了记走过；到了那台的环上就地下索。没到（岔路切错了线）就骑到头再重新挑，
        // 挑三次还没挪成不挑了，就地下索把落差照实报出来。
        if (riding.get().connection() != null) {
            traversed.add(new ChainRoutes.Hop(riding.get().conveyor(), riding.get().connection()));
            return ActionStatus.running();
        }
        if (riding.get().conveyor().equals(lowerTarget) || lowerAttempts >= MAX_LOWER_ATTEMPTS) {
            return go(Step.DROP);
        }
        lowerTarget = null;
        return ActionStatus.running();
    }

    // 按住潜行脱手：记下脱手那一刻的脚位与血量，落地后算落差与摔落伤害的实账。
    private ActionStatus letGo(PlayerContext context, Player player, long now) {
        context.input().halt(player);
        dropStartY = player.getY();
        dropStartHealth = player.getHealth();
        fellAt = now;
        current = services.sneak().sneaking(new LettingGo());
        return ActionStatus.progressed();
    }

    // 被自动脱手后正在往下掉：等落地站稳，再按脱手的原因如实失败。
    private ActionStatus fall(PlayerContext context, Player player, long now) {
        context.input().halt(player);
        settled = player.onGround() ? settled + 1 : 0;
        if (settled < SETTLE_TICKS) {
            if (now - fellAt > LANDING_LIMIT_TICKS) {
                return fail(context, Problem.of(Problem.Kind.STUCK, endingProblem.message() + "，掉下去一直没落地"));
            }
            return ActionStatus.running();
        }
        return fail(context, endingProblem);
    }

    // 落地站稳：踩着地面连站 3 刻才算下索落地；落差与摔落伤害此刻算实账，有什么要交代的照实交代。
    private ActionStatus settle(PlayerContext context, Player player, long now) {
        settled = player.onGround() ? settled + 1 : 0;
        if (settled < SETTLE_TICKS) {
            if (now - fellAt > LANDING_LIMIT_TICKS) {
                return fail(context, Problem.of(Problem.Kind.STUCK, "下索后一直没落地（可能掉进了深渊）"));
            }
            return ActionStatus.running();
        }
        dropBlocks = Math.max(0, dropStartY - player.getY());
        dropDamage = Math.max(0, dropStartHealth - player.getHealth());
        if (endingProblem != null) return fail(context, endingProblem);
        return done(context);
    }

    // 一步做完的下文：走到位去挂索，按住潜行脱了手去落地站稳。
    private ActionStatus afterStep(PlayerContext context) {
        return switch (step) {
            case WALK -> stopRequested ? done(context) : go(Step.HANG);
            case DROP -> go(Step.SETTLE);
            default -> ActionStatus.running();
        };
    }

    // 被自动脱手：手里没了扳手、离锁链超了距离或连线被拆，人正在往下掉，先落地站稳再如实交代。
    private ActionStatus detached(PlayerContext context, Player player, long now) {
        endingProblem = Problem.of(Problem.Kind.STUCK, detachReason(player));
        fellAt = now;
        return go(Step.FALL);
    }

    // 挂着不动多久一格没挪（线停了）：就地下索，落地后按没在转如实交代，不白挂。
    private ActionStatus stoppedLine(PlayerContext context, Player player) {
        endingProblem = Problem.of(Problem.Kind.STUCK, "挂在锁链上 " + STALL_TICKS / 20
                + " 秒没动（线没在转），在 " + player.blockPosition().toShortString() + " 下索");
        return go(Step.DROP);
    }

    // 尽头挑低的判断：候选台各按落差估算摔落伤害（安全落地距离这些照实读，出行与寻路同一份 FallDamage），
    // 挑不扣血的那台；候选没有下索台自己时就地不挑，回给调用方的就是它自己。
    private BlockPos pickLower(Level level, Player player, BlockPos here) {
        Set<BlockPos> links = compat.chainConnections(level, here).orElse(Set.of());
        if (links.isEmpty()) return here.immutable();
        FallDamage estimate = FallDamage.capture(player);
        Map<BlockPos, Double> damages = new LinkedHashMap<>();
        damages.put(here.immutable(), estimatedFallDamage(estimate, level, here, player.getY()));
        for (BlockPos link : links) {
            BlockPos other = here.offset(link);
            damages.put(other.immutable(), estimatedFallDamage(estimate, level, other,
                    ChainHangSpots.estimatedFeetY(other)));
        }
        return ChainLandings.pick(destination, damages);
    }

    // 一个候选台的估算摔落伤害：挂点高度到塔底四周落点的落差；四周查不到落点就没有落差可估，
    // 伤害给 0，不影响挑台。
    private double estimatedFallDamage(FallDamage estimate, Level level, BlockPos conveyor, double feetY) {
        Optional<BlockPos> ground = ChainLandings.landingAround(level, conveyor, DAMAGE_ESTIMATE_DROP);
        if (ground.isEmpty()) return 0;
        double drop = Math.max(0, feetY - ground.get().getY());
        return estimate.damage(drop, FallDamage.Landing.ORDINARY, false);
    }

    // 挂着动没动：脚位挪了一点就算动；一格没挪超过期限判线停了。
    private boolean stalled(Player player, long now) {
        Vec3 pos = player.position();
        if (lastPos == null || pos.distanceToSqr(lastPos) > 0.001) {
            lastMoveTick = now;
            lastPos = pos;
        }
        if (lastMoveTick == Long.MIN_VALUE) lastMoveTick = now;
        return now - lastMoveTick >= STALL_TICKS;
    }

    // 转头朝一条连接的方向：Create 按视线选岔路，朝向哪条就切出去哪条。
    private void face(PlayerContext context, Player player, BlockPos link) {
        Vec3 direction = Vec3.atLowerCornerOf(link);
        if (direction.lengthSqr() < 1.0e-8) return;
        context.input().lookAt(player, player.getEyePosition().add(direction.normalize().scale(3)));
    }

    // Create 逐刻选中的锁链属于这条网络（环、段都收）才按：岔口的传动轮身上挂着几条链段，
    // 准星射线常被挂点环旁的链段抢先命中，选中的段属于这条线就按下去，挂上后沿哪条走由骑乘贪心接手；
    // 选不中（站位看不见或够不着）或选中的属于别的网络，等到耐心尽头照实收场。
    private boolean selectedMatches() {
        return compat.chainSelected()
                .map(selected -> networkNodes.contains(selected.conveyor()))
                .orElse(false);
    }

    // 挂上了没有：Create 的挂乘状态报出来了才算，挂上哪一点不挑（挂上段会立刻沿线走）；
    // 挂乘状态只在挂索那一刻出现，这一步之前角色站在地上。到期还没报出来按没生效收场。
    private InteractionConfirmation hungConfirmation() {
        return InteractionConfirmation.expiresAsNotApplied(
                context -> ridingMatches() ? InteractionConfirmation.Outcome.APPLIED
                        : InteractionConfirmation.Outcome.PENDING);
    }

    // 挂乘状态报出来了没有；包内可见，离线测试直接核对岔口放宽后的判断。
    boolean ridingMatches() {
        return compat.chainRiding().isPresent();
    }

    // 脱手的原因照实说：手里没了能挂锁链的物品是自己的事，别的就是 Create 自动脱手（离锁链超了距离、连线没了）。
    private String detachReason(Player player) {
        return compat.holdingChainRideable(player)
                ? "挂在锁链上被自动脱手（离锁链超过了自动脱手距离，或连线被拆）"
                : "手里没了能挂锁链的物品，被自动脱手";
    }

    private ActionStatus go(Step next) {
        step = next;
        if (next == Step.HANG) {
            aimStart = Long.MIN_VALUE;
            cacheRefreshedAt = Long.MIN_VALUE;
        }
        if (next == Step.FALL || next == Step.DROP) settled = 0;
        return ActionStatus.progressed();
    }

    private ActionStatus done(PlayerContext context) {
        release(context);
        return ActionStatus.done();
    }

    private ActionStatus fail(PlayerContext context, Problem problem) {
        release(context);
        return ActionStatus.failed(problem);
    }

    // 这一段结束：松开按键，不再按着潜行，没等到回话的那一下按说不清交还。
    private void release(PlayerContext context) {
        if (current != null) {
            current.close();
            current = null;
        }
        if (pending != null && context != null && context.interactionSender() != null) {
            context.interactionSender().retireOneShotForTaskBoundary(context, pending, "挂索结束前没能等到游戏回话");
            pending = null;
        }
        if (context != null && context.input() != null && context.player() != null) {
            context.input().halt(context.player());
        }
    }

    @Override public void requestSafeStop() {
        // 挂在天上停不得：先下索站稳。还没挂上就当场停，挂上了下一刻潜行脱手。
        stopRequested = true;
    }

    @Override public void pause() {
        if (current != null) current.pause();
        PlayerContext context = services.context().get();
        if (context != null && context.input() != null && context.player() != null) {
            context.input().halt(context.player());
        }
    }

    @Override public void close() {
        release(services.context().get());
    }

    @Override public Interruptibility interruptibility() {
        // 挂在天上、按了键等回话、下索落地途中都停不得：一律先下索站稳（requestSafeStop 触发）。
        if (step == Step.WALK || (step == Step.HANG && pending == null)) {
            return current == null ? Interruptibility.BETWEEN_ACTIONS : current.interruptibility();
        }
        return Interruptibility.UNSAFE_TO_STOP;
    }

    @Override public String summary() {
        StringBuilder text = new StringBuilder("挂锁链滑行");
        if (dropBlocks > 0) text.append("，下索落差 ").append(Math.round(dropBlocks)).append(" 格");
        if (dropDamage > 0) text.append("，摔掉 ").append(Math.round(dropDamage)).append(" 血");
        return text.toString();
    }

    @Override public String describe() {
        String doing = switch (step) {
            case WALK -> "走到能挂索的站位";
            case HANG -> pending != null ? "等挂索的回话" : "对准锁链";
            case RIDE -> "挂在锁链上滑行";
            case LOWER -> lowerTarget == null ? "挑下索台" : "挪到矮的那台下索";
            case DROP -> "按住潜行下索";
            case FALL -> "脱手下坠";
            case SETTLE -> "落地站稳";
        };
        return "挂锁链滑行去 " + destination.toShortString() + "：" + doing
                + (current == null ? "" : "，" + current.describe());
    }

    /** 按住潜行等 Create 脱手的那一下：挂乘状态空了就是下来了。 */
    private final class LettingGo implements Action {

        private int held;

        @Override public ActionStatus tick(TickContext context) {
            if (compat.chainRiding().isEmpty()) return ActionStatus.done();
            if (++held >= LET_GO_TICKS) {
                return ActionStatus.failed(Problem.of(Problem.Kind.STUCK, "按住潜行脱不了手（游戏没让下索）"));
            }
            return ActionStatus.running();
        }

        @Override public String describe() {
            return "按住潜行下索";
        }
    }
}
