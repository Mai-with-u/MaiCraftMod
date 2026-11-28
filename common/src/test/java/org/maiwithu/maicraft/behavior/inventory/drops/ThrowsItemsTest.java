// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.inventory.drops;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.SharedConstants;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.interaction.FirstPersonScene;
import org.maiwithu.maicraft.game.interaction.InteractionSender;
import org.maiwithu.maicraft.game.interaction.PendingInteraction;
import org.maiwithu.maicraft.game.interaction.ScriptedInteractionSender;
import org.maiwithu.maicraft.game.menu.MenuActions;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.player.PlayerInput;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 原生丢物动作的离线回归测试：覆盖提交当刻同步确认（主手已同步清空）与跨刻确认两条路径，
 * 确保当刻终态不再被漏结算而误报主手缺料。
 */
class ThrowsItemsTest {

    @BeforeAll
    static void 引导注册表() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void 同步当刻确认丢出整组_正确扣数并完成不误报缺料() {
        ScriptedInteractionSender sender = new ScriptedInteractionSender();
        ItemStack[] hand = { new ItemStack(Items.COBBLESTONE, 16) };
        // 模拟 DefaultInteractionSender.dropSelected：本地同步清空主手并在提交当刻直接落定 CONFIRMED_APPLIED。
        sender.onDrop = () -> hand[0] = ItemStack.EMPTY;
        sender.immediateStatus = PendingInteraction.Status.CONFIRMED_APPLIED;
        sender.immediateDetail = "游戏确认这一下生效了";

        StubPlayer player = new StubPlayer(sender);
        ThrowsItems action = new ThrowsItems("minecraft:cobblestone", 16, ctx -> sceneWith(hand[0]));

        ActionStatus status = action.tick(TickContext.of(1, player));
        assertInstanceOf(ActionStatus.Done.class, status, "当刻同步确认后整组已丢完应直接完成");
        assertEquals(16, action.thrown());
        assertEquals(0, action.remaining());
        assertEquals(0, action.unconfirmed());
        assertFalse(action.awaitingConfirmation());
        assertEquals(1, sender.submissions.size());
    }

    @Test
    void 同步当刻确认丢出多叠_首叠结算后下一刻继续丢第二叠() {
        ScriptedInteractionSender sender = new ScriptedInteractionSender();
        ItemStack[] hand = { new ItemStack(Items.DIRT, 1) };
        sender.onDrop = () -> hand[0] = ItemStack.EMPTY;
        sender.immediateStatus = PendingInteraction.Status.CONFIRMED_APPLIED;

        StubPlayer player = new StubPlayer(sender);
        ThrowsItems action = new ThrowsItems("minecraft:dirt", 2, ctx -> sceneWith(hand[0]));

        // 第一叠当刻同步丢完：扣除 1 件，还剩 1 件继续。
        ActionStatus first = action.tick(TickContext.of(1, player));
        assertInstanceOf(ActionStatus.Running.class, first);
        assertEquals(1, action.thrown());
        assertEquals(1, action.remaining());

        // 模拟下一叠补上主手后再次当刻同步丢出：第 2 件扣完即完成。
        hand[0] = new ItemStack(Items.DIRT, 1);
        player.tick++;
        ActionStatus second = action.tick(TickContext.of(2, player));
        assertInstanceOf(ActionStatus.Done.class, second);
        assertEquals(2, action.thrown());
        assertEquals(0, action.remaining());
        assertEquals(2, sender.submissions.size());
    }

    @Test
    void 跨刻确认丢出_等确认期间停不得_确认后正确扣数完成() {
        ScriptedInteractionSender sender = new ScriptedInteractionSender();
        ItemStack[] hand = { new ItemStack(Items.IRON_INGOT, 8) };
        sender.onDrop = () -> hand[0] = ItemStack.EMPTY;

        StubPlayer player = new StubPlayer(sender);
        ThrowsItems action = new ThrowsItems("minecraft:iron_ingot", 8, ctx -> sceneWith(hand[0]));

        // 第 1 刻提交后仍在等服务端确认。
        assertInstanceOf(ActionStatus.Running.class, action.tick(TickContext.of(1, player)));
        assertTrue(action.awaitingConfirmation());
        assertEquals(0, action.thrown());

        // 第 2 刻确认到达前继续等待，不会因为主手已空而重丢或误报缺料。
        player.tick++;
        assertInstanceOf(ActionStatus.Running.class, action.tick(TickContext.of(2, player)));
        assertEquals(1, sender.submissions.size());

        // 第 3 刻确认生效，扣减剩余件数并完成。
        sender.nextStatus = PendingInteraction.Status.CONFIRMED_APPLIED;
        player.tick++;
        assertInstanceOf(ActionStatus.Done.class, action.tick(TickContext.of(3, player)));
        assertEquals(8, action.thrown());
        assertEquals(0, action.remaining());
        assertFalse(action.awaitingConfirmation());
    }

    @Test
    void 同步当刻被游戏拒绝_如实报被游戏拒绝而非缺料() {
        ScriptedInteractionSender sender = new ScriptedInteractionSender();
        ItemStack[] hand = { new ItemStack(Items.STONE, 4) };
        sender.immediateStatus = PendingInteraction.Status.CONFIRMED_NOT_APPLIED;
        sender.immediateDetail = "原版没把手上这一组丢出去，东西还在原处";

        StubPlayer player = new StubPlayer(sender);
        ThrowsItems action = new ThrowsItems("minecraft:stone", 4, ctx -> sceneWith(hand[0]));

        ActionStatus.Failed failed = assertInstanceOf(ActionStatus.Failed.class, action.tick(TickContext.of(1, player)));
        assertEquals(Problem.Kind.REFUSED_BY_GAME, failed.problem().kind());
        assertEquals(0, action.thrown());
        assertEquals(4, action.remaining());
    }

    private static FirstPersonScene sceneWith(ItemStack held) {
        return new FirstPersonScene() {
            @Override public Vec3 eyePosition() { return Vec3.ZERO; }
            @Override public Vec3 viewVector() { return new Vec3(0, 0, 1); }
            @Override public HitResult sightRay() { return null; }
            @Override public BlockHitResult visibleHit(BlockPos target) { return null; }
            @Override public BlockHitResult visibleItemHit(BlockPos target, InteractionHand hand) { return null; }
            @Override public boolean heldItemPointsAt(BlockPos target, InteractionHand hand) { return false; }
            @Override public BlockState blockAt(BlockPos pos) { return null; }
            @Override public boolean isLoaded(BlockPos pos) { return true; }
            @Override public ItemStack heldItem(InteractionHand hand) {
                return hand == InteractionHand.MAIN_HAND ? held : ItemStack.EMPTY;
            }
        };
    }

    private static final class StubPlayer implements PlayerContext {
        private final InteractionSender sender;
        long tick = 100;

        StubPlayer(InteractionSender sender) {
            this.sender = sender;
        }

        @Override public LocalPlayer localPlayer() { return null; }
        @Override public ClientLevel level() { return null; }
        @Override public ClientPacketListener connection() { return null; }
        @Override public PlayerInput input() { return null; }
        @Override public InteractionSender interactionSender() { return sender; }
        @Override public MenuActions menuActions() { return null; }
        @Override public long clientTick() { return tick; }
        @Override public boolean isCurrent() { return true; }
        @Override public boolean canInteractThisTick() { return true; }
        @Override public boolean tryClaimInteraction() { return true; }
    }
}
