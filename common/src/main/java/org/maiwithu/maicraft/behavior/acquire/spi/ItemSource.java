// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.spi;

import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.kernel.ability.EstimationState;
import org.maiwithu.maicraft.kernel.task.Action;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 物品来源：身上、容器、合成、烧炼、采集、采掘、交易……都长一个样子。
 * 来源先被问价（能拿多少、代价、风险、超不超出许可），被选中后再开始执行；
 * 两步之间世界可能变了，执行时以当时的现场为准，数量以执行后的重新清点为准。
 *
 * <p>实现由行为层与联动模组共同提供，启动时明确登记，不用 ServiceLoader。
 */
public interface ItemSource {

    /** 来源的名字，例如"身上的背包""记得的箱子""合成"。 */
    String describe();

    /**
     * 来源属于哪条途径：取值就是拿东西的 via 可选值，说明写进能力说明的参数表。
     * via 给了就只走指定途径：引擎按它过滤来源；结果细节 obtained_via 也用它回答东西从哪来的。
     * 一个实现只认一条途径；合成与烧炼是两条途径，分别登记各自的来源实例。
     * 自带的几条是 AcquireVia 上的常量；联动模组的来源自己报一条带说明的途径。
     */
    AcquireVia via();

    /** 问价：回答能拿到多少、代价、风险；给不了、超出许可或还不支持，都如实回答。 */
    SourceQuote quote(ItemRequest request, SourceContext context);

    /**
     * 按一次被选中的报价开始执行：返回的动作逐刻推进，把物品弄进背包算做完。
     * 问价与动手之间世界可能变了，来源动手前重新看现场；做不成以问题失败，由引擎换下一个来源。
     * 现场已经做不了（设施没了、记忆过时、现场动作没接上）时返回 empty，由引擎换下一个来源。
     */
    Optional<Action> begin(ItemRequest request, SourceQuote.Offer offer, SourceContext context);

    /**
     * 只看不拿：报价要"打开看一眼才知道有没有"的来源（身上的 AE 终端这五分钟没开过）给一个看一眼的动作，
     * 看完记下存货、关上。几种做法分不出先后（每种木头在 AE 那里都报"看一眼"）时，先看清再挑。
     * 不用看或看不了给空。
     */
    default Optional<Action> look(ItemRequest request, SourceContext context) {
        return Optional.empty();
    }

    /**
     * 估算时问：照这份报价动手，身上还缺、要先交给引擎去备的原料有哪几样（每样一条请求，件数是还缺的）。
     * 现做的来源（合成、烧炼）回答；现成拿的来源没有原料要备，默认为空。
     * 只在估算里问，不放进每次报价——问价每刻都可能重来，备料清单要按配方再挑一遍原料，没必要次次算。
     */
    default List<ItemRequest> missingIngredients(ItemRequest request, SourceQuote.Offer offer, SourceContext context) {
        return List.of();
    }

    /**
     * 带前面步骤推演的版本：和上面一样列出还缺哪些原料，但可以在推演里已经有、或者会被前面步骤用掉时算进去。
     * 现做类来源覆写它；不认推演的来源沿用上一份现场清单。
     */
    default List<ItemRequest> missingIngredients(ItemRequest request, SourceQuote.Offer offer, SourceContext context,
            EstimationState before) {
        return missingIngredients(request, offer, context);
    }

    /**
     * 估算时问：照这份报价做成这一件，会往推演账上多出（正数）或用掉（负数）哪些物品。
     * 现做类来源按配方真实批量、扣掉整份原料后回答，让前面的准备与后面的消耗能对得上；
     * 没有特殊结算的来源返回空，由引擎按"多拿请求的件数"记。
     */
    default Optional<Map<String, Long>> estimatedStockChanges(ItemRequest request, SourceQuote.Offer offer,
            SourceContext context) {
        return Optional.empty();
    }

    /**
     * 估算时问：照这份报价动手要挖 {@code offer.digging()} 里的几格方块，用哪件工具、磨掉多少耐久——
     * 身上的这件还剩多少耐久按推演账里磨掉的与现做的把数换算（前面步骤挖过就按扣过的算），
     * 推演账里没有就读此刻真身；撑不住时按现做一把的算法算要再做几把。挖方块的来源回答；
     * 没有够格的工具（要现做第一把）或不挖方块返回空。只在估算里问，不放进报价。
     */
    default Optional<ToolWear> estimatedDigging(ItemRequest request, SourceQuote.Offer offer, SourceContext context) {
        return Optional.empty();
    }

    /**
     * 估算时问：照这份报价做成这一步会把哪台设施留在世界不收回（放下就留着的熔炉、酿造台）。
     * 用完收回的工作台、石切台这类不交给它，后面步骤仍按现场重新摆；默认没有。
     */
    default List<EstimationState.Station> estimatedStations(ItemRequest request, SourceQuote.Offer offer,
            SourceContext context) {
        return List.of();
    }
}
