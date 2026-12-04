// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.interaction;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

import org.maiwithu.maicraft.game.interaction.InteractionConfirmation;
import org.maiwithu.maicraft.game.interaction.ScriptedInteractionSender;
import org.maiwithu.maicraft.kernel.task.ActionStatus;

/** 瞄准交互动作测试（AimAndInteractTest）的离线替身与搭台：目标格与部位面板、命中点、替身载具与推进搭台都从这里拿。 */
final class AimAndInteractTestDoubles {

    static final BlockPos TARGET = new BlockPos(2, 64, 2);

    /** 挂在目标格北面的终端面板：12×12 像素、厚 2 像素，贴着这一格的北侧。 */
    static final AABB PANEL = new AABB(2 + 2 / 16.0, 64 + 2 / 16.0, 2, 2 + 14 / 16.0, 64 + 14 / 16.0, 2 + 2 / 16.0);

    static BlockHitResult hitAt(BlockPos pos) {
        return new BlockHitResult(Vec3.atCenterOf(pos), Direction.UP, pos, false);
    }

    static AimAndInteract blockAction(InteractionTestFakes.FakeScene scene, InteractionConfirmation confirmation) {
        return new AimAndInteract(new InteractionTarget.BlockTarget(TARGET), confirmation, context -> scene);
    }

    /** 推进到动作提交为止（转头替身让第二刻就到位）；返回提交那刻的状态。 */
    static ActionStatus runUntilSubmitted(AimAndInteract action, InteractionTestFakes.FakeContext context) {
        ActionStatus status = action.tick(context.asTickContext());
        context.advance();
        status = action.tick(context.asTickContext());
        context.advance();
        return status;
    }

    static AimAndInteract partAction(InteractionTestFakes.FakeScene scene) {
        return new AimAndInteract(new InteractionTarget.BlockTarget(TARGET, PANEL),
                c -> InteractionConfirmation.Outcome.PENDING, context -> scene);
    }

    static String failedMessage(ActionStatus status) {
        return ((ActionStatus.Failed) status).problem().message();
    }

    static String failedKind(ActionStatus status) {
        return ((ActionStatus.Failed) status).problem().kind().name();
    }

    /** 离线替身的载具：只为拿一只活着、有包围盒的实体，不接触真实世界（ItemEntity 这类要在世界里出生）。 */
    static Entity fakeBoat() {
        Entity boat = new Entity(EntityType.BOAT, null) {
            @Override protected void defineSynchedData(SynchedEntityData.Builder builder) {}
            @Override protected void readAdditionalSaveData(CompoundTag tag) {}
            @Override protected void addAdditionalSaveData(CompoundTag tag) {}
        };
        boat.setPos(2.0, 64.0, 2.0);
        return boat;
    }

    /** 声明坐在替身载具上的乘客：只让根载具指向那条船，凑出"同一载具链"的判断。 */
    static Entity fakeRidingBoat(Entity boat) {
        Entity passenger = new Entity(EntityType.BOAT, null) {
            @Override protected void defineSynchedData(SynchedEntityData.Builder builder) {}
            @Override protected void readAdditionalSaveData(CompoundTag tag) {}
            @Override protected void addAdditionalSaveData(CompoundTag tag) {}
            @Override public Entity getRootVehicle() {
                return boat;
            }
        };
        passenger.setPos(2.0, 64.0, 2.0);
        return passenger;
    }

    /** 推进模组协议动作直到提交或结束（转头替身要几刻才让替身视线对准目标）；返回最后一刻的状态。 */
    static ActionStatus runProtocolUntil(AimAndInteract action, InteractionTestFakes.FakeContext context,
                                         ScriptedInteractionSender sender, int ticks) {
        ActionStatus status = ActionStatus.running();
        for (int i = 0; i < ticks; i++) {
            status = action.tick(context.asTickContext());
            context.advance();
            if (status instanceof ActionStatus.Failed || status instanceof ActionStatus.Done) break;
            if (!sender.submissions.isEmpty()) break;
        }
        return status;
    }
}
