// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.cook;

import java.util.List;
import java.util.function.Predicate;

import org.maiwithu.maicraft.behavior.menu.SlotSnapshot;

/**
 * 容器界面里几格放着的东西算不算这次自己放的：空着或认得出是这次放的 → 自己的，接着照看；
 * 认得出不是这次放的 → 别人的，这台正忙，不动它；认不出是不是这次放的 → 拿不准，先别动。
 * 看哪几格、这几格里的东西怎么认，由照看的任务当作判据传入；这里只有「空格不算有别人的东西」
 * 和「自己的、别人的、拿不准怎么分」这一份规则。纯函数。
 */
final class OthersThings {

    private OthersThings() {}

    /** 一格（或一组格）里的东西算谁的：这次自己的或空着 → 接着照看；别人的 → 正忙，不动它；认不出 → 先别动。 */
    enum Whose { OURS, OTHERS, UNSURE }

    /**
     * 判断一格：空着就没有别人的东西；有东西就问认不认得出是这次自己放的——
     * 认得出算自己的，认不出算别人的（这台正忙）。
     *
     * @param reading 格里放着的东西
     * @param own     这一格里的东西认不认得出是这次自己放的（只在格里有东西时被问）
     */
    static Whose judge(SlotSnapshot reading, Predicate<SlotSnapshot> own) {
        return reading.isEmpty() || own.test(reading) ? Whose.OURS : Whose.OTHERS;
    }

    /**
     * 判断几格（瓶位这样的整组）：全空就没有别人的东西；有东西就问这几格里的东西
     * 认不认得出是这次自己放的——认得出算自己的，认不出算别人的（这台正忙）。
     *
     * @param readings 这几格里放着的东西
     * @param own      这几格里的东西认不认得出是这次自己放的（只在格里有东西时被问）
     */
    static Whose judgeGroup(List<SlotSnapshot> readings, Predicate<List<SlotSnapshot>> own) {
        for (SlotSnapshot reading : readings) {
            if (!reading.isEmpty()) return own.test(readings) ? Whose.OURS : Whose.OTHERS;
        }
        return Whose.OURS;
    }

    /**
     * 判断几格（瓶位这样的整组），认不出的算拿不准而不是别人的：全空就没有别人的东西；
     * 有东西就问认不认得出是这次自己放的——认得出算自己的，认不出先别动，如实说接不下去。
     *
     * @param readings 这几格里放着的东西
     * @param own      这几格里的东西认不认得出是这次自己放的（只在格里有东西时被问）
     */
    static Whose judgeUnsure(List<SlotSnapshot> readings, Predicate<List<SlotSnapshot>> own) {
        for (SlotSnapshot reading : readings) {
            if (!reading.isEmpty()) return own.test(readings) ? Whose.OURS : Whose.UNSURE;
        }
        return Whose.OURS;
    }

    /** 一格里认得出是这次自己放的有几件：空着或认不出为 0。 */
    static int oursCount(SlotSnapshot reading, Predicate<SlotSnapshot> own) {
        return !reading.isEmpty() && own.test(reading) ? reading.count() : 0;
    }
}
