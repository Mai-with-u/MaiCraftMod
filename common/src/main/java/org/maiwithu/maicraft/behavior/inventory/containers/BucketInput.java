// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.inventory.containers;

import java.util.Map;
import java.util.function.ToIntFunction;

import net.minecraft.core.BlockPos;

import org.maiwithu.maicraft.kernel.goal.Permissions;

/** 联动确认的桶装投料位置。打开后还要核对菜单类型和真实机器格，防止走近期间机器被换掉。 */
public record BucketInput(String menuType, ToIntFunction<BlockPos> slotAt, StoresInContainer.OpensContainer opens) {

    /** 同一份界面内逐桶放入和取回，清单数量只算满桶。 */
    public BucketFeed feed(BlockPos at, Map<String, Integer> items, Permissions permissions) {
        return new BucketFeed(opens.open(at, permissions), menuType, () -> slotAt.applyAsInt(at), items);
    }
}
