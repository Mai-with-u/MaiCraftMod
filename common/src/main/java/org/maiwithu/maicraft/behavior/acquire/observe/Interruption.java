// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.observe;

/**
 * 一段中断：吃饭、自卫、夜休这类临时任务插进来，这次拿东西从 begin_tick 起没再推进，
 * 到 back_tick 那一刻才回到这次拿东西。开始刻就是上一回推进的下一刻，所以中断段首尾相接。
 * 顶层拿东西回到主线的时刻就是它的结算刻。
 *
 * @param beginTick 中断开始的刻（第一刻没在推进这次拿东西）
 * @param backTick  回到这次拿东西的刻（重新推进的那一刻）
 */
public record Interruption(long beginTick, long backTick) {
}
