// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap.serverbot;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.function.Supplier;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import org.maiwithu.maicraft.behavior.acquire.trade.ReadsTradeMenu;
import org.maiwithu.maicraft.behavior.acquire.trade.TradeOffers;
import org.maiwithu.maicraft.behavior.menu.client.ClientMenuSlots;
import org.maiwithu.maicraft.behavior.menu.layout.MenuLayout;
import org.maiwithu.maicraft.behavior.menu.layout.MenuLayouts;
import org.maiwithu.maicraft.behavior.menu.OpenScreen;
import org.maiwithu.maicraft.behavior.menu.ReadsOpenScreen;
import org.maiwithu.maicraft.game.menu.ScreenOpening;
import org.maiwithu.maicraft.game.player.PlayerContext;

/**
 * 纯服务端角色的当前界面只读的读取接口：直接读 {@link ServerPlayer#containerMenu} 与光标物品，零客户端界面依赖。
 * 常规背包且光标为空时返回空（{@code observe(what="menu")} 报 {@code open=false}），
 * 打开外部容器菜单时按联动登记的 {@link MenuLayouts} 判断两侧并汇总容器侧槽位内容。
 */
final class ServerBotOpenScreenReads implements ReadsOpenScreen {

    private final Supplier<PlayerContext> contexts;
    private final MenuLayouts layouts;

    ServerBotOpenScreenReads(Supplier<PlayerContext> contexts) {
        this(contexts, MenuLayouts.VANILLA);
    }

    ServerBotOpenScreenReads(Supplier<PlayerContext> contexts, MenuLayouts layouts) {
        this.contexts = Objects.requireNonNull(contexts, "contexts");
        this.layouts = Objects.requireNonNull(layouts, "layouts");
    }

    /** 未接入交易报价读取时的只读空交易读取接口（测试兜底用）。 */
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
        ClientMenuSlots slots = new ClientMenuSlots(contexts);
        String type = slots.menuTypeId();
        OpenScreen.Kind kind = MenuLayout.kindOf(type);
        String menuType = type.isEmpty() ? null : type;
        MenuLayout.Layout classified = layouts.classify(slots);
        if (classified instanceof MenuLayout.Unsupported unsupported) {
            // 交易界面不按格子列，报价由 ClientTradeMenuReads 另读；其他未证明布局的界面如实不猜。
            String unread = kind == OpenScreen.Kind.TRADE
                    ? "交易界面不按格子列，卖什么看报价"
                    : "认不出这种界面两侧怎么分，不列里面的东西";
            return Optional.of(new OpenScreen(
                    kind, menuType, null, unsupported.reason(), null, unread, cursor, ScreenOpening.OpenedBy.TASK));
        }
        // 服务端菜单内容本身就是权威最新值，按布局分出的容器侧槽位直接汇总。
        MenuLayout.Supported supported = (MenuLayout.Supported) classified;
        OpenScreen.Contents contents = readContainerSlots(menu, supported.containerSlots());
        return Optional.of(new OpenScreen(
                kind, menuType, null, null, contents, null, cursor, ScreenOpening.OpenedBy.TASK));
    }

    private static OpenScreen.Contents readContainerSlots(AbstractContainerMenu menu, List<Integer> containerSlots) {
        Map<String, Integer> merged = new LinkedHashMap<>();
        int emptySlots = 0;
        for (int slotIndex : containerSlots) {
            if (slotIndex < 0 || slotIndex >= menu.slots.size()) {
                emptySlots++;
                continue;
            }
            ItemStack stack = menu.getSlot(slotIndex).getItem();
            if (stack.isEmpty()) {
                emptySlots++;
            } else {
                merged.merge(itemId(stack), stack.getCount(), Integer::sum);
            }
        }
        List<OpenScreen.ItemCount> items = new ArrayList<>(merged.size());
        merged.forEach((id, count) -> items.add(new OpenScreen.ItemCount(id, count)));
        return new OpenScreen.Contents(items, containerSlots.size(), emptySlots);
    }

    private static OpenScreen.ItemCount itemCount(ItemStack stack) {
        return stack == null || stack.isEmpty() ? null : new OpenScreen.ItemCount(itemId(stack), stack.getCount());
    }

    private static String itemId(ItemStack stack) {
        return BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
    }
}
