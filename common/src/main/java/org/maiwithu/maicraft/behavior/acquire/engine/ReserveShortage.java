// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.engine;

import org.maiwithu.maicraft.behavior.acquire.spi.WantedItem;

/**
 * 预留缺口的一样：哪样（物品 ID 或 # 标签）、还差几件。
 * 预留是主人交代要攒够的，缺的部分顺路看见了可以顺手采——和同一张要货单里还缺的几样一起算缺口。
 */
public record ReserveShortage(WantedItem wanted, int missing) {
    public ReserveShortage {
        if (wanted == null) throw new IllegalArgumentException("预留缺口里必须有想要的东西");
        if (missing < 1) throw new IllegalArgumentException("预留缺口至少差 1 件：" + missing);
    }
}
