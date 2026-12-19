// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.observe;

/**
 * 这次拿东西途中已经用掉的一份东西：备料用掉的材料、用坏的工具（consumed），
 * 或腾背包丢掉的（dropped）。从任务记账口的变化抄来，已确认发生才记。
 *
 * @param kind         consumed 或 dropped
 * @param what         物品写法，例如 minecraft:coal
 * @param count        用掉几件
 * @param fromReserved 其中几件是调用方预留着的；没动预留为 0
 */
public record Consumption(String kind, String what, int count, int fromReserved) {

    public Consumption {
        kind = kind == null ? "" : kind;
        what = what == null ? "" : what;
        if (count < 0) count = 0;
        if (fromReserved < 0) fromReserved = 0;
    }
}
