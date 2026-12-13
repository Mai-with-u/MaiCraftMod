// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.menu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.SharedConstants;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.player.StackedContents;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.MerchantMenu;
import net.minecraft.world.inventory.RecipeBookMenu;
import net.minecraft.world.inventory.RecipeBookType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.trading.ItemCost;
import net.minecraft.world.item.trading.Merchant;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.item.trading.MerchantOffers;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.game.interaction.InteractionSender;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.player.PlayerInput;

/**
 * 纯服务端菜单等待记录、快捷执行与同步窗口的离线单测：
 * 验证 {@link PendingMenuAction} 脱离客户端玩家类仍按 {@code gameTick()} 记录期限与结算，
 * {@link MenuSynchronization} 在服务端路径零等待与空安全降级，以及 {@link ServerBotMenuActions}
 * 的配方簿摆料、菜单按钮、村民报价选择与边界关闭逻辑。
 */
class ServerBotMenuActionsTest {

    @BeforeAll
    static void 引导注册表() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void 换手分歧后只有同一背包可以接着等关窗() {
        ServerOnlyContext context = new ServerOnlyContext(200L);
        SimpleButtonMenu menu = new SimpleButtonMenu(true);
        PendingMenuAction swap = PendingMenuAction.forMenu(PendingMenuAction.Kind.SWAP_TO_HOTBAR,
                context, menu, 15, 100, false, MenuConfirmation.closedToInventory());
        assertFalse(swap.closing(context, menu));
        swap.finish(PendingMenuAction.Status.DIVERGED, "快捷栏与预期不同");
        PendingMenuAction close = PendingMenuAction.forMenu(PendingMenuAction.Kind.CLOSE,
                context, menu, -1, 100, true, MenuConfirmation.closedToInventory());
        assertTrue(close.closing(context, menu));
        assertFalse(close.closing(context, new SimpleButtonMenu(true)), "换了菜单即使编号相同也不能复用");
        assertEquals(300L, close.deadlineTick());
        close.finish(PendingMenuAction.Status.CONFIRMED_APPLIED, "关好了");
        assertFalse(close.closing(context, menu));
    }

    @Test
    void 待确认菜单动作在纯服务端上下文下记录期限并正常结算() {
        ServerOnlyContext context = new ServerOnlyContext(200L);
        PendingMenuAction pending = new PendingMenuAction(
                PendingMenuAction.Kind.CLICK,
                context,
                0,
                1,
                9,
                5,
                false,
                (ctx, action) -> MenuConfirmation.Outcome.APPLIED);

        assertEquals(200L, pending.submittedTick());
        assertEquals(205L, pending.deadlineTick());
        assertTrue(pending.fromSamePlayer(context));
        assertFalse(pending.terminal());

        pending.finish(PendingMenuAction.Status.CONFIRMED_APPLIED, "服务端背包点击已确认");
        assertTrue(pending.terminal());
        assertEquals(PendingMenuAction.Status.CONFIRMED_APPLIED, pending.status());
        assertEquals("服务端背包点击已确认", pending.detail());
    }

    @Test
    void 服务端菜单操作端无需客户端屏幕即可见并安全处理边界收尾() {
        ServerBotMenuActions actions = new ServerBotMenuActions();
        ServerOnlyContext context = new ServerOnlyContext(10L);

        assertTrue(actions.ensureVisible(context));
        assertFalse(actions.hasPendingTransaction());
        assertFalse(actions.blocksWorld(context));
        actions.revokeForBoundary("测试收尾");
        PendingMenuAction closed = actions.closeForTaskBoundary(context, 10, "测试收尾");
        assertEquals(PendingMenuAction.Status.CONFIRMED_APPLIED, closed.status());
        assertFalse(actions.hasPendingTransaction());
    }

    @Test
    void 菜单同步窗口对空上下文与无玩家上下文安全降级() {
        assertFalse(MenuSynchronization.immediatelySynced(null));
        assertFalse(MenuSynchronization.immediatelySynced(new ServerOnlyContext(1L)));
        assertEquals(3, MenuSynchronization.windowTicks(null));
        assertEquals(3, MenuSynchronization.windowTicks(new ServerOnlyContext(1L)));
    }

    @Test
    void 服务端配方簿摆料支持配方菜单并拒绝空配方与普通容器菜单() {
        RecordingRecipeMenu recipeMenu = new RecordingRecipeMenu();
        RecipeHolder<?> recipe = new RecipeHolder<>(ResourceLocation.withDefaultNamespace("oak_planks"), null);

        // 合法配方与 RecipeBookMenu：直接走 handlePlacement 并广播变化。
        assertTrue(ServerBotMenuActions.executeRecipePlacement(null, recipeMenu, recipe, true));
        assertTrue(recipeMenu.placed);
        assertTrue(recipeMenu.placedShift);
        assertSame(recipe, recipeMenu.placedRecipe);
        assertEquals(1, recipeMenu.broadcastCount);

        // 空配方或非 RecipeBookMenu 应直接拒绝而不抛异常。
        assertFalse(ServerBotMenuActions.executeRecipePlacement(null, recipeMenu, null, false));
        assertFalse(ServerBotMenuActions.executeRecipePlacement(null, new SimpleButtonMenu(true), recipe, false));
    }

    @Test
    void 服务端按界面按钮接受时广播变化拒绝时返回假() {
        SimpleButtonMenu accepted = new SimpleButtonMenu(true);
        assertTrue(ServerBotMenuActions.executeMenuButton(null, accepted, 2));
        assertEquals(2, accepted.lastButton);
        assertEquals(1, accepted.broadcastCount);

        SimpleButtonMenu rejected = new SimpleButtonMenu(false);
        assertFalse(ServerBotMenuActions.executeMenuButton(null, rejected, 1));
        assertEquals(0, rejected.broadcastCount);
        assertFalse(ServerBotMenuActions.executeMenuButton(null, null, 0));
    }

    @Test
    void 服务端选择村民交易报价校验索引并推进状态版本号() {
        MerchantOffers offers = new MerchantOffers();
        offers.add(new MerchantOffer(
                new ItemCost(Items.EMERALD, 1),
                new ItemStack(Items.BREAD, 6),
                12, 2, 0.05F));
        MerchantMenu merchantMenu = new MerchantMenu(5, new Inventory(null), new StubMerchant(offers));

        // 越界序号直接拒绝，不推进菜单版本号。
        int initialState = merchantMenu.getStateId();
        assertFalse(ServerBotMenuActions.executeTradeSelection(null, merchantMenu, -1, initialState));
        assertFalse(ServerBotMenuActions.executeTradeSelection(null, merchantMenu, 1, initialState));
        assertEquals(initialState, merchantMenu.getStateId());

        // 合法报价序号成功选中，即便投料槽物品未变化也会推进版本号，保证 stateChanged 当刻确认。
        assertTrue(ServerBotMenuActions.executeTradeSelection(null, merchantMenu, 0, initialState));
        assertTrue(merchantMenu.getStateId() != initialState);
    }

    /** 记录配方摆料与广播调用的最小 RecipeBookMenu 替身。 */
    private static final class RecordingRecipeMenu extends RecipeBookMenu<CraftingInput, CraftingRecipe> {
        boolean placed;
        boolean placedShift;
        RecipeHolder<?> placedRecipe;
        int broadcastCount;

        private RecordingRecipeMenu() {
            super(null, 7);
        }

        @Override public void handlePlacement(boolean shift, RecipeHolder<?> recipe, ServerPlayer player) {
            this.placed = true;
            this.placedShift = shift;
            this.placedRecipe = recipe;
        }

        @Override public void broadcastChanges() {
            broadcastCount++;
        }

        @Override public void fillCraftSlotsStackedContents(StackedContents contents) {}
        @Override public void clearCraftingContent() {}
        @Override public boolean recipeMatches(RecipeHolder<CraftingRecipe> recipe) { return false; }
        @Override public int getResultSlotIndex() { return 0; }
        @Override public int getGridWidth() { return 3; }
        @Override public int getGridHeight() { return 3; }
        @Override public int getSize() { return 10; }
        @Override public RecipeBookType getRecipeBookType() { return RecipeBookType.CRAFTING; }
        @Override public boolean shouldMoveToInventory(int slotIndex) { return slotIndex != 0; }
        @Override public ItemStack quickMoveStack(Player player, int index) { return ItemStack.EMPTY; }
        @Override public boolean stillValid(Player player) { return true; }
    }

    /** 记录按钮点击与广播次数的最小普通容器菜单替身。 */
    private static final class SimpleButtonMenu extends AbstractContainerMenu {
        private final boolean accept;
        int lastButton = -1;
        int broadcastCount;

        private SimpleButtonMenu(boolean accept) {
            super(null, 8);
            this.accept = accept;
        }

        @Override public boolean clickMenuButton(Player player, int id) {
            lastButton = id;
            return accept;
        }

        @Override public void broadcastChanges() {
            broadcastCount++;
        }

        @Override public ItemStack quickMoveStack(Player player, int index) { return ItemStack.EMPTY; }
        @Override public boolean stillValid(Player player) { return true; }
    }

    /** 仅提供固定报价表的最小村民商人替身，用于离线验证 MerchantMenu 选报价流程。 */
    private static final class StubMerchant implements Merchant {
        private final MerchantOffers offers;

        private StubMerchant(MerchantOffers offers) {
            this.offers = offers;
        }

        @Override public void setTradingPlayer(Player player) {}
        @Override public Player getTradingPlayer() { return null; }
        @Override public MerchantOffers getOffers() { return offers; }
        @Override public void overrideOffers(MerchantOffers offers) {}
        @Override public void notifyTrade(MerchantOffer offer) {}
        @Override public void notifyTradeUpdated(ItemStack stack) {}
        @Override public int getVillagerXp() { return 0; }
        @Override public void overrideXp(int xp) {}
        @Override public boolean showProgressBar() { return false; }
        @Override public SoundEvent getNotifyTradeSound() { return SoundEvents.VILLAGER_YES; }
        @Override public boolean isClientSide() { return false; }
    }

    /** 仅实现服务端接口的最小上下文替身，不触碰任何客户端类。 */
    private static final class ServerOnlyContext implements PlayerContext {
        private final long tick;
        private final Object token = new Object();

        private ServerOnlyContext(long tick) {
            this.tick = tick;
        }

        @Override public Player player() { return null; }
        @Override public Level gameLevel() { return null; }
        @Override public Object sessionToken() { return token; }
        @Override public long gameTick() { return tick; }
        @Override public PlayerInput input() { return null; }
        @Override public InteractionSender interactionSender() { return null; }
        @Override public MenuActions menuActions() { return null; }
        @Override public boolean isCurrent() { return true; }
        @Override public boolean canInteractThisTick() { return true; }
        @Override public boolean tryClaimInteraction() { return true; }
    }
}
