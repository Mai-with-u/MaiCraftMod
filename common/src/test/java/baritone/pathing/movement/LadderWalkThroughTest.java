// SPDX-License-Identifier: GPL-3.0-only
package baritone.pathing.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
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
 * 同时保持脚手架、含水梯子、显式避开名单的原有约束以及 BlockPassability 共享判定不被放宽。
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
    void 脚手架带实心顶面不被梯子放行误伤() {
        BlockState scaffolding = Blocks.SCAFFOLDING.defaultBlockState();
        assertFalse(MovementHelper.isClimbable(scaffolding.getBlock()),
                "脚手架有实心顶面，不能并入贴墙可攀爬放行集合");
        assertNotEquals(Ternary.YES, MovementHelper.canWalkThroughBlockState(scaffolding, List.of()),
                "脚手架不能跳过碰撞箱直接判为可穿行");
    }

    @Test
    void 含水梯子仍走流体判定而非干梯子直通() {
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
