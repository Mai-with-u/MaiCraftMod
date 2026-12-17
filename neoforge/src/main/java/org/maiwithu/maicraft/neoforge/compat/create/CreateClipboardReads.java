// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.neoforge.compat.create;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import com.simibubi.create.AllDataComponents;
import com.simibubi.create.content.equipment.clipboard.ClipboardContent;
import com.simibubi.create.content.equipment.clipboard.ClipboardEditPacket;
import com.simibubi.create.content.equipment.clipboard.ClipboardEntry;
import com.simibubi.create.content.equipment.clipboard.ClipboardOverrides.ClipboardType;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;

import org.maiwithu.maicraft.compat.create.CreateClipboards;

/**
 * 机械动力剪贴板的读写实现：内容读物品数据组件 CLIPBOARD_CONTENT（客户端同步到了，直接读），
 * 写经 Create 自己的编辑包 ClipboardEditPacket（只按快捷栏格写手上的那只；目标坐标那条路这里不走，
 * 剪贴板归 machine_configure 对手上物品设置），内容为 null 即清空。只翻译，不判断。
 */
public final class CreateClipboardReads implements CreateClipboards {

    @Override public Optional<Content> content(ItemStack stack) {
        if (stack.isEmpty() || !BuiltInRegistries.ITEM.getKey(stack.getItem()).toString().equals("create:clipboard")) {
            return Optional.empty();
        }
        // 没有内容组件的也是一只空剪贴板：按空内容给，不按"读不到"。
        ClipboardContent raw = stack.getOrDefault(AllDataComponents.CLIPBOARD_CONTENT, ClipboardContent.EMPTY);
        List<List<Entry>> pages = new ArrayList<>();
        for (List<ClipboardEntry> page : raw.pages()) {
            List<Entry> entries = new ArrayList<>();
            for (ClipboardEntry entry : page) {
                String icon = entry.icon.isEmpty() ? null
                        : BuiltInRegistries.ITEM.getKey(entry.icon.getItem()).toString();
                entries.add(new Entry(entry.checked, entry.text.getString(), icon, entry.itemAmount));
            }
            pages.add(entries);
        }
        return Optional.of(new Content(pages, raw.readOnly(), raw.previouslyOpenedPage()));
    }

    @Override public void submitEdit(Player player, int hotbarSlot, Content content) {
        // 类型：写了内容的置 WRITTEN（模型换字样）；清空发 null，服务端直接移除内容组件。
        ClipboardContent raw;
        if (content == null || content.pages().isEmpty()) {
            raw = null;
        } else {
            List<List<ClipboardEntry>> pages = new ArrayList<>();
            for (List<Entry> page : content.pages()) {
                List<ClipboardEntry> entries = new ArrayList<>();
                for (Entry entry : page) {
                    ClipboardEntry translated = new ClipboardEntry(entry.checked(), Component.literal(entry.text()));
                    if (entry.iconItem() != null && !entry.iconItem().isEmpty()) {
                        BuiltInRegistries.ITEM.getOptional(ResourceLocation.parse(entry.iconItem()))
                                .ifPresent(item -> translated.displayItem(new ItemStack(item), entry.itemAmount()));
                    }
                    entries.add(translated);
                }
                pages.add(entries);
            }
            raw = new ClipboardContent(ClipboardType.WRITTEN, pages, content.readOnly(),
                    content.previouslyOpenedPage(), Optional.empty());
        }
        CreatePackets.dispatch(player, new ClipboardEditPacket(hotbarSlot, raw, null));
    }
}
