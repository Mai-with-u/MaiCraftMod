// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;

import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

import org.maiwithu.maicraft.ability.machine.spi.MachineRole;
import org.maiwithu.maicraft.behavior.spi.PlayerServices;
import org.maiwithu.maicraft.game.player.PlayerContext;

/**
 * 机器种类：一种机器登记时就定下的公共信息——编号、给 LLM 看的名字、来自哪个模组、角色、认领哪些方块。
 * 各模组的机器类型构造时传入自己的种类，"这一格是不是这种机器"与"角色现在在哪个世界"这两个
 * 每种机器都要回答的问题由它统一回答；机器类型只写自己有差异的读数与动作，不再各抄一份。
 *
 * <p>多数种类按方块注册 ID 名单认领（名单换成方块对象，方块在名单里就算）；
 * 少数兜底种类（附属模组的动力方块这类）认的是一类性质而不是固定几格方块，给一句它自己怎么认的办法。
 */
public final class MachineKind {

    private final String id;
    private final String name;
    private final String modId;
    private final MachineRole role;
    private final Predicate<BlockState> covers;
    private final PlayerServices services;

    /** 按方块注册 ID 名单认领的种类：名单里没有的注册 ID 不算进来，一个坏 ID 不弄空整份认领。 */
    public MachineKind(String id, String name, String modId, MachineRole role,
            List<String> blockIds, PlayerServices services) {
        this(id, name, modId, role, blocksCovers(BlockIds.blocksOf(blockIds)), services);
    }

    /** 按方块性质认领的兜底种类：认的是"是不是动力方块"这类性质，不写方块名单。 */
    public MachineKind(String id, String name, String modId, MachineRole role,
            Predicate<BlockState> covers, PlayerServices services) {
        this.id = Objects.requireNonNull(id, "id");
        this.name = Objects.requireNonNull(name, "name");
        this.modId = Objects.requireNonNull(modId, "modId");
        this.role = Objects.requireNonNull(role, "role");
        this.covers = Objects.requireNonNull(covers, "covers");
        this.services = Objects.requireNonNull(services, "services");
    }

    private static Predicate<BlockState> blocksCovers(Set<Block> blocks) {
        return state -> blocks.contains(state.getBlock());
    }

    /** 这种机器的编号，通常就是主方块的注册 ID。 */
    public String id() { return id; }

    /** 给 LLM 看的名字。 */
    public String name() { return name; }

    /** 来自哪个模组（模组 ID）。 */
    public String modId() { return modId; }

    /** 这种机器的方块在机器里干什么。 */
    public MachineRole role() { return role; }

    /** 这一格（方块状态）是不是这种机器。 */
    public boolean covers(BlockState state) { return covers.test(state); }

    /** 角色此刻所在的客户端世界；角色不在世界里（审阅没落地的蓝图时）给 null。 */
    public Level level() {
        PlayerContext current = services.context().get();
        return current == null ? null : current.gameLevel();
    }
}
