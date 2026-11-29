// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.player;

import java.util.Objects;
import java.util.Optional;

import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;

/**
 * 读真实角色的装备栏：每次读取都是当下的一张快照，不缓存。
 *
 * <p>主手读选中的快捷栏格，副手与四格护甲读各自的装备栏格；
 * 每格交给与背包视图同一份快照逻辑，分类标记不各读各的。
 */
public final class ClientEquipmentView implements ReadsEquipment {

    private final Player player;

    public ClientEquipmentView(Player player) {
        this.player = Objects.requireNonNull(player, "player");
    }

    @Override
    public Optional<BackpackStack> slot(GearSlotName name) {
        ItemStack stack = player.getItemBySlot(vanillaSlot(name));
        return stack.isEmpty() ? Optional.empty() : Optional.of(ClientBackpackView.snapshot(stack));
    }

    /** 本项目的栏位名对应的原版栏位：一一对应，全仓只在这里映射一次（寻死按原件收护甲也用它）。 */
    public static EquipmentSlot vanillaSlot(GearSlotName name) {
        return switch (name) {
            case MAINHAND -> EquipmentSlot.MAINHAND;
            case OFFHAND -> EquipmentSlot.OFFHAND;
            case HEAD -> EquipmentSlot.HEAD;
            case CHEST -> EquipmentSlot.CHEST;
            case LEGS -> EquipmentSlot.LEGS;
            case FEET -> EquipmentSlot.FEET;
        };
    }
}
