// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation;

import net.minecraft.core.BlockPos;

/**
 * 一次走到运行里停下原因的记账：有没有人请求停下、这次停是谁要的停。
 * 三种来路分开记，停稳结算时原样报给调用方，调用方据此决定接着走还是按取消结算——
 * 自己叫的停（{@code REQUESTED}）落地停稳了原地等结算；目标被暂停的停（{@code PAUSED}）
 * 与被让路的停（{@code YIELDED}）从原地接着走。已停稳的运行又被叫停或被暂停时，
 * 这次停的归属改记后来的来路；从停稳里续走时收回请求、归属回到默认的自己叫的停。
 * 没人请求过停就直接收场的（排班把运行原地结算），按默认的自己叫的停报。
 * 什么时候真停稳、怎么收场，这些生命周期外壳留在各走到运行里，这里只管来路。
 */
public final class StopCauseTracker {

    private boolean requested;
    private WalkReport.StopCause cause = WalkReport.StopCause.REQUESTED;

    /** 请求中途停下，记下这次停是谁要的停；真停稳要等身体回到安全边界，由各走到运行自己结算。 */
    public void request(WalkReport.StopCause cause) {
        requested = true;
        this.cause = cause;
    }

    /**
     * 已停稳的运行又被叫停或被暂停：这次停的归属改记后来的来路，
     * 返回改了停下原因的已停下走到情况；停下请求的记法不动。
     */
    public WalkReport reassign(WalkReport stopped, WalkReport.StopCause cause) {
        this.cause = cause;
        return stopped.withStopCause(cause);
    }

    /** 从停稳里续走：收回停下请求，归属回到默认的自己叫的停，下一趟的停重新记账。 */
    public void resume() {
        requested = false;
        cause = WalkReport.StopCause.REQUESTED;
    }

    /** 停稳结算：已停下的走到情况带上记账的停下原因。 */
    public WalkReport stoppedReport(BlockPos feet, boolean crossedWater) {
        return WalkReport.stopped(feet, crossedWater, cause);
    }

    /** 有没有请求停下还没收回。 */
    public boolean requested() {
        return requested;
    }
}
