// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.observe;

import org.maiwithu.maicraft.kernel.goal.WorldPosition;

/**
 * 问价时看见的一条证据：原样说明之外，带箱子位置、报价给得出几件、这条记忆的年龄与库存版本。
 * 位置给不出（例如出去找的来源）与年龄、库存版本取不到时就留空串，不编数；
 * 离线回放按位置与库存版本把同一只箱子的重复询问归成一个样本。
 *
 * @param description      给人看的一句说明，与候选同一写法
 * @param count            这条报价给得出几件；-1 表示还没打开看过、数量未知
 * @param at               这条证据指向的位置（x,y,z@维度）；没有为空串
 * @param age              记忆年龄：session 是这次会话记的，older 是更早的；取不到为空串
 * @param inventoryVersion 库存版本；现在还取不到，为空串
 */
public record EvidenceEntry(String description, int count, String at, String age, String inventoryVersion,
        int openedCount, int needed) {

    /** 只问了价或没能核实开箱内容，没有实测件数。 */
    public EvidenceEntry(String description, int count, String at, String age, String inventoryVersion) {
        this(description, count, at, age, inventoryVersion, -1, -1);
    }

    /** 到场后拿第一次看到的数核对这一步的缺口，保留最初报价供回放对照。 */
    public EvidenceEntry opened(int first, int missing) {
        return new EvidenceEntry(description, count, at, age, inventoryVersion, first, missing);
    }

    public EvidenceEntry {
        description = description == null ? "" : description;
        at = at == null ? "" : at;
        age = age == null ? "" : age;
        inventoryVersion = inventoryVersion == null ? "" : inventoryVersion;
    }

    /** 报价指向哪一格就记哪一格：来源没报位置的（出去找的）留空串。 */
    public static String positionText(WorldPosition at) {
        if (at == null) return "";
        return at.x() + "," + at.y() + "," + at.z() + (at.dimension() == null ? "" : "@" + at.dimension());
    }
}
