// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.behavior.menu.take.OutputLook;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.ability.machine.spi.ExchangePoint;
import org.maiwithu.maicraft.ability.machine.spi.MachineRole;
import org.maiwithu.maicraft.ability.machine.spi.MachineState;
import org.maiwithu.maicraft.ability.machine.spi.MachineType;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;

/**
 * 联动机器类型包装层对调用方的回答：模组活跃时登记时定下的信息与读数照常转发；
 * 停用后不再认领方块、读状态如实说读不到（原因写停用原因的标准说法）；
 * 还开着但运行中接口对不上时，同样如实说读不到（原因写对不上环节自己的说明），不让任务以内部错误收场。
 */
class CompatMachineTypeTest {

    @Test
    void 包装后保留收货实情() {
        OutputLook look = new OutputLook() {
            @Override public ActionStatus tick(TickContext tick) { return ActionStatus.done(); }
            @Override public String describe() { return "取出"; }
            @Override public int seen() { return 2; }
            @Override public int taken() { return 1; }
            @Override public List<String> notes() { return List.of("另一件还在机器里"); }
        };
        OutputLook wrapped = (OutputLook) CompatAction.of(module(), look);
        assertEquals(2, wrapped.seen());
        assertEquals(1, wrapped.taken());
        assertEquals(look.notes(), wrapped.notes());
    }

    private static final BlockPos AT = new BlockPos(1, 64, 1);

    /** 替身机器类型：被碰到就读出"好的"；碰 readings 会抛接口对不上，用来走降级路径。 */
    private static MachineType type(boolean broken) {
        return new MachineType() {
            @Override public String id() { return "testmod:press"; }
            @Override public String name() { return "测试压机"; }
            @Override public String modId() { return "testmod"; }
            @Override public MachineRole role() { return MachineRole.PROCESSING; }
            @Override public boolean covers(BlockState state) {
                if (broken) throw new ModApiMismatch("压机认方块的类对不上");
                return true;
            }
            @Override public List<ExchangePoint> exchangePoints(
                    BlockState state, BlockPos at) {
                return List.of();
            }
            @Override public MachineState state(BlockPos at) {
                if (broken) throw new ModApiMismatch("压机读数的类对不上");
                return MachineState.unknown("好的");
            }
            @Override public List<MachineState.Shown> output(BlockPos at) {
                if (broken) throw new ModApiMismatch("压机出口的类对不上");
                return List.of();
            }
        };
    }

    private static CompatModule module() {
        return new CompatModule("testmod", "测试模组") {
            @Override public void contribute(CompatRegistry registry) {
            }
        };
    }

    private static void disable(CompatModule module) {
        assertThrows(ModApiMismatch.class, () -> module.call("触发停用", () -> {
            throw new NoSuchMethodError("test.missingMethod");
        }));
    }

    @Test
    void 活跃时登记信息与读数照常转发() {
        MachineType wrapped = new CompatMachineType(module(), type(false));
        assertEquals("testmod:press", wrapped.id());
        assertEquals("测试压机", wrapped.name());
        assertEquals("testmod", wrapped.modId());
        assertEquals(MachineRole.PROCESSING, wrapped.role());
        assertTrue(wrapped.covers(null));
        assertEquals("好的", wrapped.state(AT).note());
    }

    @Test
    void 停用后不再认领_读状态写明停用原因() {
        CompatModule module = module();
        MachineType wrapped = new CompatMachineType(module, type(false));
        disable(module);
        assertFalse(wrapped.covers(null));
        MachineState state = wrapped.state(AT);
        assertEquals(MachineState.Activity.UNKNOWN, state.activity());
        assertEquals("测试模组的联动已停用：触发停用时模组的类或方法对不上：java.lang.NoSuchMethodError: test.missingMethod",
                state.note());
        assertTrue(wrapped.output(AT).isEmpty());
        assertTrue(wrapped.exchangePoints(null, AT).isEmpty());
    }

    @Test
    void 运行中接口对不上_读状态写明对不上的环节() {
        MachineType wrapped = new CompatMachineType(module(), type(true));
        assertFalse(wrapped.covers(null));
        MachineState state = wrapped.state(AT);
        assertEquals(MachineState.Activity.UNKNOWN, state.activity());
        assertEquals("压机读数的类对不上", state.note());
        assertTrue(wrapped.output(AT).isEmpty());
    }
}
