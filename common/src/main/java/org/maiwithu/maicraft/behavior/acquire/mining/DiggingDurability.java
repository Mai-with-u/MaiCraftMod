// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.mining;

import java.util.Optional;

import org.maiwithu.maicraft.behavior.acquire.cook.ReadsToolRequirements;
import org.maiwithu.maicraft.behavior.acquire.OffhandContents;
import org.maiwithu.maicraft.behavior.acquire.spi.ToolWear;
import org.maiwithu.maicraft.game.player.BackpackStack;
import org.maiwithu.maicraft.game.player.BackpackView;
import org.maiwithu.maicraft.kernel.ability.EstimationState;

/**
 * 一段挖掘的工具耐久账（纯判断）：这一段要挖几格，用身上哪件够格的工具挖（主背包在前、副手在后，
 * 第一件够格的算），它撑不撑得住；撑不住要现做几把。推演账记的是前面步骤磨掉的耐久与现做的把数，
 * 「还剩多少」从这里拿真身换算：真身减去磨掉的，现做的按一把满耐久补回（挖完手上已是新做那把）；
 * 账里没记过就是真身。每挖一格磨掉的耐久与一把新工具能挖多少格都按背包观察里现成的读数，不另写一份换算。
 * 身上没有够格的工具（要现做第一把）这条边界还没接，返回空，估算里不算做第一把工具的时间。
 */
public final class DiggingDurability {

    private DiggingDurability() {}

    /**
     * 这类方块身上那件够格的工具还剩多少次可用耐久：第一件够格的算（主背包在前、副手在后），
     * 按推演账里磨掉的与现做的换算，账里没记过的读真身；身上没有够格的工具为空。
     * 「一件工具还能挖几格」这份事实全仓从这一处读，动手、估算与顺路采集共用一把尺子。
     */
    public static Optional<Integer> heldToolUsesLeft(BackpackView backpack, OffhandContents offhand,
            ReadsToolRequirements tools, String blockType, EstimationState projection) {
        Optional<BackpackStack> held = firstSufficient(backpack, offhand, tools, blockType);
        if (held.isEmpty()) return Optional.empty();
        return Optional.of(remainingUses(held.get(), projection));
    }

    public static Optional<ToolWear> of(BackpackView backpack, OffhandContents offhand,
            ReadsToolRequirements tools, String blockType, int blocks, EstimationState projection) {
        Optional<BackpackStack> held = firstSufficient(backpack, offhand, tools, blockType);
        if (held.isEmpty()) return Optional.empty();
        String toolId = held.get().itemId();
        int usesLeft = remainingUses(held.get(), projection);
        // 新做一把同种工具能挖多少格按这件工具的满耐久读（原版里挖一格磨掉一格耐久）。
        int maxUses = held.get().maxDurability();
        int toMake = (int) ToolMaking.toolsNeeded(blocks, usesLeft, maxUses);
        return Optional.of(new ToolWear(toolId, blocks, toMake));
    }

    // 推演账里的磨损与现做把数折回「还剩多少」：真身减磨损，现做的按满耐久补回（换新刀后旧刀的账不压新刀）。
    private static int remainingUses(BackpackStack held, EstimationState projection) {
        int worn = projection.toolWear(held.itemId());
        int made = projection.toolsMade(held.itemId());
        return Math.max(0, held.durability() - worn + made * held.maxDurability());
    }

    // 动手时磨的是第一件够格的工具：主背包从前往后找，没有再看副手。
    private static Optional<BackpackStack> firstSufficient(BackpackView backpack, OffhandContents offhand,
            ReadsToolRequirements tools, String blockType) {
        for (BackpackStack stack : backpack.stacks()) {
            if (tools.sufficient(stack.itemId(), blockType)) return Optional.of(stack);
        }
        if (offhand == null) return Optional.empty();
        return offhand.heldInOffhand().filter(stack -> tools.sufficient(stack.itemId(), blockType));
    }
}
