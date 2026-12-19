// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.mining;

import java.util.Optional;

import org.maiwithu.maicraft.behavior.acquire.cook.ReadsToolRequirements;
import org.maiwithu.maicraft.behavior.acquire.engine.OffhandContents;
import org.maiwithu.maicraft.behavior.acquire.spi.ToolWear;
import org.maiwithu.maicraft.game.player.BackpackStack;
import org.maiwithu.maicraft.game.player.BackpackView;
import org.maiwithu.maicraft.kernel.ability.EstimationState;

/**
 * 一段挖掘的工具耐久账（纯判断）：这一段要挖几格，用身上哪件够格的工具挖（主背包在前、副手在后，
 * 第一件够格的算），它撑不撑得住；撑不住要现做几把、挖完身上那件（含新做的最后一把）还剩多少耐久。
 * 剩余耐久按推演账里扣过的算，前面步骤没用过这件工具才读此刻真身；每挖一格磨掉的耐久与一把新工具
 * 能挖多少格都按背包观察里现成的读数，不另写一份换算。身上没有够格的工具（要现做第一把）这条边界
 * 还没接，返回空，估算里不算做第一把工具的时间。
 */
public final class DiggingDurability {

    private DiggingDurability() {}

    public static Optional<ToolWear> of(BackpackView backpack, OffhandContents offhand,
            ReadsToolRequirements tools, String blockType, int blocks, EstimationState projection) {
        Optional<BackpackStack> held = Optional.empty();
        for (BackpackStack stack : backpack.stacks()) {
            if (tools.sufficient(stack.itemId(), blockType)) {
                held = Optional.of(stack);
                break;
            }
        }
        if (held.isEmpty() && offhand != null) {
            held = offhand.heldInOffhand().filter(stack -> tools.sufficient(stack.itemId(), blockType));
        }
        if (held.isEmpty()) return Optional.empty();
        String toolId = held.get().itemId();
        int usesLeft = projection.toolUsesLeft(toolId).orElse(held.get().durability());
        // 新做一把同种工具能挖多少格按这件工具的满耐久读（原版里挖一格磨掉一格耐久）。
        int maxUses = held.get().maxDurability();
        int toMake = (int) ToolMaking.toolsNeeded(blocks, usesLeft, maxUses);
        int after = toMake > 0 ? maxUses * toMake - (blocks - usesLeft) : usesLeft - blocks;
        return Optional.of(new ToolWear(toolId, blocks, toMake, Math.max(0, after)));
    }
}
