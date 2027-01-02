// SPDX-License-Identifier: GPL-3.0-only
package baritone.pathing.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import baritone.pathing.precompute.Ternary;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * 脚手架作为攀爬结构的三条寻路事实：柱格身体占得住（按可穿行放行）、顶面按站立支撑放行、
 * 柱内与梯子同一套按住跳逐格上升、不依赖垫料。贴墙可攀爬放行集合（isClimbable）仍不收脚手架：
 * 那一份还管沿墙穿行的放行，脚手架的碰撞外形按来向变化，穿行与支撑都按方块点名单独认。
 */
class ScaffoldingSupportTest {

    @BeforeAll
    static void bootMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void 脚手架顶面按站立支撑放行() {
        assertEquals(Ternary.YES,
                MovementHelper.canWalkOnBlockState(Blocks.SCAFFOLDING.defaultBlockState(), false, false, false, true),
                "柱内与柱顶人都踩得住；无实体上下文读出的碰撞外形顶面开口，按形状判断会说站不住，所以按方块点名放行");
    }

    @Test
    void 柱内攀爬判据认脚手架与贴墙梯类() {
        assertTrue(MovementHelper.isColumnClimbable(Blocks.SCAFFOLDING));
        assertTrue(MovementHelper.isColumnClimbable(Blocks.LADDER));
        assertTrue(MovementHelper.isColumnClimbable(Blocks.VINE));
        assertFalse(MovementHelper.isColumnClimbable(Blocks.STONE),
                "普通方块不在柱内攀爬判据里，照旧走垫料分支");
    }

    @Test
    void 贴墙攀爬集合仍不收脚手架_柱格按点名单独放行() {
        assertFalse(MovementHelper.isClimbable(Blocks.SCAFFOLDING),
                "沿墙穿行的放行集合不收脚手架：实心顶面的支撑由站立判断按方块单独认");
        assertEquals(Ternary.YES, MovementHelper.canWalkThroughBlockState(Blocks.SCAFFOLDING.defaultBlockState(), List.of()),
                "柱格是身体占得住的攀爬格，按方块点名放行，不靠四周立柱外形的形状判断");
    }

    @Test
    void 无实体上下文读出的脚手架碰撞外形不为空() {
        assertFalse(Blocks.SCAFFOLDING.defaultBlockState()
                        .getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).isEmpty(),
                "不带实体上下文时读到四周立柱的外形（非空）：站立支撑与柱格穿行都要按方块点名放行，不能靠形状兜底");
    }
}
