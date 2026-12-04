// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.neoforge.compat.create;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import com.simibubi.create.AllDataComponents;
import com.simibubi.create.content.logistics.filter.AbstractFilterMenu;
import com.simibubi.create.content.logistics.filter.AttributeFilterWhitelistMode;
import com.simibubi.create.content.logistics.filter.FilterScreenPacket;
import com.simibubi.create.content.logistics.item.filter.attribute.ItemAttribute;
import com.simibubi.create.foundation.gui.menu.ClearMenuPacket;
import com.simibubi.create.foundation.gui.menu.IClearableMenu;
import net.minecraft.core.NonNullList;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.level.Level;

import org.maiwithu.maicraft.compat.create.CreateFilters;

/**
 * 读写机械动力过滤器的读写实现：规则读物品数据组件（FILTER_ITEMS、FILTER_ITEMS_BLACKLIST、FILTER_ITEMS_RESPECT_NBT、
 * ATTRIBUTE_FILTER_WHITELIST_MODE、ATTRIBUTE_FILTER_MATCHED_ATTRIBUTES）；改的时候经双端派发器走 FilterScreenPacket，
 * 清空在服务端直调 ClearMenuPacket 并同步菜单，客户端保持原清空逻辑。只翻译，不判断。
 */
public final class CreateFilterReads implements CreateFilters {

    private static final int SLOTS = 18;

    @Override public Optional<FilterRules> filter(ItemStack stack) {
        if (!is(stack, "create:filter")) return Optional.empty();
        NonNullList<ItemStack> items = NonNullList.withSize(SLOTS, ItemStack.EMPTY);
        stack.getOrDefault(AllDataComponents.FILTER_ITEMS, ItemContainerContents.EMPTY).copyInto(items);
        List<String> ids = new ArrayList<>();
        for (ItemStack item : items) ids.add(item.isEmpty() ? "" : BuiltInRegistries.ITEM.getKey(item.getItem()).toString());
        return Optional.of(new FilterRules(ids, stack.getOrDefault(AllDataComponents.FILTER_ITEMS_BLACKLIST, false),
                stack.getOrDefault(AllDataComponents.FILTER_ITEMS_RESPECT_NBT, false)));
    }

    @Override public Optional<AttributeRules> attributeFilter(ItemStack stack) {
        if (!is(stack, "create:attribute_filter")) return Optional.empty();
        AttributeFilterWhitelistMode mode = stack.getOrDefault(AllDataComponents.ATTRIBUTE_FILTER_WHITELIST_MODE,
                AttributeFilterWhitelistMode.WHITELIST_DISJ);
        List<String> attributes = new ArrayList<>();
        for (ItemAttribute.ItemAttributeEntry entry : stack.getOrDefault(AllDataComponents.ATTRIBUTE_FILTER_MATCHED_ATTRIBUTES,
                List.<ItemAttribute.ItemAttributeEntry>of())) {
            attributes.add(entry.attribute().format(entry.inverted()).getString());
        }
        String name = switch (mode) {
            case WHITELIST_CONJ -> "all";
            case BLACKLIST -> "deny";
            default -> "any";
        };
        return Optional.of(new AttributeRules(name, attributes));
    }

    @Override public boolean filterMenuOpen(Player player) {
        return player != null && player.containerMenu instanceof AbstractFilterMenu;
    }

    @Override public void setFilterSlot(int slot, String itemId) {
        setFilterSlot(null, slot, itemId);
    }

    @Override public void setFilterSlot(Player player, int slot, String itemId) {
        Level level = CreatePackets.resolveLevel(player);
        if (level == null) return;
        ItemStack item = itemId.isEmpty() ? ItemStack.EMPTY
                : BuiltInRegistries.ITEM.getOptional(ResourceLocation.parse(itemId)).map(ItemStack::new).orElse(ItemStack.EMPTY);
        CompoundTag tag = new CompoundTag();
        tag.putInt("Slot", slot);
        tag.put("Item", item.saveOptional(level.registryAccess()));
        CreatePackets.dispatch(player, new FilterScreenPacket(FilterScreenPacket.Option.UPDATE_FILTER_ITEM, tag));
    }

    @Override public void pressFilterButton(String button) {
        pressFilterButton(null, button);
    }

    @Override public void pressFilterButton(Player player, String button) {
        FilterScreenPacket.Option option = switch (button) {
            case "deny" -> FilterScreenPacket.Option.BLACKLIST;
            case "match_components" -> FilterScreenPacket.Option.RESPECT_DATA;
            case "ignore_components" -> FilterScreenPacket.Option.IGNORE_DATA;
            case "all" -> FilterScreenPacket.Option.WHITELIST2;
            default -> FilterScreenPacket.Option.WHITELIST;
        };
        CreatePackets.dispatch(player, new FilterScreenPacket(option));
    }

    @Override public Optional<List<String>> addAttribute(String sampleItem, String fragment, boolean inverted) {
        return addAttribute(null, sampleItem, fragment, inverted);
    }

    // 照界面那样：样本物品的全部属性里挑文字包含片段的第一条，发 ADD_TAG / ADD_INVERTED_TAG。
    @Override public Optional<List<String>> addAttribute(Player player, String sampleItem, String fragment,
            boolean inverted) {
        Level level = CreatePackets.resolveLevel(player);
        if (level == null) return Optional.of(List.of());
        ItemStack sample = BuiltInRegistries.ITEM.getOptional(ResourceLocation.tryParse(sampleItem))
                .map(ItemStack::new).orElse(ItemStack.EMPTY);
        List<String> options = new ArrayList<>();
        if (sample.isEmpty()) return Optional.of(options);
        String wanted = fragment.toLowerCase(Locale.ROOT);
        for (ItemAttribute attribute : ItemAttribute.getAllAttributes(sample, level)) {
            String text = attribute.format(false).getString();
            options.add(text);
            if (!text.toLowerCase(Locale.ROOT).contains(wanted)) continue;
            CompoundTag tag = ItemAttribute.saveStatic(attribute, level.registryAccess());
            CreatePackets.dispatch(player, new FilterScreenPacket(inverted
                    ? FilterScreenPacket.Option.ADD_INVERTED_TAG : FilterScreenPacket.Option.ADD_TAG, tag));
            return Optional.empty();
        }
        return Optional.of(options);
    }

    @Override public void clearFilter() {
        clearFilter(null);
    }

    // 清空过滤器：服务端直调 ClearMenuPacket 并同步菜单，客户端保持原清空与发包逻辑。
    @Override public void clearFilter(Player player) {
        Player resolved = CreatePackets.resolvePlayer(player);
        if (resolved == null || !(resolved.containerMenu instanceof IClearableMenu clearable)) return;
        if (resolved instanceof ServerPlayer serverPlayer) {
            ClearMenuPacket.INSTANCE.handle(serverPlayer);
            serverPlayer.containerMenu.broadcastChanges();
            return;
        }
        clearable.clearContents();
        clearable.sendClearPacket();
    }

    private static boolean is(ItemStack stack, String id) {
        return !stack.isEmpty() && BuiltInRegistries.ITEM.getKey(stack.getItem()).toString().equals(id);
    }
}
