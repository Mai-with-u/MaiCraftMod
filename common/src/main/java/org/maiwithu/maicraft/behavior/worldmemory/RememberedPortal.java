// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.worldmemory;

import java.time.Instant;
import net.minecraft.core.BlockPos;
import org.maiwithu.maicraft.behavior.travel.spi.PortalFace;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;

/** 见过的普通门。入口所属的维度跟着记忆，出口所属的维度由门面给出。 */
public record RememberedPortal(String dimension, PortalFace face, Instant recordedAt) {
    /** 按入口筛选附近的记忆，精确对位仍用门底中点。 */
    public WorldPosition position() {
        BlockPos at = BlockPos.containing(face.entrance());
        return new WorldPosition(at.getX(), at.getY(), at.getZ(), dimension);
    }
}
