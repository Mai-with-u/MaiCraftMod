// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.inventory.containers;

import java.util.List;

/**
 * 附近已知容器：角色记得的、离得近的箱子等容器。只回答"有哪些"，存取是容器存取接口的事。
 *
 * <p>实现读世界记忆（读取实现 {@link RememberedContainers}）；接口没接上（传 {@code Optional.empty()}）
 * 时腾地方就只走合并、随身背包和存网络。
 */
public interface KnownContainers {

    /**
     * 记得的容器里，离角色多远以内的有哪些。
     *
     * @param blockRange 距离上限，按方块的欧氏距离算
     */
    List<KnownContainer> within(int blockRange);
}
