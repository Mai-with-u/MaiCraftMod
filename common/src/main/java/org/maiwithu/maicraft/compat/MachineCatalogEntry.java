// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat;

import java.util.List;
import java.util.Objects;

import org.maiwithu.maicraft.ability.machine.spi.MachineRole;

/**
 * 机器目录条目：机器目录里一行的公共信息——编号、给 LLM 看的中文名、在机器里干什么、由哪几种方块组成。
 * 各模组的机器目录不再各自抄一遍这四个字段与检查，直接用这个条目；
 * 目录里还有本模组特有信息的（挂不挂网、怎么干活、吃什么燃料），由那个模组的种类记录再带上一个条目。
 *
 * @param id     编号，主方块的注册 ID
 * @param name   给 LLM 看的中文名
 * @param role   在机器里干什么
 * @param blocks 由哪几种方块组成（注册 ID），通常第一个是主方块
 */
public record MachineCatalogEntry(String id, String name, MachineRole role, List<String> blocks) {
    public MachineCatalogEntry {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(role, "role");
        Objects.requireNonNull(blocks, "blocks");
        blocks = List.copyOf(blocks);
    }
}
