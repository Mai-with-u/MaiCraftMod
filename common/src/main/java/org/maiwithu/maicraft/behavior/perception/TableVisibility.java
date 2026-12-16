// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.perception;

import java.util.Objects;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;

import org.maiwithu.maicraft.behavior.perception.spi.ModVisibility;
import org.maiwithu.maicraft.game.world.BlockVisibilityTable;
import org.maiwithu.maicraft.game.world.EntityVisibilityTable;

/**
 * 模组的东西看不看得见的判断实现：三问交给感知正在推进的两张看得见结论表，启动侧把两个世界的表各包一份。
 *
 * <p>场景刷新里实体与设施两路先跑（表当刻已开清扫、排上的重算已按预算跑完），模组的东西后问，
 * 所以实体读到的结论与感知列表同源同刻——至多落后一次重算档期，与观察列表容忍的过期程度一致。
 * 被观察过滤掉的实体（原版技术标记等）不在表里，一律报不可见；当前在观察列表里的模组实体
 * （列车车厢、电梯轿厢、女仆、女仆墓碑）都在表里。方块格第一次问就现算并记进表，设施扫描、
 * 告示牌与模组三路共用一份射线结果。
 */
public final class TableVisibility implements ModVisibility {

    private final EntityVisibilityTable entities;
    private final BlockVisibilityTable blocks;

    public TableVisibility(EntityVisibilityTable entities, BlockVisibilityTable blocks) {
        this.entities = Objects.requireNonNull(entities, "entities");
        this.blocks = Objects.requireNonNull(blocks, "blocks");
    }

    // 方块格走表的读入口：没算过或到期的当刻现算，档期内沿用——结论与立即求值一样是当刻的，只是跨路不重算。
    @Override public boolean block(Player viewer, BlockPos cell) {
        return blocks.visible(viewer, cell);
    }

    // 点没有表（点无限多）：照旧当刻现算，不记进表。
    @Override public boolean point(Player viewer, Vec3 point) {
        return BlockVisibilityTable.evaluatePoint(viewer, point);
    }

    // 实体只读表内结论：感知这一刻已登记见过的实体并按预算重算，这里不再排队也不再现算。
    @Override public boolean entity(Entity entity) {
        return entities.visible(entity);
    }
}
