// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.interaction;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Predicate;

import net.minecraft.core.BlockPos;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import org.maiwithu.maicraft.game.interaction.FirstPersonInteractionTargeting;
import org.maiwithu.maicraft.game.interaction.InteractionConfirmation;
import org.maiwithu.maicraft.game.interaction.PendingInteraction;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.player.PlayerInput;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.Interruptibility;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 瞄准 → 交互 → 确认的完整动作，像真人一样"看准、点下去、看有没有反应"：
 * 先从现在的位置找出目标看得见的部位（哪一面看得见是游戏接口层的同一条事实），转过去并等真实镜头
 * 转到位（发出转头不算转到位），再用准星射线核对命中的确实是目标（命中了别的就重新瞄一次，
 * 还不行就是站位问题）；提交前冻结现场（目标格状态、射线命中者），经角色的交互提交入口交出本刻的
 * 一次交互，然后逐刻确认：连续几刻稳定才算数，客户端预测的回滚排除在外。
 * 结论分生效、没生效、出乎预料、没能确认四种；任务结束收尾时，没等到确认的提交按不确定交还，
 * 任何退出路径都不会漏。除了右键手势，这个动作也能替模组发一次它自己的包（模组把
 * "对着生物按某个键"做成客户端拦按键、自己发包时用）：转向并核对准星真的落在它身上、
 * 现场门槛放行（眼前没开别的界面）才经交互提交入口发那一下，之后照同一套确认收尾。
 * 站位与靠近不归这里管：需要换位时用"到不了"的问题表达，
 * 由调用方换站位后重新做这个动作。
 */
public final class AimAndInteract implements Action {

    /** 这一下怎么点：右键目标本身（方块、实体），或者朝目标格使用手里的物品（水桶倒水这类沿物品自己射线作用的）。 */
    public enum Gesture {
        /** 右键方块或实体：开门、放方块、剪毛、骑乘。 */
        USE,
        /** 朝一格使用手里的物品：物品按自己的射线规则作用到那一格，例如把水倒进脚下那格。 */
        USE_HELD_ITEM
    }

    /** 等游戏确认的期限；超过就按没能确认收尾，不无限等。 */
    private static final int CONFIRM_TIMEOUT_TICKS = 20;
    /** 连着点时每一下等确认的期限：抓传送带上跑着的东西，没点中马上点下一下。 */
    public static final int QUICK_CONFIRM_TICKS = 4;
    /** 小角度转向的最短平滑预算（刻）。 */
    public static final int TURN_MIN_TICKS = PlayerInput.TURN_MIN_TICKS;
    /** 180 度大角度转向的平滑预算上限（刻）：按初始偏角动态放宽，避免转身中途强行瞬移甩头。 */
    public static final int TURN_MAX_TICKS = PlayerInput.TURN_MAX_TICKS;
    /** 走物品真实射线的交互（桶、水上放船）准星点到了别处时，最多重新瞄几次。 */
    private static final int MAX_AIM_ATTEMPTS = 2;
    /** 提交前门槛（眼前没开别的界面）一直不满足时的耐心（刻）；超过就按时机不对收场，不无限等。 */
    static final int SUBMIT_GATE_PATIENCE_TICKS = 40;

    /** 动作内部的进度：转头与核对命中 → 等游戏确认。 */
    private enum Stage { AIMING, CONFIRMING }

    private final InteractionTarget target;
    private final Gesture gesture;
    private final InteractionHand hand;
    private final InteractionConfirmation confirmation;
    private final int confirmTicks;
    private final Function<PlayerContext, FirstPersonScene> scenes;
    /** 替模组发的一次性提交的说明与那一下；都为 null 时按右键手势提交。 */
    private final String protocolOperation;
    private final Runnable protocolSubmission;
    /** 一次性提交的现场门槛（眼前没开别的界面才发）；为 null 时不设门槛。 */
    private final Predicate<PlayerContext> readyToSubmit;
    /** 门槛不满足时最多等几刻。 */
    private final int gatePatience;
    /** 门槛已经等了几刻。 */
    private int gateWaited;
    /** 这一次镜头转向的世界坐标点；重新瞄准时清空，按当时的位置重新找。 */
    private Vec3 aimPoint;
    /** 直发包路径规划好的合法方块命中；准星被前景杂物挡住时直接交它发包。 */
    private BlockHitResult plannedBlockHit;
    private int aimAttempts;
    private int aimTicks;
    private int turnBudget = TURN_MIN_TICKS;
    private Stage stage = Stage.AIMING;
    private PendingInteraction pending;
    /** 提交时冻结的现场：目标格当时的状态与提交的射线命中。 */
    private BlockState targetStateAtSubmission;
    private String submittedHitDescription = "";
    private InteractionResult result;
    private PlayerContext lastContext;

    public AimAndInteract(InteractionTarget target, InteractionConfirmation confirmation,
                          Function<PlayerContext, FirstPersonScene> scenes) {
        this(target, Gesture.USE, InteractionHand.MAIN_HAND, confirmation, scenes);
    }

    /**
     * @param target       要处理的目标；USE_HELD_ITEM 时是物品要作用到的那一格（倒水时是水该落进的那一格）
     * @param gesture      怎么点
     * @param hand         用哪只手
     * @param confirmation 什么时候算生效，由调用方按手势给
     */
    public AimAndInteract(InteractionTarget target, Gesture gesture, InteractionHand hand,
                          InteractionConfirmation confirmation, Function<PlayerContext, FirstPersonScene> scenes) {
        this(target, gesture, hand, confirmation, scenes, CONFIRM_TIMEOUT_TICKS);
    }

    /** @param confirmTicks 等游戏确认的期限（刻） */
    public AimAndInteract(InteractionTarget target, Gesture gesture, InteractionHand hand,
                          InteractionConfirmation confirmation, Function<PlayerContext, FirstPersonScene> scenes,
                          int confirmTicks) {
        this(target, gesture, hand, confirmation, scenes, confirmTicks, null, null, null, 0);
    }

    /**
     * 对准一只生物，替模组发一次它自己的包（模组把"对着生物按某个键"做成客户端拦按键、自己发包时用）：
     * 转头看着它、准星确实落在它身上、门槛放行（眼前没开别的界面）才发那一下；对不准如实失败、不提交，
     * 确认按给的条件逐刻等。站位由调用方先走好。
     *
     * @param operation    在做什么，写进提交记录与失败原因，例如"打开女仆的对话框"
     * @param submission   发那一个包；只在对准后的这一刻调用一次
     * @param readyToSubmit 提交前的现场门槛；不满足时等它放行
     * @param scenes       从当刻角色上下文取第一人称现场；离线测试用替身回答
     */
    static AimAndInteract modProtocol(Entity entity, String operation, Runnable submission,
                                      InteractionConfirmation confirmation, int confirmTicks,
                                      BooleanSupplier readyToSubmit,
                                      Function<PlayerContext, FirstPersonScene> scenes) {
        Objects.requireNonNull(readyToSubmit, "readyToSubmit");
        return modProtocol(entity, operation, submission, confirmation, confirmTicks,
                ignored -> readyToSubmit.getAsBoolean(), scenes);
    }

    /** 同上，按当前角色上下文核对提交前现场门槛，保证客户端与纯服务端双端可用。 */
    static AimAndInteract modProtocol(Entity entity, String operation, Runnable submission,
                                      InteractionConfirmation confirmation, int confirmTicks,
                                      Predicate<PlayerContext> readyToSubmit,
                                      Function<PlayerContext, FirstPersonScene> scenes) {
        return new AimAndInteract(new InteractionTarget.EntityTarget(entity), Gesture.USE,
                InteractionHand.MAIN_HAND, confirmation, scenes, confirmTicks,
                operation, submission, Objects.requireNonNull(readyToSubmit, "readyToSubmit"),
                SUBMIT_GATE_PATIENCE_TICKS);
    }

    private AimAndInteract(InteractionTarget target, Gesture gesture, InteractionHand hand,
                           InteractionConfirmation confirmation, Function<PlayerContext, FirstPersonScene> scenes,
                           int confirmTicks, String protocolOperation, Runnable protocolSubmission,
                           Predicate<PlayerContext> readyToSubmit, int gatePatience) {
        this.confirmTicks = confirmTicks;
        if (gesture == Gesture.USE_HELD_ITEM && !(target instanceof InteractionTarget.BlockTarget)) {
            throw new IllegalArgumentException("朝目标使用手里的物品只能对着一格方块");
        }
        this.gesture = Objects.requireNonNull(gesture, "gesture");
        this.hand = Objects.requireNonNull(hand, "hand");
        this.target = Objects.requireNonNull(target, "target");
        this.confirmation = Objects.requireNonNull(confirmation, "confirmation");
        this.scenes = Objects.requireNonNull(scenes, "scenes");
        this.protocolOperation = protocolOperation;
        this.protocolSubmission = protocolSubmission;
        this.readyToSubmit = readyToSubmit;
        this.gatePatience = gatePatience;
    }

    /** 做完之后的结论与现场；动作还没结束时没有结论。 */
    public InteractionResult result() {
        return result;
    }

    @Override public ActionStatus tick(TickContext context) {
        PlayerContext player = context.player();
        lastContext = player;
        // 提交入口还没接上（或上下文已过期、本刻机会已被占用）时等下一刻，不冒进。
        if (!player.isCurrent() || player.interactionSender() == null || !player.canInteractThisTick()) {
            return ActionStatus.running();
        }
        FirstPersonScene scene = scenes.apply(player);
        return switch (stage) {
            case AIMING -> aimAndSubmit(player, scene);
            case CONFIRMING -> awaitConfirmation(player, scene);
        };
    }

    // 转头演出、按手势核对或直发包提交；每刻只走一步。
    private ActionStatus aimAndSubmit(PlayerContext player, FirstPersonScene scene) {
        if (targetVanished(scene)) {
            return ActionStatus.failed(new Problem(Problem.Kind.TARGET_GONE,
                    target.describe() + "已经不在了，还没出手", null));
        }
        boolean liveRay = !isProtocolSubmission() && requiresLiveRay(scene);
        if (aimPoint == null) {
            aimPoint = liveRay ? planLiveRayAim(scene) : planDirectAim(scene);
            if (aimPoint == null) {
                return ActionStatus.failed(new Problem(Problem.Kind.UNREACHABLE,
                        "从当前位置看不到" + target.describe() + "的任何一面，或者够不着，需要换站位", null));
            }
            // 按起手那一刻视线与目标点的偏角定平滑转向预算：小偏角快出，转身 180 度给足平滑加减速时间。
            turnBudget = PlayerInput.turnBudgetTicks(scene.viewVector(), scene.eyePosition(), aimPoint);
        }
        player.input().halt(player.player());
        player.input().lookAt(player.player(), aimPoint);
        // 镜头未到位时在动态偏角预算内继续平滑转向；满预算后仅做保持渲染插值连续的收尾微角对齐，不在半途瞬移甩头。
        if (!AimCheck.settled(scene.viewVector(), scene.eyePosition(), aimPoint)) {
            if (++aimTicks < turnBudget) {
                return ActionStatus.running();
            }
            player.input().alignLookToward(scene.eyePosition(), aimPoint, player.gameTick());
        }
        if (liveRay) {
            HitResult hit = scene.sightRay();
            boolean onTarget = gesture == Gesture.USE_HELD_ITEM
                    ? scene.heldItemPointsAt(((InteractionTarget.BlockTarget) target).pos(), hand)
                    : hitsTarget(scene, hit);
            // 液体格的命中核对按流体射线，只让实心方块挡视线、不认生物：准星此刻被一只生物占住时，
            // 右键方块没有可发的命中，按到不了收场并点名挡路的是谁；绝不把实体命中硬转成方块命中。
            if (onTarget && gesture != Gesture.USE_HELD_ITEM && target instanceof InteractionTarget.BlockTarget
                    && !(hit instanceof BlockHitResult)) {
                return ActionStatus.failed(Problem.of(Problem.Kind.UNREACHABLE,
                        "准星打中了" + AimCheck.describeHit(hit) + "，没有对准" + target.describe()
                                + "，这一下点不出去",
                        "挪一下视角或换站位，等挡路的实体让开；要对它用东西就先用观察编号点名"));
            }
            return onTarget ? submit(player, scene, hit) : reaimOrGiveUp(hit);
        }
        // 非液体方块与实体的右键走直发包：准星没被挡就用真实准星命中，被草叶、线缆或路过实体挡住就直接交规划好的精确命中。
        HitResult live = scene.sightRay();
        if (target instanceof InteractionTarget.BlockTarget block) {
            BlockHitResult toSend = hitsTarget(scene, live) && live instanceof BlockHitResult blockHit
                    ? FirstPersonInteractionTargeting.clampHitForPacket(blockHit, block.pos())
                    : plannedBlockHit;
            return submit(player, scene, toSend);
        }
        // 替模组发的一次性提交：读的是真实准星，准星必须真的落在它身上才发；点在别处不硬发，等转准或换站位。
        if (isProtocolSubmission()) {
            if (!hitsTarget(scene, live)) return reaimOrGiveUp(live);
            // 门槛没放行（眼前开着别的界面）时等它关上；一直开着就按时机不对收场，不抢在界面前面发包。
            if (!readyToSubmit.test(player)) {
                if (++gateWaited > gatePatience) {
                    return ActionStatus.failed(new Problem(Problem.Kind.WRONG_TIME,
                            "眼前一直开着界面，" + protocolOperation + "没做", null));
                }
                return ActionStatus.running();
            }
            return submitProtocol(player);
        }
        HitResult entityHit = hitsTarget(scene, live) ? live
                : new EntityHitResult(((InteractionTarget.EntityTarget) target).entity(), aimPoint);
        return submit(player, scene, entityHit);
    }

    /** 是不是替模组发一次性提交：这种提交不走右键手势，瞄准与门槛核对按自己的规则走。 */
    private boolean isProtocolSubmission() {
        return protocolSubmission != null;
    }

    // 替模组发那一个包：本刻交互机会刚被占、或上一下还在等确认时提交入口交回 null，下一刻原样再发，不算提交过。
    private ActionStatus submitProtocol(PlayerContext player) {
        PendingInteraction submitted = player.interactionSender().submitControlProtocol(
                player, protocolOperation, protocolSubmission, confirmation, confirmTicks);
        if (submitted == null) return ActionStatus.running();
        pending = submitted;
        stage = Stage.CONFIRMING;
        return ActionStatus.progressed();
    }

    // 桶舀水倒水、朝目标格使用手持物品（水上放船、装水瓶）与点液体格：服务端按玩家真实射线结算，必须守住真实射线核对。
    private boolean requiresLiveRay(FirstPersonScene scene) {
        if (gesture == Gesture.USE_HELD_ITEM) return true;
        ItemStack held = scene.heldItem(hand);
        if (held != null && !held.isEmpty() && FirstPersonInteractionTargeting.usesBucketRay(held.getItem())) {
            return true;
        }
        if (target instanceof InteractionTarget.BlockTarget block) {
            BlockState state = scene.blockAt(block.pos());
            return state != null && state.getBlock() instanceof LiquidBlock;
        }
        return false;
    }

    // 真实射线路径的瞄准点：必须找到无遮挡可见表面，找不到说明这个站位真没法让服务端物品射线穿过。
    private Vec3 planLiveRayAim(FirstPersonScene scene) {
        if (target instanceof InteractionTarget.BlockTarget block) {
            BlockHitResult visible = gesture == Gesture.USE_HELD_ITEM
                    ? scene.visibleItemHit(block.pos(), hand)
                    : block.face() != null ? scene.visibleFaceHit(block.pos(), block.face())
                    : block.part() != null ? scene.visiblePartHit(block.pos(), block.part())
                    : scene.visibleHit(block.pos());
            if (visible == null && block.face() != null) {
                BlockState live = scene.blockAt(block.pos());
                if (live != null && live.canBeReplaced()) visible = scene.visibleHit(block.pos());
            }
            return visible == null ? null : visible.getLocation();
        }
        return scene.visibleEntityPoint(((InteractionTarget.EntityTarget) target).entity());
    }

    // 直发包路径的瞄准点：方块优先可见表面、被挡时构造精确 BlockHitResult；实体核对在服务端放行距离内就取瞄准点。
    private Vec3 planDirectAim(FirstPersonScene scene) {
        if (target instanceof InteractionTarget.BlockTarget block) {
            FirstPersonScene.DirectBlockAim direct = scene.directBlockAim(block.pos(), block.face(), block.part());
            if (direct == null) return null;
            plannedBlockHit = direct.packetHit();
            return direct.lookPoint();
        }
        var entity = ((InteractionTarget.EntityTarget) target).entity();
        return scene.entityWithinDirectReach(entity) ? scene.visibleEntityPoint(entity) : null;
    }

    // 走真实射线路径时转到位却点到了别的：重新找瞄准点再试；次数用完就是站位问题。
    private ActionStatus reaimOrGiveUp(HitResult hit) {
        if (++aimAttempts < MAX_AIM_ATTEMPTS) {
            aimPoint = null;
            plannedBlockHit = null;
            aimTicks = 0;
            turnBudget = TURN_MIN_TICKS;
            return ActionStatus.running();
        }
        return ActionStatus.failed(new Problem(Problem.Kind.UNREACHABLE,
                "从当前位置看" + target.describe() + "被挡住：射线命中了" + AimCheck.describeHit(hit)
                        + "，需要换站位", null));
    }

    // 冻结提交现场（目标格状态、射线命中者）再交出本刻的交互；之后进入逐刻确认。
    private ActionStatus submit(PlayerContext player, FirstPersonScene scene, HitResult hit) {
        submittedHitDescription = AimCheck.describeHit(hit);
        PendingInteraction submitted;
        if (gesture == Gesture.USE_HELD_ITEM) {
            // 物品按自己的射线作用：发的是"使用手里的物品"，不是右键准星指着的方块。
            targetStateAtSubmission = scene.blockAt(((InteractionTarget.BlockTarget) target).pos());
            submitted = player.interactionSender().useItem(player, hand, confirmation, confirmTicks);
        } else if (target instanceof InteractionTarget.BlockTarget block) {
            targetStateAtSubmission = scene.blockAt(block.pos());
            submitted = player.interactionSender().useBlock(
                    player, hand, (BlockHitResult) hit, confirmation, confirmTicks);
        } else {
            // 实体目标走右键实体的原生入口：剪毛、挤奶、骑乘、交易都是这一下。
            submitted = player.interactionSender().interact(
                    player, ((InteractionTarget.EntityTarget) target).entity(), hand,
                    confirmation, confirmTicks);
        }
        // 提交入口这一刻不收（上一次动作还没结清）：下一刻原样再点，现场冻结随下一次提交重来。
        if (submitted == null) {
            targetStateAtSubmission = null;
            return ActionStatus.running();
        }
        pending = submitted;
        stage = Stage.CONFIRMING;
        return ActionStatus.progressed();
    }

    // 每刻核对确认记录；客户端会预测，稳定与否由游戏确认记录统一数，这里只看终态。
    private ActionStatus awaitConfirmation(PlayerContext player, FirstPersonScene scene) {
        if (pending.terminal()) {
            return settle(scene);
        }
        pending = player.interactionSender().poll(player, pending);
        return pending.terminal() ? settle(scene) : ActionStatus.running();
    }

    // 确认有了结论：如实附上现场（目标格提交前后的状态、提交时射线命中了谁）。
    private ActionStatus settle(FirstPersonScene scene) {
        result = InteractionResult.of(pending, sceneFacts(scene));
        return switch (result.outcome()) {
            case APPLIED -> ActionStatus.done();
            // 游戏明确没让它生效：换站位也救不了被拒绝的点击，如实带原因上报。
            case NOT_APPLIED -> ActionStatus.failed(new Problem(Problem.Kind.REFUSED_BY_GAME,
                    "对" + target.describe() + "的交互没有生效：" + result.scene(), null));
            // 世界变成了预料之外的样子，或结果说不清：交上层看现场，动作本身不再动第二次。
            case UNEXPECTED -> ActionStatus.failed(new Problem(Problem.Kind.STUCK,
                    "对" + target.describe() + "的交互结果出乎预料：" + result.scene(), null));
            case UNCONFIRMED -> ActionStatus.failed(new Problem(Problem.Kind.STUCK,
                    "提交了对" + target.describe() + "的交互但没能确认结果，不能盲目重做："
                            + result.scene(), null));
        };
    }

    // 现场说明：区分点击支撑格与目标落点格（放方块点在支撑格上时不再把支撑格当作落点格打印），
    // 并附上确认条件给出的落点格实际状态与预期差异。
    private String sceneFacts(FirstPersonScene scene) {
        StringBuilder facts = new StringBuilder("提交时射线命中" + submittedHitDescription);
        BlockPos effectPos = confirmation.effectCell();
        if (target instanceof InteractionTarget.BlockTarget block && targetStateAtSubmission != null) {
            if (effectPos != null && !effectPos.equals(block.pos())) {
                facts.append("；点击支撑格 ").append(block.pos().toShortString())
                        .append(" 提交前是").append(blockName(targetStateAtSubmission))
                        .append("，现在是").append(blockName(scene.blockAt(block.pos())));
            } else {
                facts.append("；目标格提交前是").append(blockName(targetStateAtSubmission))
                        .append("，现在是").append(blockName(scene.blockAt(block.pos())));
            }
        }
        String confirmationScene = confirmation.describeScene(scene::blockAt);
        if (confirmationScene != null && !confirmationScene.isBlank()) {
            facts.append("；").append(confirmationScene);
        }
        return facts.toString();
    }

    // 方块按游戏里显示的名字说（黑沙、橡木门），不报方块对象的原始写法；那一格没加载就说未加载。
    private static String blockName(BlockState state) {
        return state == null ? "未加载" : state.getBlock().getName().getString();
    }

    // 目标还没加载不能当成没有；方块目标已经变成空气就是没了，实体目标已经死亡或离开世界也是没了。
    private boolean targetVanished(FirstPersonScene scene) {
        if (gesture == Gesture.USE_HELD_ITEM) {
            // 物品要作用的那一格本来就常是空气（水要倒进去），空不代表目标没了。
            return false;
        }
        if (target instanceof InteractionTarget.BlockTarget block) {
            BlockState state = scene.blockAt(block.pos());
            return state != null && state.isAir();
        }
        return target instanceof InteractionTarget.EntityTarget entity && entity.entity().isRemoved();
    }

    private boolean hitsTarget(FirstPersonScene scene, HitResult hit) {
        if (target instanceof InteractionTarget.BlockTarget block) {
            // 液体格没有实体碰撞面、准星射线不认它：指没指到改问流体自己的射线，指到水面就算瞄到了；
            // 用下去会怎样（放船成不成）仍由手势与原版结算。
            BlockState state = scene.blockAt(block.pos());
            if (state != null && state.getBlock() instanceof LiquidBlock) {
                return scene.sightPointsAtLiquid(block.pos());
            }
            // 放方块点的那一面：点中这一格、面朝对了就行，伸出格外的轮缘也算。
            if (block.face() != null) {
                if (AimCheck.hitsFace(hit, block.pos(), block.face())) return true;
                // 这一格里是能直接放进去的东西（雪层、草）：指中它的任何一面原版都会把东西放进这一格，
                // 不因命中面不朝点名的方向就当被挡住（射线命中的可能正是要放的那格自己）。
                return AimCheck.hitsReplaceableCell(hit, block.pos(), scene.blockAt(block.pos()));
            }
            return block.part() == null ? AimCheck.hitsBlock(hit, block.pos())
                    : AimCheck.hitsPart(hit, block.pos(), block.part());
        }
        return target instanceof InteractionTarget.EntityTarget entity
                && AimCheck.hitsEntity(hit, entity.entity());
    }

    @Override public void pause() {
        // 被生存需求打断：停步即可。已提交的确认继续等，挖到一半的交互不因暂停而丢。
        halt();
    }

    @Override public void close() {
        // 任务收尾：没等到确认的提交按各自动作的边界收场交还（物品使用含已起手时的停手欠账），
        // 已提交的效果不假装撤销。
        if (pending != null && !pending.terminal() && lastContext != null
                && lastContext.interactionSender() != null) {
            lastContext.interactionSender().settleForTaskBoundary(
                    lastContext, pending, "交互动作结束前没能等到游戏确认");
            result = InteractionResult.of(pending, "动作收尾时仍未确认；提交时射线命中"
                    + submittedHitDescription);
        }
        halt();
    }

    private void halt() {
        if (lastContext != null && lastContext.isCurrent()) {
            lastContext.input().halt(lastContext.player());
        }
    }

    @Override public Interruptibility interruptibility() {
        // 正在等游戏确认时停下可能更危险（比如箱子刚点开、门刚点上），不在这个空当被打断。
        return pending != null && !pending.terminal()
                ? Interruptibility.UNSAFE_TO_STOP
                : Interruptibility.WORKING;
    }

    @Override public String describe() {
        return switch (stage) {
            case AIMING -> "瞄准" + target.describe();
            case CONFIRMING -> "等待" + target.describe() + "的交互确认";
        };
    }
}
