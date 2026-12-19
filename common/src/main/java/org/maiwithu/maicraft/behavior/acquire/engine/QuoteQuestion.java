// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.engine;

import java.util.List;

import org.maiwithu.maicraft.behavior.acquire.field.DropsFrom;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemSource;
import org.maiwithu.maicraft.behavior.acquire.spi.StarvingFoodReport;
import org.maiwithu.maicraft.behavior.acquire.spi.WantedItem;
import org.maiwithu.maicraft.kernel.ability.EstimationState;
import org.maiwithu.maicraft.kernel.goal.Permissions;

/**
 * 一种问法：认"这次问价和以前哪一次是同一种问法"的键，问价记忆全仓只按它存一份。
 * 要什么、几件、偏好与掉落线索、饿急通报、许可、算不算现做、限定，做法不拿来当原料的那段外层，
 * 以及问价时按哪一份推演账看现场（出发点、已推演的刻数、留在世界的设施）——
 * 这些任何一样不同，来源的回答就可能不同，不能借用一个答另一个。给不给你想要的，报价只认这些；
 * 用途只是给人看的说明，不影响报价，不进键。问遍各来源的那一种问法不指名来源，{@code source} 为 null。
 */
record QuoteQuestion(ItemSource source, WantedItem wanted, int count, List<String> prefer, DropsFrom dropsFrom,
        StarvingFoodReport foodReport, Permissions permissions, boolean includeMaking,
        ItemAcquisition.Scope scope, List<WantedItem> outerWanted, EstimationState projection) {

    QuoteQuestion {
        prefer = prefer == null ? List.of() : List.copyOf(prefer);
        outerWanted = outerWanted == null ? List.of() : List.copyOf(outerWanted);
        projection = projection == null ? EstimationState.empty() : projection;
    }

    /** 向一个来源问一次价的问法；问遍各来源的那一种把来源留空、不带限定。 */
    static QuoteQuestion ofSource(ItemSource source, ItemRequest request, Permissions permissions,
            boolean includeMaking, ItemAcquisition.Scope scope, List<WantedItem> outerWanted,
            EstimationState projection) {
        return new QuoteQuestion(source, request.wanted(), request.count(), request.prefer(), request.dropsFrom(),
                request.foodReport(), permissions, includeMaking, scope, outerWanted, projection);
    }

    /** 去掉外层正在要的东西后的无环通用键：未撞到外层约束的子问题按它存一份，跨任意外层分支复用。 */
    QuoteQuestion withoutOuter() {
        return outerWanted.isEmpty() ? this
                : new QuoteQuestion(source, wanted, count, prefer, dropsFrom, foodReport, permissions,
                        includeMaking, scope, List.of(), projection);
    }

    /** 这条问法是否带着非空外层约束。 */
    boolean hasOuter() {
        return !outerWanted.isEmpty();
    }
}
