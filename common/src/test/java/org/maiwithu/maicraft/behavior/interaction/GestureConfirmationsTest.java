// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.interaction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.SharedConstants;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.game.interaction.InteractionConfirmation;
import org.maiwithu.maicraft.game.interaction.InteractionSender;
import org.maiwithu.maicraft.game.menu.MenuActions;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.player.PlayerInput;

/**
 * 右键效果只落在方块实体里的方块（手摇曲柄的旋转、置物台空手取物直接进背包）的确认组合：
 * 补上调用方给的方块实体同步变化证据，过期不再断言没生效——结果不再把「实际生效了」说成「没有效果」。
 */
class GestureConfirmationsTest {

    @BeforeAll
    static void bootMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void blockEntityEffectTargetsAcceptExtraEvidenceAndNeverExpiryAsNotApplied() {
        BlockPos depot = new BlockPos(1, 2, 3);
        // 补一条方块实体同步变化证据 + 不许过期断言没生效：过期交回的是「没能确认」，不冒充「没生效」。
        InteractionConfirmation confirmation = GestureConfirmations.forGesture(
                ItemUseAim.Confirmation.TARGET_OR_HAND_CHANGES, depot, InteractionHand.MAIN_HAND,
                ItemStack.EMPTY, Blocks.STONE.defaultBlockState(), 0, null,
                c -> InteractionConfirmation.Outcome.APPLIED, false);
        assertFalse(confirmation.expiryMeansNotApplied(), "方块实体效果的目标过期不得断言没生效");
        // 组合里接进了补证据，且排最先核对：补证据一确认生效，整条确认立即生效，不等世界与手上的变化。
        assertEquals(InteractionConfirmation.Outcome.APPLIED,
                confirmation.observe(new NoPlayerContext()));
    }

    @Test
    void ordinaryPlacementTargetsKeepExpiryAsNotApplied() {
        BlockPos door = new BlockPos(4, 65, -2);
        InteractionConfirmation confirmation = GestureConfirmations.forGesture(
                ItemUseAim.Confirmation.TARGET_OR_HAND_CHANGES, door, InteractionHand.MAIN_HAND,
                new ItemStack(Blocks.OAK_DOOR.asItem()), Blocks.OAK_DOOR.defaultBlockState(), 0, null);
        assertTrue(confirmation.expiryMeansNotApplied(), "普通目标没给补证据时维持过期即没生效");
    }

    /** 只回答"没有角色在场景里"的离线上下文：补证据排最先，认出效果即整条生效，走不到其余核对。 */
    private static final class NoPlayerContext implements PlayerContext {
        @Override public LocalPlayer localPlayer() { return null; }
        @Override public PlayerInput input() {
            throw new UnsupportedOperationException("这条用例读不到输入入口");
        }
        @Override public InteractionSender interactionSender() {
            throw new UnsupportedOperationException("这条用例读不到交互提交入口");
        }
        @Override public MenuActions menuActions() {
            throw new UnsupportedOperationException("这条用例读不到界面操作入口");
        }
        @Override public boolean isCurrent() { return false; }
        @Override public boolean canInteractThisTick() { return false; }
        @Override public boolean tryClaimInteraction() { return false; }
    }
}
