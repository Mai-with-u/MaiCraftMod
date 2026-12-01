// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.construction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.interaction.HoldsSneak;
import org.maiwithu.maicraft.behavior.interaction.Interactions;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;

/** 施工出手双端构造单测：核对直接传入潜行接缝时，仅在需潜行放置分支经连续潜行包装。 */
class LiveClicksTest {

    @BeforeAll
    static void bootstrapRegistries() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void dualSideConstructorWrapsSneakOnlyWhenPlacementNeedsSneak() {
        AtomicInteger inARowCount = new AtomicInteger();
        Action wrappedSentinel = new Action() {
            @Override public ActionStatus tick(TickContext context) { return ActionStatus.done(); }
            @Override public String describe() { return "测试连续潜行包装"; }
        };
        HoldsSneak sneak = new HoldsSneak() {
            @Override public Action sneaking(Action inner) { return inner; }
            @Override public Action sneakingInARow(Action inner) {
                inARowCount.incrementAndGet();
                return wrappedSentinel;
            }
        };

        LiveClicks clicks = new LiveClicks(new Interactions(null), sneak);
        BlockPos pos = new BlockPos(1, 64, 1);
        PlannedCell cell = PlannedCell.block(pos, Blocks.STONE.defaultBlockState(), Set.of());
        PlacementPrediction.Placement placement = new PlacementPrediction.Placement(
                new BlockPos(1, 63, 1), Direction.UP, Blocks.STONE.defaultBlockState(), true);
        PlacementConfirmation confirmation = new PlacementConfirmation(
                cell, Map.of(pos, Blocks.AIR.defaultBlockState()), Blocks.STONE.defaultBlockState(), 1);

        // 需要潜行点击会开界面的支撑格时，通过 HoldsSneak.sneakingInARow 包装。
        ConstructionSeams.Clicks.Click sneakingClick = clicks.place(cell, placement, true, confirmation);
        assertSame(wrappedSentinel, sneakingClick.action());
        assertEquals(1, inARowCount.get());

        // 普通放置无需潜行时，直接返回底层交互动作。
        ConstructionSeams.Clicks.Click standingClick = clicks.place(cell, placement, false, confirmation);
        assertNotSame(wrappedSentinel, standingClick.action());
        assertEquals(1, inARowCount.get());
    }
}
