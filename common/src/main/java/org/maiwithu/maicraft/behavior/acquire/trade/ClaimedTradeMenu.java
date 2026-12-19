// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.trade;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.MenuType;

import org.maiwithu.maicraft.behavior.menu.client.ClientMenuChannel;
import org.maiwithu.maicraft.behavior.menu.MenuChannel;
import org.maiwithu.maicraft.behavior.menu.MenuClose;
import org.maiwithu.maicraft.behavior.menu.MenuContent;
import org.maiwithu.maicraft.behavior.menu.layout.MenuLayout;
import org.maiwithu.maicraft.behavior.menu.MenuSession;
import org.maiwithu.maicraft.behavior.menu.MenuSessionSource;
import org.maiwithu.maicraft.behavior.menu.MenuSlots;
import org.maiwithu.maicraft.behavior.menu.OpenedMenu;
import org.maiwithu.maicraft.behavior.menu.SlotSnapshot;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.task.Action;

/**
 * 认领到的交易界面：界面由搭话的动作点开（不走打开容器的共用人马），这里把此刻开着的这份
 * 绑在对象与编号上，交给搬运执行逐刻点、按核对式出结论。
 *
 * <p>读数的两侧怎么分按界面布局判断（MenuLayout.classify）对交易界面的结论：容器侧哪几格、
 * 角色侧哪几格都从结论里拿，交易界面的槽位分布只在布局判断里写一份，这里不另记槽号。
 * 点选报价不是点格子，仍从界面通道发；点格子、读光标、认来源格与关界面都按搬运执行的界面接口来。
 *
 * <p>不认服务端换页：成交后服务端真换了新的一页，就按"界面中途关上了"照实交回——
 * 认领的那一页绑的是对象与编号，与迁移前通道的核对方式一字不差。
 */
final class ClaimedTradeMenu implements OpenedMenu {

    private final ClientMenuChannel channel;
    private final Supplier<PlayerContext> contexts;

    /** 认领此刻开着的交易界面；没有开着的容器界面时为 null。 */
    static ClaimedTradeMenu claimCurrent(Supplier<PlayerContext> contexts) {
        ClientMenuChannel channel = ClientMenuChannel.claimCurrent(contexts);
        return channel == null ? null : new ClaimedTradeMenu(channel, contexts);
    }

    private ClaimedTradeMenu(ClientMenuChannel channel, Supplier<PlayerContext> contexts) {
        this.channel = channel;
        this.contexts = contexts;
    }

    /** 这份界面此刻还开着的：读侧、点侧与收尾都按它回答。 */
    boolean stillOpen() {
        return channel.stillOpen();
    }

    /** 点选一条报价：不是点格子，走界面通道的选择报价包；本刻发不出去给假，下一刻再试。 */
    boolean selectTradeOffer(int offerIndex) {
        return channel.selectTradeOffer(offerIndex);
    }

    /** 认领的那份界面通道：关界面的会话按它核对。 */
    MenuChannel channel() {
        return channel;
    }

    // 分侧读数只认界面布局判断这一处来源：每格背后装的是谁的物品格如实报给它，
    // 容器侧三格（付款两格加结果格）与角色侧的槽号都从 Supported 结论里拿。
    // 交易界面的槽位分布只在布局判断里写一份——游戏改动槽位时只改那一处，
    // 这里的读数与看界面、拍照的分侧读数自动一起跟上，不会改了一处漏一处。
    // 角色侧照背包格号排：每格的权威背包格号跟着槽位走，不按界面加槽的顺序。
    @Override public Optional<MenuContent.Reading> reading() {
        PlayerContext context = contexts.get();
        var menu = context == null || context.player() == null ? null : context.player().containerMenu;
        if (menu == null || menu.getType() != MenuType.MERCHANT || !stillOpen()) {
            return Optional.empty();
        }
        MenuSlots slots = new MenuSlots() {
            @Override public String menuTypeId() {
                // 菜单类型取注册 ID；上面已核对过是原版交易菜单，注册表里必有它的 ID。
                return BuiltInRegistries.MENU.getKey(menu.getType()).toString();
            }
            @Override public int slotCount() { return menu.slots.size(); }
            @Override public boolean playerBacked(int slot) {
                // 判断依据是槽位背后装的是谁的物品格：角色自己的物品格（主背包、快捷栏）就是角色侧。
                return slot >= 0 && slot < menu.slots.size()
                        && menu.slots.get(slot).container instanceof Inventory;
            }
            @Override public int playerInventoryIndex(int slot) {
                return slot >= 0 && slot < menu.slots.size() ? menu.getSlot(slot).getContainerSlot() : -1;
            }
        };
        // 布局证明不了就不给读数：不照着记住的三格样子硬报两侧，与看界面的读数同一规矩。
        if (!(MenuLayout.classify(slots) instanceof MenuLayout.Supported supported)) {
            return Optional.empty();
        }
        List<Integer> containerIds = new ArrayList<>();
        List<SlotSnapshot> containerSnapshots = new ArrayList<>();
        for (int slot : supported.containerSlots()) {
            containerIds.add(slot);
            containerSnapshots.add(snapshot(menu, slot));
        }
        List<Integer> playerIds = new ArrayList<>();
        List<Integer> playerIndices = new ArrayList<>();
        List<SlotSnapshot> playerSnapshots = new ArrayList<>();
        for (int slot : supported.playerSlots()) {
            playerIds.add(slot);
            playerIndices.add(menu.getSlot(slot).getContainerSlot());
            playerSnapshots.add(snapshot(menu, slot));
        }
        return Optional.of(new MenuContent.Reading(channel, slots, List.copyOf(containerIds),
                List.copyOf(playerIds), List.copyOf(playerIndices), List.copyOf(containerSnapshots),
                List.copyOf(playerSnapshots)));
    }

    @Override public boolean busy() {
        PlayerContext context = contexts.get();
        return context == null || context.menuActions().hasPendingTransaction();
    }

    @Override public boolean cursorEmpty() {
        return !channel.cursorCarrying();
    }

    @Override public SlotSnapshot cursor() {
        return channel.cursor();
    }

    @Override public boolean quickMove(int slotId) {
        return channel.quickMove(slotId);
    }

    @Override public boolean click(int slotId, int button) {
        return channel.click(slotId, button);
    }

    // 结果格的货放不回结果格（结果格收不下玩家放的东西），收尾一律按原版关闭流程
    // 先放进背包装得下的一格再关；这里不登记来源格，与迁移前一字不差。
    @Override public void noteCursorTakenFrom(int slotId) {
    }

    @Override public Action closing() {
        return new MenuClose(channel, unusedSession());
    }

    @Override public void abandon() {
        if (channel.stillOpen()) {
            channel.requestClose();
        }
    }

    // 这份视图自己不持有会话：关界面由交易动作按它认领的会话收，这里给不出。
    private static MenuSessionSource unusedSession() {
        return new MenuSessionSource() {
            @Override public Optional<MenuSession> current() {
                return Optional.empty();
            }

            @Override public void renew() {
            }
        };
    }

    private static SlotSnapshot snapshot(AbstractContainerMenu menu, int slot) {
        var stack = menu.getSlot(slot).getItem();
        return stack.isEmpty() ? SlotSnapshot.empty() : SlotSnapshot.of(stack);
    }
}
