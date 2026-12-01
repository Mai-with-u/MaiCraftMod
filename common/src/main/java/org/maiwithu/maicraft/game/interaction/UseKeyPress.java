// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.interaction;

import java.util.function.Supplier;

import net.minecraft.client.Minecraft;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.HitResult;

import org.maiwithu.maicraft.game.mixin.MinecraftUseKeyInvoker;
import org.maiwithu.maicraft.game.player.PlayerContext;

/**
 * 真按一下使用键：客户端和玩家按右键走同一条路（原版 startUseItem），先发按键事件，模组挂在按键上的处理
 * （Create 手持锁链潜行按右键，清掉链条输送机接线记着的起点）都会收到；没有模组接下，原版再照准星用手里的东西。
 * 服务端上下文下完全隔离客户端单例，核对当前仅打开随身背包并直接经 {@code ServerPlayerGameMode.useItem}
 * 触发手持物品使用与第三人称挥手动画。
 *
 * <p>只管按，不管瞄：准星指着方块或实体时按下去会照常用到它们，只想让模组收到按键的，
 * 先把准星对着空处（{@link #aimsAtNothing(PlayerContext, Supplier)}）。调用方经交互提交入口占好本刻的交互机会再按。
 */
public final class UseKeyPress {

    /** 准星此刻什么都没指着（客户端读法）：这时按使用键只会用手里的东西本身。 */
    public boolean aimsAtNothing() {
        return ClientOnly.aimsAtNothing();
    }

    /** 双端核对准星此刻什么都没指着：上下文为空安全返回假，服务端读上层传入的视线射线，客户端读原版准星命中。 */
    public boolean aimsAtNothing(PlayerContext context, Supplier<HitResult> sightRay) {
        if (context == null || context.player() == null) {
            return false;
        }
        if (context.player() instanceof ServerPlayer) {
            HitResult hit = sightRay == null ? null : sightRay.get();
            return hit == null || hit.getType() == HitResult.Type.MISS;
        }
        return ClientOnly.aimsAtNothing();
    }

    /** 眼前是世界画面、没开任何界面（客户端读法）：原版和模组只在这时处理按键。 */
    public boolean worldInFront() {
        return ClientOnly.worldInFront();
    }

    /** 双端核对眼前未打开外部界面：上下文为空安全返回假，服务端核对当前菜单仍为随身背包，客户端核对无打开屏幕。 */
    public boolean worldInFront(PlayerContext context) {
        if (context == null || context.player() == null) {
            return false;
        }
        if (context.player() instanceof ServerPlayer serverPlayer) {
            return serverPlayer.containerMenu == serverPlayer.inventoryMenu;
        }
        return ClientOnly.worldInFront();
    }

    /** 按一下使用键（客户端调用）。 */
    public void press() {
        ClientOnly.press();
    }

    /** 双端按一下使用键：上下文为空静默跳过，服务端经原版 {@code gameMode.useItem} 依次尝试主副手并广播挥手，客户端走原版按键入口。 */
    public void press(PlayerContext context) {
        if (context == null || context.player() == null) {
            return;
        }
        if (context.player() instanceof ServerPlayer serverPlayer) {
            pressOnServer(serverPlayer, context.gameLevel() instanceof ServerLevel level ? level : serverPlayer.serverLevel());
            return;
        }
        ClientOnly.press();
    }

    // 服务端模拟空处按使用键：与原版 startUseItem 顺序一致，先试主手再试副手，消费动作且未进入持续持用时广播第三人称挥手。
    private static void pressOnServer(ServerPlayer player, ServerLevel level) {
        if (level == null) {
            return;
        }
        player.resetLastActionTime();
        for (InteractionHand hand : InteractionHand.values()) {
            ItemStack stack = player.getItemInHand(hand);
            InteractionResult result = player.gameMode.useItem(player, level, stack, hand);
            if (result.consumesAction()) {
                if (ServerBotInteractionSender.shouldSwingOnServer(result, player.isUsingItem())) {
                    player.swing(hand, true);
                }
                player.inventoryMenu.broadcastChanges();
                if (player.containerMenu != player.inventoryMenu) {
                    player.containerMenu.broadcastChanges();
                }
                return;
            }
        }
    }

    /** 仅客户端侧的原生使用键访问：惰性隔离 Minecraft 单例，防止专用服务端触发类加载失败。 */
    private static final class ClientOnly {
        private ClientOnly() {}

        private static boolean aimsAtNothing() {
            HitResult hit = Minecraft.getInstance().hitResult;
            return hit == null || hit.getType() == HitResult.Type.MISS;
        }

        private static boolean worldInFront() {
            return Minecraft.getInstance().screen == null;
        }

        private static void press() {
            ((MinecraftUseKeyInvoker) Minecraft.getInstance()).maicraft$startUseItem();
        }
    }
}
