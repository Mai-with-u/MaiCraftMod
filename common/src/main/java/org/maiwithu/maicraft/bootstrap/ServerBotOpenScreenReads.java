// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.function.Supplier;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import org.maiwithu.maicraft.behavior.acquire.trade.ReadsTradeMenu;
import org.maiwithu.maicraft.behavior.acquire.trade.TradeOffers;
import org.maiwithu.maicraft.behavior.menu.MenuLayout;
import org.maiwithu.maicraft.behavior.menu.OpenScreen;
import org.maiwithu.maicraft.behavior.menu.ReadsOpenScreen;
import org.maiwithu.maicraft.game.menu.ScreenOpening;
import org.maiwithu.maicraft.game.player.PlayerContext;

/**
 * 纯服务端角色的当前界面只读端：直接读 {@link ServerPlayer#containerMenu} 与光标物品，零客户端界面依赖。
 * 常规背包且光标为空时返回空（{@code observe(what="menu")} 报 {@code open=false}），
 * 打开外部容器菜单时按菜单类型与非玩家侧槽位汇总容器内容。
 */
final class ServerBotOpenScreenReads implements ReadsOpenScreen {

    private final Supplier<PlayerContext> contexts;

    ServerBotOpenScreenReads(Supplier<PlayerContext> contexts) {
        this.contexts = Objects.requireNonNull(contexts, "contexts");
    }

    /** 纯服务端暂未接入交易报价读取时的只读空交易读端。 */
    static ReadsTradeMenu noTradeMenu() {
        return new ReadsTradeMenu() {
            @Override public Optional<List<TradeOffers.View>> offers() { return Optional.empty(); }
            @Override public Optional<TradeOffers.SlotContent> slot(int index) { return Optional.empty(); }
            @Override public OptionalInt stashSlot() { return OptionalInt.empty(); }
        };
    }

    @Override
    public Optional<OpenScreen> current() {
        PlayerContext context = contexts.get();
        if (context == null || !(context.player() instanceof ServerPlayer player)) {
            return Optional.empty();
        }
        AbstractContainerMenu menu = player.containerMenu;
        if (menu == null) {
            return Optional.empty();
        }
        OpenScreen.ItemCount cursor = itemCount(menu.getCarried());
        // 纯服务端角色停留在常规背包且光标上没有抓起物品时，视为未打开任何界面。
        if (menu == player.inventoryMenu) {
            if (cursor == null) {
                return Optional.empty();
            }
            return Optional.of(new OpenScreen(
                    OpenScreen.Kind.INVENTORY,
                    null,
                    null,
                    null,
                    null,
                    "这是角色自己的背包界面，背包里有什么看 observe(self)",
                    cursor,
                    ScreenOpening.OpenedBy.TASK));
        }
        String menuType = menuTypeId(menu);
        OpenScreen.Kind kind = MenuLayout.kindOf(menuType);
        if (kind == OpenScreen.Kind.TRADE) {
            return Optional.of(new OpenScreen(
                    kind, menuType, null, null, null,
                    "交易界面不按格子列，纯服务端暂未接入交易报价读取", cursor, ScreenOpening.OpenedBy.TASK));
        }
        OpenScreen.Contents contents = readContainerSide(player, menu);
        if (contents == null) {
            return Optional.of(new OpenScreen(
                    kind, menuType, null, null, null,
                    "当前菜单没有可区分的容器侧槽位", cursor, ScreenOpening.OpenedBy.TASK));
        }
        return Optional.of(new OpenScreen(
                kind, menuType, null, null, contents, null, cursor, ScreenOpening.OpenedBy.TASK));
    }

    private static OpenScreen.Contents readContainerSide(ServerPlayer player, AbstractContainerMenu menu) {
        Map<String, Integer> merged = new LinkedHashMap<>();
        int totalSlots = 0;
        int emptySlots = 0;
        for (Slot slot : menu.slots) {
            if (slot.container == player.getInventory()) {
                continue;
            }
            totalSlots++;
            ItemStack stack = slot.getItem();
            if (stack.isEmpty()) {
                emptySlots++;
            } else {
                merged.merge(itemId(stack), stack.getCount(), Integer::sum);
            }
        }
        if (totalSlots == 0) {
            return null;
        }
        List<OpenScreen.ItemCount> items = new ArrayList<>(merged.size());
        merged.forEach((id, count) -> items.add(new OpenScreen.ItemCount(id, count)));
        return new OpenScreen.Contents(items, totalSlots, emptySlots);
    }

    private static String menuTypeId(AbstractContainerMenu menu) {
        try {
            ResourceLocation key = BuiltInRegistries.MENU.getKey(menu.getType());
            return key == null ? null : key.toString();
        } catch (UnsupportedOperationException unregistered) {
            return null;
        }
    }

    private static OpenScreen.ItemCount itemCount(ItemStack stack) {
        return stack == null || stack.isEmpty() ? null : new OpenScreen.ItemCount(itemId(stack), stack.getCount());
    }

    private static String itemId(ItemStack stack) {
        return BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
    }
}
