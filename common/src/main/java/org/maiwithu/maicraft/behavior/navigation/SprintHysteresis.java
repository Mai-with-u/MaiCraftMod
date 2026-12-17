// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation;

/**
 * 按距离启停疾跑的迟滞判断：跟人（离目标远了才疾跑）与拴绳牵行（随行实体近了才疾跑）共用这一份
 * 开关机制，阈值与方向各家自带。开着走阈值、关着走起步阈值，两道线拉开就天然迟滞，
 * 单刻在临界距离附近抖动不会把疾跑开了又收、收了又开；两道线取同一个值时，行为与不分状态的判断一致。
 */
public final class SprintHysteresis {

    /** 此刻疾跑开着吗：跟着上一次的结论走，不自交不抖。 */
    private boolean sprinting;

    /**
     * 按这一刻的距离算疾跑开关。
     *
     * @param distance    这次量的距离（离跟的目标，或离最远的随行实体）
     * @param startAt     疾跑没开时，跨过这条线就开（farMeansSprint 为真是距离变大跨过，为假是距离变小跨过）
     * @param stopAt      疾跑开着时，回到这条线内就收（方向同上，与 startAt 拉开就是迟滞量）
     * @param farMeansSprint 离得远该疾跑为真（跟人）；离得近才该疾跑为假（拴绳牵行）
     * @return 这一刻疾跑开不开
     */
    public boolean update(double distance, double startAt, double stopAt, boolean farMeansSprint) {
        if (!sprinting) {
            // 远了跑的用法，跨过起步线是"距离大于它"（跟人：离目标 d+余量 才跑）；近了跑是"距离小于等于它"。
            if (farMeansSprint ? distance > startAt : distance <= startAt) {
                sprinting = true;
            }
        } else if (farMeansSprint ? distance <= stopAt : distance > stopAt) {
            sprinting = false;
        }
        return sprinting;
    }
}
