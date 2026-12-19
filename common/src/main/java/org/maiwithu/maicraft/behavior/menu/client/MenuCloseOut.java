// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.menu.client;


import org.maiwithu.maicraft.behavior.menu.MenuChannel;
import org.maiwithu.maicraft.behavior.menu.MenuCloseRetry;


/**
 * 失败收尾的关闭纪律：点开的界面在交出失败之前先关上，并复核真的关了才算收完尾。
 *
 * <p>只请一次就认输的话，游戏可能根本没把界面关上：残窗留在屏幕上，后面走路、干活全被挡住
 * （实机教训：一台机器的界面认不出两侧后收尾直接认输，关界面的请求超时没人补，残窗一直开着，
 * 直到角色死亡才被清掉）。所以这里先请游戏关一次，逐刻等界面真的不在了才算收完；
 * 等过一个关闭期限还没关上，补请一次；补试也没关上，如实告诉调用方界面还留着。
 */
final class MenuCloseOut {

    /** 每次请关后等界面消失的期限（刻）：与界面通道的关闭预算同量级。 */
    static final int WAIT_TICKS = 100;

    /** 一次收尾推进的结果：还在等、关上了、两次都没关上。 */
    enum Outcome { KEEP_WAITING, CLOSED, LEFT_OPEN }

    private enum Stage { CLOSE, WAIT }

    private final MenuChannel channel;
    private final MenuCloseRetry retry = new MenuCloseRetry();
    private Stage stage = Stage.CLOSE;
    private int waited;

    MenuCloseOut(MenuChannel channel) {
        this.channel = channel;
    }

    /** 逐刻推进收尾；调用方按结果决定何时交出失败。 */
    Outcome tick() {
        if (stage == Stage.CLOSE) {
            channel.requestClose();
            waited = 0;
            stage = Stage.WAIT;
            return Outcome.KEEP_WAITING;
        }
        // stillOpen 每刻推进通道里挂着的关闭；界面真的不在了才算收干净。
        if (!channel.stillOpen()) return Outcome.CLOSED;
        if (++waited < WAIT_TICKS) return Outcome.KEEP_WAITING;
        if (retry.grantOne()) {
            stage = Stage.CLOSE;
            return Outcome.KEEP_WAITING;
        }
        return Outcome.LEFT_OPEN;
    }
}
