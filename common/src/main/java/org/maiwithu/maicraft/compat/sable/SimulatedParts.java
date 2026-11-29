// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.sable;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.AABB;

/**
 * Simulated（物理组装器、无线红石打字机、舵轮这些载具部件）的读写接缝：玩家能做的原生操作。只翻译，不判断。
 */
public interface SimulatedParts {

    /**
     * 拉一次物理组装器的杆：和玩家按住右键把杆拉到底、松手时发的一样；组装器在世界里就组装、在结构上就拆回。
     *
     * @param at 组装器所在格：在世界里是世界坐标，在结构上是结构地块里的坐标
     */
    void pullAssembler(BlockPos at);

    /** 结构上一台无线红石打字机绑了频率的键（GLFW 键码）；那一格不是无线红石打字机、地块没加载为 null。 */
    Set<Integer> typewriterKeys(ClientLevel level, String structureId, BlockPos local);

    /**
     * 结构上那台无线红石打字机每个绑了频率的键：往哪一对频率发，给的收端候选里哪几格收这一对。
     * 机械动力的无线红石链路只算切到接收的。那一格不是无线红石打字机、地块没加载为 null。
     *
     * @param receivers 结构上的收端候选（地块坐标）
     */
    List<KeyLink> typewriterLinks(ClientLevel level, String structureId, BlockPos local, List<BlockPos> receivers);

    /**
     * 一个键的频率与收它的收端。
     *
     * @param key       键码
     * @param first     第一格频率物品的 ID（空着为 minecraft:air）
     * @param second    第二格频率物品的 ID
     * @param receivers 收这一对频率的收端所在格（地块坐标）
     */
    record KeyLink(int key, String first, String second, List<BlockPos> receivers) {
        public KeyLink {
            receivers = List.copyOf(receivers);
        }
    }

    /**
     * 一台无线红石打字机每个绑了频率的键往哪一对频率发：键码 → 两格频率物品的 ID（空着为 minecraft:air）。
     * 那一格不是无线红石打字机、没加载为 null。
     *
     * @param structureId 在哪个结构上；在世界里（还没组装）为 null，这时 local 就是世界坐标
     */
    Map<Integer, List<String>> typewriterBindings(ClientLevel level, String structureId, BlockPos local);

    /**
     * 存一台无线红石打字机的整张键表：和在它的绑键界面里改好保存时发的一样（原样换掉整张表，所以要带上旧的键）。
     *
     * @param structureId 在哪个结构上；在世界里为 null
     * @param bindings    键码 → 两格频率物品的 ID；空表就是全清掉
     */
    void typewriterBind(ClientLevel level, String structureId, BlockPos local, Map<Integer, List<String>> bindings);

    /** 结构上那台无线红石打字机此刻是不是这个玩家在用（客户端看到的）。 */
    boolean typewriterUsedBy(ClientLevel level, String structureId, BlockPos local, UUID player);

    /** 按下或松开无线红石打字机的一个键：和真人接管无线红石打字机后按键盘时发的一样（按住不重发，松开发一次）。 */
    void typewriterKey(BlockPos local, int key, boolean press);

    /** 和这片范围沾边的每一块胶各自框住的范围：Simulated 的蜂蜜胶和机械动力的强力胶都算（组装物理结构时两种都认）。 */
    List<AABB> glueBoxes(ClientLevel level, AABB area);

    /** 和这片范围沾边的每一块蜂蜜胶框住的范围。 */
    List<AABB> honeyGlueBoxes(ClientLevel level, AABB area);

    /**
     * 用蜂蜜胶框住 from 到 to 这一片：和玩家点完两个角时发的一样。服务器看手里有蜂蜜胶、框每边不超过上限，
     * 就扣一点耐久生成一块蜂蜜胶；不要求角是方块。
     */
    void honeyGlue(BlockPos from, BlockPos to);

    /** 交还无线红石打字机：和真人接管时按 Esc 一样，客户端先放下，再告诉服务器断开。 */
    void typewriterDisconnect(ClientLevel level, String structureId, BlockPos local);

    /**
     * 一台切在发射模式的机械动力无线红石链路的频率与结构上同频收端。
     *
     * @param first     第一格频率物品的 ID（空着为 minecraft:air）
     * @param second    第二格频率物品的 ID
     * @param receivers 结构上同频且切到接收的收端所在格（地块坐标）
     */
    record LinkMatch(String first, String second, List<BlockPos> receivers) {
        public LinkMatch {
            receivers = List.copyOf(receivers);
        }
    }

    /**
     * 读油门拉杆当前的实际红石输出档位（0～15）。
     *
     * @param structureId 在哪个结构上；在世界里（还没组装）为 null，这时 local 就是世界坐标
     * @return 当前红石输出 0～15；那一格不是油门拉杆或没加载为 null
     */
    default Integer throttleState(ClientLevel level, String structureId, BlockPos local) {
        return null;
    }

    /**
     * 调油门拉杆的目标红石输出档位（0～15）：钳制到 0～15，按方块反转属性换算后发原生信号包。
     *
     * @param structureId  在哪个结构上；在世界里为 null
     * @param outputSignal 期望的实际红石输出强度（0～15）
     */
    default void throttleSet(ClientLevel level, String structureId, BlockPos local, int outputSignal) {}

    /**
     * 若结构地块里 {@code transmitter} 是一台切在发射模式的机械动力无线红石链路，读它的频率并返回结构上同频的接收端列表；
     * 不是发射端、没加载或读不到频率为 null。
     *
     * @param receivers 结构上的收端候选（地块坐标）
     */
    default LinkMatch redstoneLinkReceivers(ClientLevel level, String structureId, BlockPos transmitter,
            List<BlockPos> receivers) {
        return null;
    }
}
