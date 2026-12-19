// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.server.compat.ae2;

import java.util.Optional;

import com.google.gson.JsonObject;

/**
 * ME 网络汇总写成回答 JSON 的接口：网格汇总与扩展明细翻成 ae2.network 的完整回答（found 在内）。
 * 键名与客户端读回答共用 compat.ae2.MeNetworkReplyFields 那一条登记，写键的实现直接引用登记类，
 * 两端一起过编译。回答分两层：顶层的标量读数与对象数组键，数组元素里的行键也登记在同一个类。
 * 直接写回答 JSON 的实现在 NeoForge 模块（server 层不引 compat，键名从两边都够得着的那一侧写）。
 */
public interface MeNetworkReplyJson {

    /**
     * 一张网的汇总与扩展明细翻成回答；扩展明细缺席时只写基础汇总字段（向后兼容，不写空的扩展键）。
     *
     * @param summary 服务端读到的网格汇总
     * @param detail  扩展明细（供电消耗、CPU 作业、样板容器、化学品存量）；这一格的网没有扩展明细时为空
     * @return 回答 JSON：found、基础汇总、有则扩展明细
     */
    JsonObject json(Ae2GridReads.GridSummary summary, Optional<Ae2NetworkServerExtras.NetworkDetail> detail);

    /** 没接回答写出实现时的空实现：网络汇总照读，但答不出回答体。 */
    MeNetworkReplyJson NONE = (summary, detail) -> new JsonObject();
}
