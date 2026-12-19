// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.spi;

import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;

import org.maiwithu.maicraft.game.interaction.DigToolRule;
import org.maiwithu.maicraft.game.interaction.OverlayMessages;
import org.maiwithu.maicraft.behavior.acquire.engine.CarriedItems;
import org.maiwithu.maicraft.behavior.acquire.engine.ReadsItemTags;
import org.maiwithu.maicraft.behavior.acquire.spi.WantedItem;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemNeeds;
import org.maiwithu.maicraft.behavior.approach.BringsPlayerClose;
import org.maiwithu.maicraft.behavior.interaction.ClientGameRefusals;
import org.maiwithu.maicraft.behavior.interaction.HoldsSneak;
import org.maiwithu.maicraft.behavior.interaction.Interactions;
import org.maiwithu.maicraft.behavior.inventory.drops.PicksUpDrops;
import org.maiwithu.maicraft.behavior.inventory.hands.GearChanges;
import org.maiwithu.maicraft.behavior.inventory.hands.MovesToMainhand;
import org.maiwithu.maicraft.behavior.menu.layout.MenuLayouts;
import org.maiwithu.maicraft.behavior.navigation.NavigationObstacles;
import org.maiwithu.maicraft.behavior.permission.Protection;
import org.maiwithu.maicraft.game.player.BackpackView;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.serverlink.ServerReads;
import org.maiwithu.maicraft.game.world.BlockScanService;

/**
 * 联动模组能用的玩家行为：物品来源、机器类型、网络读取器、任务书操作都拿这一份。
 * 和自带的能力用的是同一套，走过去、点开、换到主手、缺东西去拿都像玩家一样做，不另造一套。
 * 这些都是进了世界才建得出来的，所以联动登记表存的是建法，进世界时带着这一份建。
 *
 * @param context      当刻的角色；不在世界里或没有控制权时为 null，每刻取一次，不留到下一刻
 * @param approach     走到够得着、看得见目标的地方；能动多少地形按这次任务的许可
 * @param interactions 右键方块（含方块上的部件）、实体，等游戏确认
 * @param toMainhand   把身上的某样东西换到主手、腾出空手：手持扳手、配置器、部件去点之前，空手取置物台上的东西之前用
 * @param gear         穿上、取下装备，含放到副手：砂纸打磨要主手拿砂纸、副手拿要磨的东西
 * @param sneak        按住潜行做一件事：扳手潜行右键整块拆下机器方块
 * @param needs        缺东西时去拿：配置器、要投的料，经拿到物品的引擎，许可原样传下去
 * @param protection   这个世界的保护判断：能不能拆改、能不能取用存放（自己和自家人的可以）
 * @param itemTags     物品带哪些标签
 * @param menuLayouts  认得出哪些界面：原版加上联动模组证明过的
 * @param blockScans   在已加载的区块里按方块找东西
 * @param serverReads  向服务端问只读操作：客户端读不到的网络汇总（ME 网络的控制器、频道、能量）经它问
 * @param backpack     角色的背包视图：随身背包的来源认身上哪几格放的是包
 * @param digTools     挖之前拿哪件工具：和自带能力挖格同一份挑工具
 * @param refusals     游戏的回应：动作栏提示语与聊天栏里服务端发来的系统消息；模组常把"不行"和回话写在聊天栏里
 * @param obstacles    寻路障碍服务：联动代步方式（电梯）坐上去时向它登记"这一段不挡自己"，两条寻路管线一并生效
 * @param drops        拾取掉落物服务：联动机器从世界弹出成品（如充能器正面落物）时，走过去拾起刚弹出的掉落物；未接入时为 null
 */
public record PlayerServices(Supplier<PlayerContext> context, BringsPlayerClose approach,
                             Interactions interactions, MovesToMainhand toMainhand, GearChanges gear,
                             HoldsSneak sneak, ItemNeeds needs, Protection protection, ReadsItemTags itemTags,
                             MenuLayouts menuLayouts, BlockScanService blockScans, ServerReads serverReads,
                             BackpackView backpack, DigToolRule digTools, ClientGameRefusals refusals,
                             NavigationObstacles obstacles, PicksUpDrops drops) {

    public PlayerServices {
        Objects.requireNonNull(context, "context");
        Objects.requireNonNull(approach, "approach");
        Objects.requireNonNull(interactions, "interactions");
        Objects.requireNonNull(toMainhand, "toMainhand");
        Objects.requireNonNull(gear, "gear");
        Objects.requireNonNull(sneak, "sneak");
        Objects.requireNonNull(needs, "needs");
        Objects.requireNonNull(protection, "protection");
        Objects.requireNonNull(itemTags, "itemTags");
        Objects.requireNonNull(menuLayouts, "menuLayouts");
        Objects.requireNonNull(blockScans, "blockScans");
        Objects.requireNonNull(serverReads, "serverReads");
        Objects.requireNonNull(backpack, "backpack");
        Objects.requireNonNull(digTools, "digTools");
        Objects.requireNonNull(refusals, "refusals");
        obstacles = obstacles == null ? new NavigationObstacles() : obstacles;
    }

    /** 身上有多少件想要的东西：与引擎"拿到了没"同一个数法（这一侧没有副手读数，不计副手）。 */
    public int carriedMatching(WantedItem wanted) {
        return CarriedItems.matching(backpack, null, wanted, itemTags);
    }

    /** 不读游戏回应的一份（离线测试）：动作栏与聊天栏都当什么也没收到。 */
    public PlayerServices(Supplier<PlayerContext> context, BringsPlayerClose approach,
                          Interactions interactions, MovesToMainhand toMainhand, GearChanges gear,
                          HoldsSneak sneak, ItemNeeds needs, Protection protection, ReadsItemTags itemTags,
                          MenuLayouts menuLayouts, BlockScanService blockScans, ServerReads serverReads,
                          BackpackView backpack, DigToolRule digTools) {
        this(context, approach, interactions, toMainhand, gear, sneak, needs, protection, itemTags, menuLayouts,
                blockScans, serverReads, backpack, digTools,
                new ClientGameRefusals(new OverlayMessages(), List::of, () -> 0L), new NavigationObstacles(), null);
    }

    /** 不带寻路障碍与拾取服务的一份（既有调用形状）：默认空障碍、未接拾取。 */
    public PlayerServices(Supplier<PlayerContext> context, BringsPlayerClose approach,
                          Interactions interactions, MovesToMainhand toMainhand, GearChanges gear,
                          HoldsSneak sneak, ItemNeeds needs, Protection protection, ReadsItemTags itemTags,
                          MenuLayouts menuLayouts, BlockScanService blockScans, ServerReads serverReads,
                          BackpackView backpack, DigToolRule digTools, ClientGameRefusals refusals) {
        this(context, approach, interactions, toMainhand, gear, sneak, needs, protection, itemTags, menuLayouts,
                blockScans, serverReads, backpack, digTools, refusals, new NavigationObstacles(), null);
    }

    /** 不带拾取服务的一份（既有调用形状）：保留旧构造签名兼容。 */
    public PlayerServices(Supplier<PlayerContext> context, BringsPlayerClose approach,
                          Interactions interactions, MovesToMainhand toMainhand, GearChanges gear,
                          HoldsSneak sneak, ItemNeeds needs, Protection protection, ReadsItemTags itemTags,
                          MenuLayouts menuLayouts, BlockScanService blockScans, ServerReads serverReads,
                          BackpackView backpack, DigToolRule digTools, ClientGameRefusals refusals,
                          NavigationObstacles obstacles) {
        this(context, approach, interactions, toMainhand, gear, sneak, needs, protection, itemTags, menuLayouts,
                blockScans, serverReads, backpack, digTools, refusals, obstacles, null);
    }
}
