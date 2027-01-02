// SPDX-License-Identifier: GPL-3.0-only
package baritone.pathing.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import baritone.pathing.precompute.Ternary;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LadderBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.navigation.util.BlockPassability;

/**
 * 梯子与藤蔓穿行回归测试：确保 Baritone 规划与执行期沿梯井上下时不再因贴墙碰撞箱试图破坏梯子，
 * 同时保持脚手架、含水梯子、显式避开名单的原有约束以及 BlockPassability 共享判断不被放宽。
 */
class LadderWalkThroughTest {

    @BeforeAll
    static void 引导注册表() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void 干梯子四个朝向均允许穿行_且仍保持非完全无阻与共享碰撞箱不变() {
        for (Direction facing : Direction.Plane.HORIZONTAL) {
            BlockState ladder = Blocks.LADDER.defaultBlockState().setValue(LadderBlock.FACING, facing);
            assertEquals(Ternary.YES, MovementHelper.canWalkThroughBlockState(ladder, List.of()),
                    "干梯子应显式放行，防止执行期 prepared() 试图挖梯子：" + facing);
            assertEquals(Ternary.NO, MovementHelper.fullyPassableBlockState(ladder),
                    "梯子会减缓移动，仍不应视为完全无阻方块");
            assertEquals(Ternary.YES, MovementHelper.canWalkOnBlockState(ladder, false, false, false, true),
                    "梯子仍可作为上下攀爬支撑格");
            assertFalse(BlockPassability.hasPassableEmptyCollision(EmptyBlockGetter.INSTANCE, BlockPos.ZERO, ladder),
                    "共享 BlockPassability 不应放行贴墙非空碰撞箱");
        }
    }

    @Test
    void 藤蔓家族允许穿行攀爬() {
        assertEquals(Ternary.YES, MovementHelper.canWalkThroughBlockState(Blocks.VINE.defaultBlockState(), List.of()));
        assertEquals(Ternary.YES, MovementHelper.canWalkThroughBlockState(Blocks.WEEPING_VINES.defaultBlockState(), List.of()));
        assertEquals(Ternary.YES, MovementHelper.canWalkThroughBlockState(Blocks.WEEPING_VINES_PLANT.defaultBlockState(), List.of()));
        assertEquals(Ternary.YES, MovementHelper.canWalkThroughBlockState(Blocks.TWISTING_VINES.defaultBlockState(), List.of()));
        assertEquals(Ternary.YES, MovementHelper.canWalkThroughBlockState(Blocks.TWISTING_VINES_PLANT.defaultBlockState(), List.of()));
    }

    @Test
    void 脚手架柱格按攀爬结构放行且不并入贴墙集合() {
        BlockState scaffolding = Blocks.SCAFFOLDING.defaultBlockState();
        assertFalse(MovementHelper.isClimbable(scaffolding.getBlock()),
                "贴墙可攀爬放行集合仍不收脚手架：实心顶面的支撑由站立判断按方块单独认");
        assertEquals(Ternary.YES, MovementHelper.canWalkThroughBlockState(scaffolding, List.of()),
                "柱格是身体占得住的攀爬格（原版归入 climbable，柱内没有碰撞）：按可穿行放行，路线才进得了脚手架柱");
        assertEquals(Ternary.YES, MovementHelper.canWalkOnBlockState(scaffolding, false, false, false, true),
                "脚手架顶面站得住人：站立支撑按方块点名认，不靠碰撞外形（无实体上下文读出的是四周立柱的外形）");
    }

    @Test
    void 含水梯子仍走流体判断而非干梯子直通() {
        BlockState waterloggedLadder = Blocks.LADDER.defaultBlockState()
                .setValue(LadderBlock.WATERLOGGED, true);
        assertEquals(Ternary.MAYBE, MovementHelper.canWalkThroughBlockState(waterloggedLadder, List.of()),
                "含水梯子必须先走流体检查，避免把水下或流水梯子误判成干梯子");
        assertTrue(MovementHelper.isClimbable(waterloggedLadder.getBlock()));
    }

    @Test
    void 显式避开名单仍优先拦截梯子() {
        BlockState ladder = Blocks.LADDER.defaultBlockState();
        assertEquals(Ternary.NO, MovementHelper.canWalkThroughBlockState(ladder, List.of(Blocks.LADDER)),
                "配置显式将梯子加入避开名单时应继续遵守");
    }
}
