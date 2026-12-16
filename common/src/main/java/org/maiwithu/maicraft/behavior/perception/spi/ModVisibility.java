// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.perception.spi;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;

/**
 * 模组的东西看不看得见的判断：场景刷新问模组的东西时随 {@link ModSight} 一并交给各路实现，
 * 挡在墙后的电梯、车站、女仆不再隔墙透视报进场景。联动模组实现观察时不自己算视线，
 * 从这里拿结论——结论由感知推进的两张看得见结论表整理，跨路共用一份射线结果。
 *
 * <p>只在场景刷新里调：表的每刻清扫与重算由感知先跑，问到时表当刻已经推进过。
 * 方块格没算过或到期的当刻现算并记进表，第一次问也是当刻的真实结论；实体读表内
 * 已经算好的结论，没算过的报不可见；单个的点没有表，每次当刻现算。
 */
public interface ModVisibility {

    /** 一个方块格此刻看不看得见：同一刻再问同一格不重算。 */
    boolean block(Player viewer, BlockPos cell);

    /** 一个点此刻有没有被挡住：点没有表，每次当刻现算。 */
    boolean point(Player viewer, Vec3 point);

    /** 这只实体此刻看不看得见：读表内已经算好的结论，没算过的报不可见——墙后的东西不能报成看见。 */
    boolean entity(Entity entity);
}
