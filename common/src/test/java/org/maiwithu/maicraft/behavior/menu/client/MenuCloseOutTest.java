// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.menu.client;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

import org.maiwithu.maicraft.behavior.menu.MenuChannel;
import org.maiwithu.maicraft.behavior.menu.SlotSnapshot;

/**
 * 失败收尾的关闭纪律测试：交失败之前先关上并复核真的关了；第一次没关上补请一次；
 * 补试也没关上如实报"界面还留着"，不再有第三次请关。
 */
class MenuCloseOutTest {

    /** 界面通道替身：关闭请求记录照实记，界面开不开由测试脚本拨动。 */
    private static class FakeChannel implements MenuChannel {
        boolean open = true;
        /** 第几次请关真正把界面关上；0 表示永远关不上（实机残窗的样子）。 */
        int closesOnRequest;
        int closeRequests;

        @Override public boolean stillOpen() { return open; }
        @Override public boolean cursorCarrying() { return false; }
        @Override public SlotSnapshot cursor() { return SlotSnapshot.empty(); }
        @Override public boolean click(int slot, int button) { return true; }
        @Override public boolean quickMove(int slot) { return true; }
        @Override public boolean selectTradeOffer(int offerIndex) { return true; }
        @Override public void requestClose() {
            closeRequests++;
            if (closeRequests == closesOnRequest) open = false;
        }
    }

    private static int 等到期限(MenuCloseOut closeOut) {
        int ticks = 0;
        while (closeOut.tick() == MenuCloseOut.Outcome.KEEP_WAITING && ++ticks < MenuCloseOut.WAIT_TICKS * 3) {
            // 逐刻等到期限。
        }
        return ticks;
    }

    @Test
    void 第一次请关后界面关上了才收尾完成() {
        FakeChannel channel = new FakeChannel();
        channel.closesOnRequest = 1;
        MenuCloseOut closeOut = new MenuCloseOut(channel);
        assertEquals(MenuCloseOut.Outcome.KEEP_WAITING, closeOut.tick(), "请关那一步先推进，不立刻下结论");
        assertEquals(MenuCloseOut.Outcome.CLOSED, closeOut.tick(), "界面真的不在了才算收干净");
        assertEquals(1, channel.closeRequests);
    }

    @Test
    void 第一次到期限没关上补请一次后关上() {
        FakeChannel channel = new FakeChannel();
        channel.closesOnRequest = 2;
        MenuCloseOut closeOut = new MenuCloseOut(channel);
        closeOut.tick();
        等到期限(closeOut);
        assertEquals(MenuCloseOut.Outcome.CLOSED, closeOut.tick(), "补请的那一次把界面关上了");
        assertEquals(2, channel.closeRequests);
    }

    @Test
    void 两次都没关上如实报残窗还留着() {
        FakeChannel channel = new FakeChannel();
        channel.closesOnRequest = 0;
        MenuCloseOut closeOut = new MenuCloseOut(channel);
        closeOut.tick();
        等到期限(closeOut);
        assertEquals(MenuCloseOut.Outcome.LEFT_OPEN, closeOut.tick(), "补试也没关上，不冒充收干净了");
        assertEquals(2, channel.closeRequests, "补试只有一次，不出现第三次请关");
    }

    @Test
    void 请关被推迟时逐刻询问会把它补上() {
        // 实机场景的样子：界面通道里还有没结清的操作，第一次请关被推迟；结清后下一次询问补请关并关上。
        FakeChannel channel = new FakeChannel() {
            @Override public void requestClose() {
                if (closeRequests == 0) {
                    // 第一次请关时上面还有没结清的操作：不关，推迟一次。
                    closeRequests++;
                    return;
                }
                closeRequests++;
                open = false;
            }
        };
        MenuCloseOut closeOut = new MenuCloseOut(channel);
        closeOut.tick();
        等到期限(closeOut);
        assertEquals(MenuCloseOut.Outcome.CLOSED, closeOut.tick(), "推迟的关界面在下一次逐刻询问时补上");
        assertEquals(2, channel.closeRequests);
    }
}
