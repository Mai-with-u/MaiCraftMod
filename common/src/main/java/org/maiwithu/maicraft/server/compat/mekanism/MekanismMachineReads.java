// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.server.compat.mekanism;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;

/**
 * 在服务端读通用机械一格机器或发电机运行读数的接口：在不在干活、加工进度、电量缓冲、物品格里现在有什么。
 * 这些在双端机器方块实体上都有，客户端不开界面读不到，经只读操作 mekanism.machine 按格回答。
 * 只用 Minecraft 与 Java 的类型；直接调 Mekanism 机器类的读写实现在 NeoForge 模块里，测试里用替身。
 */
public interface MekanismMachineReads {

    /** 这一格机器的运行读数；这一格不是通用机械的机器（没加载、是管道、是别的方块）给空。 */
    Optional<MachineRuntime> machine(ServerLevel level, BlockPos at);

    /**
     * 一台机器服务端读到的运行读数。
     *
     * @param working  在不在干活：机器自己的工作标志，加工机在加工、发电机在发电时为真
     * @param progress 当前这一份做到几成（0 到 1）；不是加工机类（发电机、能量立方）没有进度，为空
     * @param energy   电量缓冲（按 FE，和能量网读数同一口径）；这台机器没有电量容器时为空
     * @param slots    各格现在的内容，按格子的角色分组；界面上有这一类格就有一组，格里空着列表为空
     */
    record MachineRuntime(boolean working, Optional<Double> progress, Optional<Energy> energy,
                          List<Slots> slots, Optional<Contents> contents) {

        public MachineRuntime {
            Objects.requireNonNull(progress, "progress");
            Objects.requireNonNull(energy, "energy");
            slots = List.copyOf(slots);
            Objects.requireNonNull(contents, "contents");
        }
    }

    /** 一只罐的实测值，空罐也有容量。 */
    record Tank(String id, long stored, long capacity) {}

    /** 供水设备有流体罐，分离器另外有左右两个产气罐和自动弹出开关。 */
    record Contents(Tank fluid, Optional<Separation> separation) {}

    /** 左右顺序按机器面板，对应侧面设置中的第一、第二输出。 */
    record Separation(Tank left, Tank right, boolean ejecting) {}

    /** 电量缓冲：存量与上限，按 FE。 */
    record Energy(long stored, long max) {
    }

    /**
     * 一组同类格现在的内容。
     *
     * @param kind   格子的角色：input 输入格、output 输出格、power 电池格、extra 附加格（发电机的燃料格是这一类）
     * @param stacks 格里现在的每一叠；组里全空着时为空列表——这说明这一组格确实是空的，和"没读到"是两回事
     */
    record Slots(String kind, List<Stack> stacks) {

        public Slots {
            Objects.requireNonNull(kind, "kind");
            stacks = List.copyOf(stacks);
        }
    }

    /** 格里的一叠东西：物品的注册 ID 与件数。 */
    record Stack(String itemId, int count) {

        public Stack {
            Objects.requireNonNull(itemId, "itemId");
        }
    }
}
