// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.use;

import java.util.Objects;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;

/**
 * 落实下来的用东西目标：一格主世界方块、一格物理结构子世界方块，或一只实体。
 *
 * <p>实体只记游戏实体编号，不攥着实体对象：实体会走动、会被卸载，每次用到时按编号找回当刻的它，
 * 找不回就是不在了，不会对着一只过期的对象瞄准，也不会认错成旁边同种的另一只。
 * 子世界方块额外记录所属结构身份与地块局部格：主世界格用于展示与距离参考，靠近与右键发包走结构局部坐标。
 *
 * @param cell        方块目标的主世界格子；实体目标取落实时它所在的格（给日志与"在哪里"用）
 * @param entityId    实体目标的游戏实体编号；方块目标为 null
 * @param typeId      方块或实体此刻的类型注册 ID（读现场得到，不是参数里的筛选）
 * @param describe    给日志与结果的一句话
 * @param face        只点方块朝这一面（用扳手转机器）；不指定为 null
 * @param quick       连着点：每一下只等几刻看有没有反应，没反应接着点（抓传送带上跑着的东西）
 * @param structureId 目标位于物理结构子世界时的结构身份；主世界目标为 null
 * @param localCell   目标位于物理结构子世界时的地块局部坐标；主世界目标为 null
 */
record ResolvedTarget(BlockPos cell, Integer entityId, String typeId, String describe, Direction face, boolean quick,
                      String structureId, BlockPos localCell) {

    ResolvedTarget(BlockPos cell, Integer entityId, String typeId, String describe) {
        this(cell, entityId, typeId, describe, null, false, null, null);
    }

    ResolvedTarget(BlockPos cell, Integer entityId, String typeId, String describe, Direction face, boolean quick) {
        this(cell, entityId, typeId, describe, face, quick, null, null);
    }

    ResolvedTarget {
        Objects.requireNonNull(cell, "cell");
        Objects.requireNonNull(typeId, "typeId");
        Objects.requireNonNull(describe, "describe");
        localCell = localCell == null ? null : localCell.immutable();
    }

    /** 一格主世界方块目标。 */
    static ResolvedTarget block(BlockPos cell, String typeId, String describe) {
        return new ResolvedTarget(cell.immutable(), null, typeId, describe);
    }

    /** 一格挂载在物理结构子世界里的方块目标（如载具坐垫、船上门或控制件）。 */
    static ResolvedTarget subWorldBlock(String structureId, BlockPos localCell, BlockPos worldCell,
                                        String typeId, String describe) {
        Objects.requireNonNull(structureId, "structureId");
        Objects.requireNonNull(localCell, "localCell");
        return new ResolvedTarget(worldCell.immutable(), null, typeId, describe, null, false,
                structureId, localCell.immutable());
    }

    /** 一只实体目标。 */
    static ResolvedTarget entity(int entityId, BlockPos cell, String typeId) {
        return new ResolvedTarget(cell.immutable(), entityId, typeId, typeId + "（实体编号 " + entityId + "）");
    }

    /** 是不是实体目标。 */
    boolean isEntity() {
        return entityId != null;
    }

    /** 是不是挂载在物理结构子世界里的方块目标。 */
    boolean isSubWorld() {
        return structureId != null && localCell != null;
    }

    /** 方块目标只点朝 face 的那一面；实体目标不变。 */
    ResolvedTarget facing(Direction face) {
        return face == null || isEntity() ? this
                : new ResolvedTarget(cell, null, typeId, describe + " 的 " + face.getName() + " 面",
                face, quick, structureId, localCell);
    }

    /** 连着点：每一下只等几刻。 */
    ResolvedTarget quickly(boolean on) {
        return on == quick ? this
                : new ResolvedTarget(cell, entityId, typeId, describe, face, on, structureId, localCell);
    }

    /** 换成同一种流体的另一格（空桶点到流动的水，改舀附近的源格）。 */
    ResolvedTarget movedTo(BlockPos other, String why) {
        return new ResolvedTarget(other.immutable(), null, typeId, typeId + " " + other.toShortString() + "（" + why + "）",
                face, quick, null, null);
    }
}
