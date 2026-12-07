// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.menu;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.InBedChatScreen;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.ItemStack;

import org.junit.jupiter.api.Test;

/** 界面与输入允许的判断：聊天框不打断走路，其他对话框必须先退出，背包界面永远不算世界画面。 */
class MenuVisibilityTest {

    @Test
    void worldInputAllowsChatButNoOtherDialog() {
        assertTrue(MenuVisibility.worldInputAllowed(null), "世界画面允许行走");
        assertTrue(MenuVisibility.worldInputAllowed(new ChatScreen("")), "聊天框不打断走路");
        assertFalse(MenuVisibility.worldInputAllowed(new PauseScreen(false)), "暂停等其他对话框必须先退出");
    }

    @Test
    void theInBedChatScreenKeepsThePlayerStill() {
        // 床上的聊天界面虽然长得像聊天框，但必须保持静止等自然醒，不能让旧导航继续移动。
        assertFalse(MenuVisibility.worldInputAllowed(new InBedChatScreen()));
    }

    /**
     * 第三方 Mod 界面的替身：覆写渲染方法且不调 super（通用机械等第三方界面的实证形态）。
     * 原先按渲染方法 RETURN 注入的"画过一帧"记录点对它永不触发，可见性恒不就绪、关闭与点击全被挡；
     * 记录点改挂加载器的屏幕渲染事件（对每个屏幕都发）后，这样的界面也能被记上一帧。
     */
    private static final class ThirdPartyMenu extends AbstractContainerMenu {
        ThirdPartyMenu() { super(MenuType.GENERIC_9x3, 1); }

        @Override public ItemStack quickMoveStack(Player player, int slot) {
            return ItemStack.EMPTY;
        }

        @Override public boolean stillValid(Player player) { return true; }
    }

    private static final class ThirdPartyScreen extends AbstractContainerScreen<ThirdPartyMenu> {
        ThirdPartyScreen() {
            super(new ThirdPartyMenu(), new Inventory(null), Component.literal("第三方机器"));
        }

        @Override
        protected void renderBg(GuiGraphics graphics, float partialTick, int mouseX, int mouseY) {
            // 自己画整幅界面、不调 super：原版渲染流程不参与，"画过一帧"的记录只能来自渲染事件。
        }
    }

    @Test
    void aThirdPartyScreenIsReadyOnceTheRenderEventRecordsAFrame() {
        RenderedScreens screens = new RenderedScreens();
        MenuVisibility visibility = new MenuVisibility(screens);
        ThirdPartyScreen screen = new ThirdPartyScreen();
        // 刚打开：没画过一帧，不算就绪——记录点失灵时界面就一直停在这里，关闭与点击全被挡。
        visibility.observe(screen, screen.getMenu(), 0);
        assertFalse(visibility.ready(0), "没画过一帧不就绪");
        // 屏幕渲染事件发来这一帧（对每个屏幕都发，不依赖屏幕自己画不画原版流程）。
        screens.rendered(screen);
        visibility.observe(screen, screen.getMenu(), 3);
        assertFalse(visibility.ready(3), "打开后先等最少刻数");
        visibility.observe(screen, screen.getMenu(), 10);
        assertTrue(visibility.ready(10), "渲染事件记过一帧就就绪，第三方界面也适用");
    }
}
