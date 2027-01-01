// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.construction;

import org.maiwithu.maicraft.behavior.interaction.spi.DismantleTool;
import java.util.List;
import org.maiwithu.maicraft.behavior.acquire.mining.DigsBlocks;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemNeeds;
import org.maiwithu.maicraft.behavior.approach.BringsPlayerClose;
import org.maiwithu.maicraft.behavior.construction.spi.PlacementRules;
import org.maiwithu.maicraft.behavior.experience.AttemptCollector;
import org.maiwithu.maicraft.behavior.navigation.SealedPocket;

/**
 * 施工引擎的协作服务：启动时把玩家行为模型与接口实现从这里递进来，测试用替身。
 * 可空的是可选接口：没接上时相应环节按"这条路没通"如实处理，不冒充做过。
 *
 * @param site       工地读数
 * @param close      靠近（站位与走到）
 * @param placements 放置预测
 * @param clicks     出手
 * @param digs       挖掉一格（装了连锁挖时清障按命中面 3×3 连锁）；没接上时要清的格记"清不了"
 * @param needs      缺的材料去拿；没接上时缺什么就建到哪
 * @param hand       备手
 * @param guards     许可
 * @param ledger     记账
 * @param travel       走到没加载的那一片；没接上时没加载的格记"未知"
 * @param sealedPocket 问一片格子是不是被封死（砌墙留出口用）；没接上时按出得去算，不拦砌筑
 * @param dismantlers  联动的拆卸工具（扳手拆机器件）；没有就照原来的挖
 * @param placementRules 联动的放置规则（带漏斗拿漏斗放、等下面的带子）；没有就一律按原版默认放
 */
public record ConstructionServices(
        ConstructionApi.ReadsSite site,
        BringsPlayerClose close,
        ConstructionApi.PlansPlacement placements,
        ConstructionApi.Clicks clicks,
        DigsBlocks digs,
        ItemNeeds needs,
        ConstructionApi.HoldsItem hand,
        ConstructionApi.Guards guards,
        ConstructionApi.Ledger ledger,
        ConstructionApi.Travels travel,
        SealedPocket sealedPocket,
        List<DismantleTool> dismantlers,
        List<PlacementRules> placementRules,
        AttemptCollector attempts) {

    public ConstructionServices {
        dismantlers = dismantlers == null ? List.of() : List.copyOf(dismantlers);
        placementRules = placementRules == null ? List.of() : List.copyOf(placementRules);
        sealedPocket = sealedPocket == null ? SealedPocket.NONE : sealedPocket;
        if (site == null) throw new IllegalArgumentException("工地读数不能为空");
        if (close == null) throw new IllegalArgumentException("靠近不能为空");
        if (placements == null) throw new IllegalArgumentException("放置预测不能为空");
        if (clicks == null) throw new IllegalArgumentException("出手不能为空");
        if (hand == null) throw new IllegalArgumentException("备手不能为空");
        if (guards == null) throw new IllegalArgumentException("许可不能为空");
        if (ledger == null) throw new IllegalArgumentException("记账不能为空");
        if (attempts == null) throw new IllegalArgumentException("尝试收集入口不能为空");
    }

    /** 不带扩展尝试收集入口的离线构造：保留旧行为，生产路径必须显式传入。 */
    public ConstructionServices(ConstructionApi.ReadsSite site, BringsPlayerClose close, ConstructionApi.PlansPlacement placements,
            ConstructionApi.Clicks clicks, DigsBlocks digs, ItemNeeds needs, ConstructionApi.HoldsItem hand,
            ConstructionApi.Guards guards, ConstructionApi.Ledger ledger, ConstructionApi.Travels travel,
            List<DismantleTool> dismantlers, List<PlacementRules> placementRules) {
        this(site, close, placements, clicks, digs, needs, hand, guards, ledger, travel, SealedPocket.NONE, dismantlers,
                placementRules, AttemptCollector.disabled());
    }

    /** 没有联动的放置规则：一律按原版默认放。 */
    public ConstructionServices(ConstructionApi.ReadsSite site, BringsPlayerClose close, ConstructionApi.PlansPlacement placements,
            ConstructionApi.Clicks clicks, DigsBlocks digs, ItemNeeds needs, ConstructionApi.HoldsItem hand,
            ConstructionApi.Guards guards, ConstructionApi.Ledger ledger, ConstructionApi.Travels travel,
            List<DismantleTool> dismantlers) {
        this(site, close, placements, clicks, digs, needs, hand, guards, ledger, travel, SealedPocket.NONE, dismantlers,
                List.of(), AttemptCollector.disabled());
    }

    /** 没有联动的拆方块办法：清障一律逐格挖。 */
    public ConstructionServices(ConstructionApi.ReadsSite site, BringsPlayerClose close, ConstructionApi.PlansPlacement placements,
            ConstructionApi.Clicks clicks, DigsBlocks digs, ItemNeeds needs, ConstructionApi.HoldsItem hand,
            ConstructionApi.Guards guards, ConstructionApi.Ledger ledger, ConstructionApi.Travels travel) {
        this(site, close, placements, clicks, digs, needs, hand, guards, ledger, travel, List.of(), List.of());
    }
}
