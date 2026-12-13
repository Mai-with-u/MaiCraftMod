// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.interaction;

import java.util.function.Function;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;

import org.maiwithu.maicraft.behavior.approach.ApproachTarget;
import org.maiwithu.maicraft.game.interaction.InteractionConfirmation;
import org.maiwithu.maicraft.game.interaction.UseKeyPress;
import org.maiwithu.maicraft.game.player.PlayerContext;

import org.maiwithu.maicraft.kernel.task.Action;

/**
 * 玩家行为层的交互动作入口：任务按这一刻要做的交互取一个动作，
 * 动作内部自己完成瞄准、核对命中、提交与逐刻确认。确认条件由调用方
 * （能力的手势）传入，这里不认识任何具体手势；站位与靠近由调用方负责，
 * 动作发现命中不了目标时用"到不了"的问题表达，由调用方换站位后重试。
 */
public final class Interactions {

    private final UseKeyProjection heldProjection;

    /**
     * @param heldProjection 按住使用键的投影；持续使用（进食、拉弓）靠它逐刻续期。
     *                       启动接线完成前可以传 null，此时持续使用仍能做，只是原版
     *       可能在确认期间看到松键，吃不完一块面包。
     */
    /** 按住使用键的投影：拉弓、举盾这类自己逐刻续按的动作也用这一份。 */
    public UseKeyProjection heldProjection() {
        return heldProjection;
    }

    public Interactions(UseKeyProjection heldProjection) {
        this.heldProjection = heldProjection;
    }

    /** 右键一格方块（放置、开门、点火这类），生效与否按给定的确认条件核对。 */
    public AimAndInteract useBlock(BlockPos target, InteractionConfirmation confirmation) {
        return useBlock(target, confirmation, FirstPersonScene::of);
    }

    /** 同上，支持自定义第一人称现场（如物理结构子世界方块：世界坐标转头、地块局部坐标发包）。 */
    public AimAndInteract useBlock(BlockPos target, InteractionConfirmation confirmation,
                                   Function<PlayerContext, FirstPersonScene> scenes) {
        return new AimAndInteract(new InteractionTarget.BlockTarget(target), confirmation, scenes);
    }

    /**
     * 右键方块上的一个部件（例如挂在线缆上的终端面板）：瞄准点只在部件框里找，准星必须落在框里才提交；
     * 同一格上的线缆或别的面板挡在前面时按"点到了别的"重新找瞄准点，找不到就是站位问题。
     *
     * @param part 部件框，世界坐标；读写实现按模组的模型给出
     */
    public AimAndInteract useBlockPart(BlockPos target, AABB part, InteractionConfirmation confirmation) {
        return new AimAndInteract(new InteractionTarget.BlockTarget(target, part), confirmation,
                FirstPersonScene::of);
    }

    /** 站位选定后保留面向约束。只有按部件点选的交互才以部件框为准。 */
    AimAndInteract useBlockTarget(ApproachTarget target, InteractionConfirmation confirmation,
                                   Function<PlayerContext, FirstPersonScene> scenes) {
        if (target.face() != null) return useBlockFace(target.block(), target.face(), confirmation, scenes);
        return new AimAndInteract(new InteractionTarget.BlockTarget(target.block(), target.bounds()), confirmation, scenes);
    }

    /**
     * 右键一格，只等几刻看有没有反应：连着点抓传送带上跑着的东西时用，没点中马上点下一下，不等满一秒。
     */
    public AimAndInteract useBlockQuickly(BlockPos target, InteractionConfirmation confirmation) {
        return useBlockQuickly(target, confirmation, FirstPersonScene::of);
    }

    /** 同上，支持自定义第一人称现场（如子世界方块连点）。 */
    public AimAndInteract useBlockQuickly(BlockPos target, InteractionConfirmation confirmation,
                                          Function<PlayerContext, FirstPersonScene> scenes) {
        return new AimAndInteract(new InteractionTarget.BlockTarget(target), AimAndInteract.Gesture.USE,
                InteractionHand.MAIN_HAND, confirmation, scenes, AimAndInteract.QUICK_CONFIRM_TICKS);
    }

    /**
     * 点方块外形上朝 face 的那一面（放方块）：瞄准点在外形每个框朝这个方向的面上找，准星点中这一格、面朝对了才提交。
     */
    public AimAndInteract useBlockFace(BlockPos target, Direction face, InteractionConfirmation confirmation) {
        return useBlockFace(target, face, confirmation, FirstPersonScene::of);
    }

    /** 同上，支持自定义第一人称现场（如子世界指定面交互）。 */
    public AimAndInteract useBlockFace(BlockPos target, Direction face, InteractionConfirmation confirmation,
                                       Function<PlayerContext, FirstPersonScene> scenes) {
        return new AimAndInteract(InteractionTarget.BlockTarget.facing(target, face), confirmation, scenes);
    }

    /**
     * 按住潜行右键一格方块（主手持斧且副手持盾去皮、刮铜、去蜡时绕开原版举盾优先）：
     * 先等潜行生效再瞄准提交，连续多块时半秒内保持蹲姿，收尾自动松开潜行。
     */
    public SneakingUse useBlockSneaking(BlockPos target, HoldsSneak sneak, InteractionConfirmation confirmation) {
        return new SneakingUse(useBlock(target, confirmation), sneak);
    }

    /** 同上，支持自定义第一人称现场。 */
    public SneakingUse useBlockSneaking(BlockPos target, HoldsSneak sneak, InteractionConfirmation confirmation,
                                        Function<PlayerContext, FirstPersonScene> scenes) {
        return new SneakingUse(useBlock(target, confirmation, scenes), sneak);
    }

    /** 按住潜行快速右键一格方块，等潜行生效后按短确认窗核对。 */
    public SneakingUse useBlockQuicklySneaking(BlockPos target, HoldsSneak sneak,
                                               InteractionConfirmation confirmation) {
        return new SneakingUse(useBlockQuickly(target, confirmation), sneak);
    }

    /** 同上，支持自定义第一人称现场。 */
    public SneakingUse useBlockQuicklySneaking(BlockPos target, HoldsSneak sneak,
                                               InteractionConfirmation confirmation,
                                               Function<PlayerContext, FirstPersonScene> scenes) {
        return new SneakingUse(useBlockQuickly(target, confirmation, scenes), sneak);
    }

    /** 按住潜行点方块外形上朝 face 的那一面，等潜行生效后按指定面瞄准提交。 */
    public SneakingUse useBlockFaceSneaking(BlockPos target, Direction face, HoldsSneak sneak,
                                            InteractionConfirmation confirmation) {
        return new SneakingUse(useBlockFace(target, face, confirmation), sneak);
    }

    /** 同上，支持自定义第一人称现场。 */
    public SneakingUse useBlockFaceSneaking(BlockPos target, Direction face, HoldsSneak sneak,
                                            InteractionConfirmation confirmation,
                                            Function<PlayerContext, FirstPersonScene> scenes) {
        return new SneakingUse(useBlockFace(target, face, confirmation, scenes), sneak);
    }

    /**
     * 朝一格使用手里的物品：物品按自己的射线规则作用到那一格（水桶把水倒进去），生效与否按给定的确认条件核对。
     *
     * @param affected 物品要作用到的那一格，例如水该落进的那一格
     */
    public AimAndInteract useHeldItemToward(BlockPos affected, InteractionHand hand,
                                            InteractionConfirmation confirmation) {
        return new AimAndInteract(new InteractionTarget.BlockTarget(affected), AimAndInteract.Gesture.USE_HELD_ITEM,
                hand, confirmation, FirstPersonScene::of);
    }

    /** 右键一只实体（剪毛、挤奶、骑乘这类），准星必须真的落在它身上。 */
    public AimAndInteract useEntity(Entity target, InteractionConfirmation confirmation) {
        return new AimAndInteract(new InteractionTarget.EntityTarget(target), confirmation,
                FirstPersonScene::of);
    }

    /**
     * 对准一只生物，再替模组发一次它自己的包（模组把"对着生物按某个键"做成客户端拦按键、自己发包时用）：
     * 转头看着它、准星确实落在它身上、眼前没开界面才提交，按给的条件等确认；对不准如实失败，不提交。
     * 站位由调用方先走好。
     *
     * @param doing        在做什么，例如"打开女仆的对话框"
     * @param submission   发那一个包
     * @param confirmation 怎样算游戏接了这一下
     * @param confirmTicks 提交后最多等几刻确认
     */
    public Action aimAtEntityThenSubmit(Entity target, String doing, Runnable submission,
            InteractionConfirmation confirmation, int confirmTicks) {
        // 经双端上下文核对眼前未开外部界面，服务端核对菜单状态且不触碰客户端单例。
        UseKeyPress keys = new UseKeyPress();
        return AimAndInteract.modProtocol(target, doing, submission, confirmation, confirmTicks,
                context -> keys.worldInFront(context), FirstPersonScene::of);
    }

    /**
     * 对着空处真按一下使用键（和玩家按右键同一条路，模组挂在按键上的处理收得到）：准星先转到够不着东西的方向，
     * 按完照给的条件等游戏回话；确认窗到期没回按没生效交代。只想让模组收到按键时用，例如清掉链条输送机接线记着的起点。
     */
    public Action pressUseKeyIntoAir(InteractionConfirmation confirmation) {
        return new PressUseKeyIntoAir(confirmation, new UseKeyPress());
    }

    /** 从床上起来：给服务器发"离开床"，确认人已经不在睡了；夜里被新指令叫醒时用。 */
    public Action getOutOfBed() {
        return new GetsOutOfBed();
    }

    /**
     * 按住使用手中物品：吃东西、拉弓这类持续手势。
     *
     * @param done          什么时候算做成了（由调用方按手势给确认条件）
     * @param maxHoldTicks  最多按住多少刻；零或负数表示等物品自行结束
     */
    public SustainedUse useHeldItem(InteractionHand hand, InteractionConfirmation done, int maxHoldTicks) {
        return new SustainedUse(hand, done, heldProjection, maxHoldTicks, FirstPersonScene::of);
    }

    /**
     * 对着一格方块按住使用：刷子刷可疑的沙子、沙砾这类对着方块一直按住的手势。
     * 动作自己完成瞄准与开始确认；按住期间保持对准，被原版松开就重新瞄准再点，
     * 做成与否按给定的确认条件核对（刷子：那一格变回普通方块）。
     *
     * @param cell         要对着按住的那一格
     * @param done         什么时候算做成
     * @param maxHoldTicks 最多按住多少刻（含重新接上的按住）；到期按没能做成如实收场
     */
    public SustainedUse useBlockSustained(BlockPos cell, InteractionConfirmation done, int maxHoldTicks) {
        return new SustainedUse(InteractionHand.MAIN_HAND, done, heldProjection, maxHoldTicks,
                FirstPersonScene::of, cell);
    }
}
