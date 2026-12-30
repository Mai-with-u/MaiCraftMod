// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.menu;

import java.util.Optional;

import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.crafting.RecipeHolder;

import org.maiwithu.maicraft.game.player.BoundaryLifecycle;
import org.maiwithu.maicraft.game.player.PlayerContext;

/**
 * 容器界面的原生操作：前一次还没结束就不能点下一次；查询结果本身不发新点击。谁打开谁关闭的规矩在玩家行为层。
 * 边界时刻（换身体、控制权换手、停机、每刻开头）的收尾走 {@link BoundaryLifecycle}。
 */
public interface MenuActions extends BoundaryLifecycle {

    /** 在已占用交互机会的铁砧界面提交名称，是否生效由结果格确认。 */
    default void nameOnAnvil(PlayerContext context, String name) {
        throw new UnsupportedOperationException("当前角色没有铁砧改名入口");
    }

    /** 一次原生副手交换，保持世界画面和主手槽不变；不支持时由调用方等待。 */
    default PendingMenuAction swapInventoryToOffhand(PlayerContext context, int inventorySlot, int timeoutTicks) {
        throw new UnsupportedOperationException("这个界面入口不会把东西换到副手");
    }

    /** 聊天等后继动作先等已提交的搬运或关闭结清，不能用新界面打断物品同步。 */
    boolean hasPendingTransaction();

    /** 世界动作被旧页面挡住时原生关闭并等待；当前所需菜单的点击仍使用 {@link #ensureVisible}。 */
    boolean ensureWorldVisible(PlayerContext context);

    /**
     * 此刻有没有界面挡着在世界里动手走路：容器、背包或模组界面开着、光标上挂着东西（聊天框不算）。
     * 走路前看它，挡着就先 {@link #ensureWorldVisible} 关上。替身默认不挡。
     */
    default boolean blocksWorld(PlayerContext context) {
        return false;
    }

    /**
     * 眼前开着的界面这一刻或上一刻刚有动作在用（打开它、等它画出来、在上面挪东西、等确认）：
     * 走路收拾挡路的界面前先问它，正在用的不关；用它的动作结束、界面换了一份，就不算了。替身默认没人用。
     */
    default boolean screenInUse(PlayerContext context) {
        return false;
    }

    /** 必要时显示玩家背包，并等对应界面真正可操作。 */
    boolean ensureVisible(PlayerContext context);

    /** 登记经模组原生协议提交的菜单操作，让后续任务等待对应确认。 */
    void interactionSubmitted(PlayerContext context);

    /**
     * 经模组自己的协议对当前界面做一次操作（例如 AE2 终端里取一件，发的是模组的包，不是原版点格子）。
     * 和点格子同一套规矩：上一项操作结清、当前界面画过一帧、占本刻唯一的一次交互机会，再调 send 发包；
     * 之后按调用方给的确认条件等到期限。send 抛异常时按不确定收场，不自动再发一次。
     * 本刻没有交互机会时返回 null：调用方下一刻重发，不算发送失败。
     *
     * @param what 这一下在做什么，写进日志，例如"AE2 终端取一件"
     * @param send 真正发模组的包的那一下；联动包里经模组读写实现调用
     */
    default PendingMenuAction submitModAction(PlayerContext context, String what, Runnable send,
                                              MenuConfirmation confirmation, int timeoutTicks) {
        throw new UnsupportedOperationException("这个界面入口不会发模组界面协议");
    }

    /**
     * 同 {@link #submitModAction(PlayerContext, String, Runnable, MenuConfirmation, int)}，
     * 允许调用方显式声明这一下预期会由服务端切换到新容器界面（例如 AE2 终端点击合成切入填数量页或确认页）。
     * 默认不放行换窗，防止意外切窗掩盖操作失败。
     */
    default PendingMenuAction submitModAction(PlayerContext context, String what, Runnable send,
                                              MenuConfirmation confirmation, int timeoutTicks,
                                              boolean allowContainerChange) {
        if (allowContainerChange) {
            throw new UnsupportedOperationException("这个界面入口不支持会切换界面的模组界面协议");
        }
        return submitModAction(context, what, send, confirmation, timeoutTicks);
    }

    PendingMenuAction click(PlayerContext context, int slot, int button, ClickType clickType,
                            MenuConfirmation confirmation, int timeoutTicks);

    /** 附魔等菜单按钮先走原生本地校验，再提交一次；调用方必须提供具体物品和成本变化的确认条件。 */
    default PendingMenuAction pressButton(PlayerContext context, int button,
                                          MenuConfirmation confirmation, int timeoutTicks) {
        throw new UnsupportedOperationException("这个界面入口不会按界面按钮");
    }

    /**
     * 交易界面里点选一条报价。原版点报价列表发的不是按钮包而是选择报价的包，跟着做原版界面做的事：
     * 先在本地改选这条报价并让游戏按库存把付款摆进付款格，再发包请服务器做同样的事。
     * 当前界面不是交易界面时按没生效收场，不发包。
     */
    default PendingMenuAction selectTradeOffer(PlayerContext context, int offerIndex,
                                               MenuConfirmation confirmation, int timeoutTicks) {
        throw new UnsupportedOperationException("这个界面入口不会选交易报价");
    }

    PendingMenuAction swapInventoryToHotbar(
            PlayerContext context,
            int sourceInventorySlot,
            int hotbarSlot,
            int timeoutTicks);

    PendingMenuAction placeRecipe(PlayerContext context, RecipeHolder<?> recipe, boolean shift,
                                  MenuConfirmation confirmation, int timeoutTicks);

    PendingMenuAction close(PlayerContext context, int timeoutTicks);

    /** 任务结束时先结束旧等待再关菜单；即使原任务对象被移走，动作入口也会继续完成这次关闭。 */
    PendingMenuAction closeForTaskBoundary(
            PlayerContext context, int timeoutTicks, String boundaryReason);

    PendingMenuAction poll(PlayerContext context, PendingMenuAction pending);

    /**
     * 角色眼前开着的界面是哪一刻出现的、谁开的；什么都没开时为空。只读，不点、不关。
     * 看界面的视图用它说"任务点开的还是人开的"、判断里面的东西同步过来没有。替身默认不记。
     */
    default Optional<ScreenOpening> screenOpening(PlayerContext context) {
        return Optional.empty();
    }
}
