// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.interaction;

import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.AABB;

import org.maiwithu.maicraft.behavior.approach.ApproachTarget;
import org.maiwithu.maicraft.behavior.spi.PlayerServices;
import org.maiwithu.maicraft.game.interaction.InteractionConfirmation;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.Interruptibility;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 备好手 → 走过去 → 对准那一块右键并等游戏确认，跨刻推进的一个动作：往置物台上放东西、空手从台上或盆里取东西都是它。
 *
 * <p>手上要拿的东西由调用方给出办法（换到主手、腾空手）；已经备好时给空，直接走过去。
 * 走不到、点不中、等不到确认都把原因原样交回，不重点：游戏没确认的右键再点一次可能就是放了第二叠。
 */
public final class HandThenClick implements Action {

    private enum Stage { HAND, APPROACH, CLICK }

    private final PlayerServices services;
    private final String what;
    private final ApproachTarget target;
    private final Permissions permissions;
    private final Supplier<Optional<Action>> hand;
    private final Supplier<InteractionConfirmation> confirmation;
    private Stage stage = Stage.HAND;
    private Action current;
    /** 上一次对准时被挡住的站位：换站位重走一次时不再站它；没被挡过为 null。 */
    private BlockPos blockedStand;

    /**
     * @param what         在做什么，给描述与失败说明，例如"把铁锭放上置物台"
     * @param cell         要点的那一格
     * @param face         点在那一格的哪一块（世界坐标）：置物台要点在顶面上才算放上去
     * @param hand         备手的办法：给出要做的换手动作；手上已经对了给空
     * @param confirmation 出手前那一刻建确认条件：右键之后什么样才算做成（台上多了东西、手上少了东西）
     */
    public HandThenClick(PlayerServices services, String what, BlockPos cell, AABB face, Permissions permissions,
            Supplier<Optional<Action>> hand, Supplier<InteractionConfirmation> confirmation) {
        this(services, what, ApproachTarget.ofBlockPart(cell.immutable(), face), permissions, hand, confirmation);
    }

    /** 站位和右键共用同一目标。机器按点击方向切换设置，光标落在棱边也不能改到相邻面。 */
    public HandThenClick(PlayerServices services, String what, ApproachTarget target, Permissions permissions,
            Supplier<Optional<Action>> hand, Supplier<InteractionConfirmation> confirmation) {
        this.services = Objects.requireNonNull(services, "services");
        this.what = Objects.requireNonNull(what, "what");
        this.target = Objects.requireNonNull(target, "target");
        this.permissions = Objects.requireNonNull(permissions, "permissions");
        this.hand = Objects.requireNonNull(hand, "hand");
        this.confirmation = Objects.requireNonNull(confirmation, "confirmation");
    }

    @Override public ActionStatus tick(TickContext context) {
        if (current == null) {
            current = next();
            if (current == null) return ActionStatus.done();
        }
        ActionStatus status = current.tick(context);
        // 对准时被挡住（右键还没发出去）：换个站位重走一次，不再站刚才那一格；发出去之后的失败不重点。
        if (status instanceof ActionStatus.Failed blocked && stage == Stage.CLICK && blockedStand == null
                && blocked.problem().kind() == Problem.Kind.UNREACHABLE && standingCell() != null) {
            blockedStand = standingCell();
            current.close();
            current = null;
            stage = Stage.APPROACH;
            return ActionStatus.progressed();
        }
        if (status instanceof ActionStatus.Failed failed) {
            return ActionStatus.failed(Problem.of(failed.problem().kind(), what + "没做成：" + failed.problem().message(),
                    failed.problem().suggestion()));
        }
        if (!(status instanceof ActionStatus.Done)) return status;
        current.close();
        current = null;
        if (stage == Stage.CLICK) return ActionStatus.done();
        stage = stage == Stage.HAND ? Stage.APPROACH : Stage.CLICK;
        return ActionStatus.progressed();
    }

    // 按阶段建下一个动作：备手不用做就直接去走；点击在走到之后才建，确认条件按出手前那一刻的样子定。
    private Action next() {
        return switch (stage) {
            case HAND -> {
                Optional<Action> preparing = hand.get();
                if (preparing.isPresent()) yield preparing.get();
                stage = Stage.APPROACH;
                yield next();
            }
            case APPROACH -> blockedStand == null
                    ? services.approach().toward(target, permissions)
                    : services.approach().toward(target, permissions, blockedStand::equals);
            case CLICK -> services.interactions().useBlockTarget(target, confirmation.get(), FirstPersonScene::of);
        };
    }

    // 角色此刻脚下那一格；不在世界里为 null。
    private BlockPos standingCell() {
        PlayerContext player = services.context().get();
        return player == null || player.player() == null ? null : player.player().blockPosition();
    }

    @Override public void pause() {
        if (current != null) current.pause();
    }

    @Override public void close() {
        if (current != null) current.close();
        current = null;
    }

    @Override public Interruptibility interruptibility() {
        return current == null ? Interruptibility.WORKING : current.interruptibility();
    }

    @Override public String describe() {
        return what + switch (stage) {
            case HAND -> "：先备好手上的东西";
            case APPROACH -> "：走过去";
            case CLICK -> "：对准右键";
        };
    }
}
