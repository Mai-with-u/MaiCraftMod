// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.server.mixin;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerPlayerGameMode;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;

import org.maiwithu.maicraft.server.ServerConfirmations;
import org.maiwithu.maicraft.server.ServerLinkServices;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 服务端识别"玩家右键用了方块"的钩子：原版把每个玩家的右键方块统一送进
 * ServerPlayerGameMode.useItemOn，在进入处记下点击格与它面前那格的样子，返回处连同结算结果
 * 一起交给服务端确认通道，判断要不要把"谁用了一下机器与机关"推给附近有会话的角色。
 * 距离与位置校验由包处理层做过，这里看到的就是一次真实的右键；识别与推送都在 ServerConfirmations。
 */
@Mixin(ServerPlayerGameMode.class)
public abstract class ServerPlayerGameModeUseMixin {

    /** 这次右键提交那一刻点击格与它面前那格的样子，返回处对照是不是放置用；两次注入靠它配对，同一次调用不嵌套。 */
    @Unique private BlockState maicraft$clickedBefore;
    @Unique private BlockState maicraft$adjacentBefore;

    @Inject(method = "useItemOn", at = @At("HEAD"))
    private void maicraft$captureBeforeUse(ServerPlayer player, Level level, ItemStack stack, InteractionHand hand,
                                           BlockHitResult hitResult, CallbackInfoReturnable<InteractionResult> cir) {
        maicraft$clickedBefore = level.getBlockState(hitResult.getBlockPos());
        maicraft$adjacentBefore = level.getBlockState(hitResult.getBlockPos().relative(hitResult.getDirection()));
    }

    @Inject(method = "useItemOn", at = @At("RETURN"))
    private void maicraft$noticeUsedBlock(ServerPlayer player, Level level, ItemStack stack, InteractionHand hand,
                                          BlockHitResult hitResult, CallbackInfoReturnable<InteractionResult> cir) {
        BlockState clickedBefore = maicraft$clickedBefore;
        BlockState adjacentBefore = maicraft$adjacentBefore;
        maicraft$clickedBefore = null;
        maicraft$adjacentBefore = null;
        // 没有进入处记下的现场（异常中断过的那次调用）不判，下一次调用会重新记。
        if (clickedBefore == null || adjacentBefore == null) return;
        ServerConfirmations confirmations = ServerLinkServices.confirmations(player.serverLevel().getServer());
        if (confirmations == null) return;
        confirmations.usedBy(new ServerConfirmations.ObservedUse(player, cir.getReturnValue(),
                hitResult.getBlockPos(), clickedBefore, level.getBlockState(hitResult.getBlockPos()),
                adjacentBefore, level.getBlockState(hitResult.getBlockPos().relative(hitResult.getDirection())),
                stack));
    }
}
