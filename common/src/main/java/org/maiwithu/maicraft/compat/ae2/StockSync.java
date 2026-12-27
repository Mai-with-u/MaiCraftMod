// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.ae2;

/**
 * 一次打开终端后连续看到的存货表。AE2 分包发货，第一包有货也可能还有下一包。
 * 没有末包标记，按连续多刻条目数稳定来估计。界面留着继续看时，后来又变了就重新等。
 */
final class StockSync {
    static final int STABLE_TICKS = 10;
    private static final int WAIT_TICKS = 100;

    private int lastSize = -1;
    private int stableTicks;
    private int waited;

    /** 每刻取样一次。读不到表或断开时用负数打断稳定计时，不把它当作空表。 */
    void sample(int size) {
        waited++;
        stableTicks = size >= 0 && size == lastSize ? stableTicks + 1 : 0;
        lastSize = size;
    }

    /** 读到的仍是稳定下来的那份表，才可以据此判断没有某样东西。 */
    boolean complete(int size) {
        return size >= 0 && lastSize == size && stableTicks >= STABLE_TICKS;
    }

    /** 只限制动作等待时间，等到上限不能证明已经看全。 */
    boolean timedOut() {
        return waited >= WAIT_TICKS && !complete(lastSize);
    }
}
