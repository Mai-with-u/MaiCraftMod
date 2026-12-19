// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.engine;

import java.util.List;
import java.util.function.Consumer;

import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.kernel.ability.GoalEstimate;
import org.maiwithu.maicraft.kernel.ability.EstimationState;
import org.maiwithu.maicraft.game.interaction.DigTool;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.TaskRecords;

/**
 * 发起一次拿东西的入口：拿到物品的引擎以这个样子交给能力与任务，
 * 判断与任务用替身测的时候不必造出一台真引擎。
 * 语义与 {@link ItemAcquisition#need}、{@link ItemAcquisition#needSeveral} 一致；引擎是它目前的唯一实现。
 */
public interface StartsAcquisition {

    /**
     * 带限定的一次拿东西：只走指定途径、只考虑愿意走的距离、只在给定的半径里找，
     * 实际拿到东西时把途径报告给 onDelivered；来源动作里点了但没能确认结果的交互、
     * 途中腾地方存了丢了什么，都记进发起任务的记账口 records（没能确认的不能盲目重做）。
     */
    Action need(ItemRequest request, Permissions permissions,
            ItemAcquisition.Scope scope, Consumer<String> onDelivered, TaskRecords records);

    /**
     * 一次要几样：一张要货单逐样去弄，每样仍按上面那套问价、挑路、重新清点；
     * 哪一样被顺手拿到就不再单独去弄，一样弄不到不耽误别的。
     * 拿到一部分以问题失败收场时，价钱认到的那些照旧进背包、由发起任务重新清点。
     */
    Action needSeveral(List<ItemRequest> requests, Permissions permissions,
            ItemAcquisition.Scope scope, Consumer<String> onDelivered, TaskRecords records);

    /**
     * 同上，并带上目标里点名的挖方块工具：途中要挖方块时只用那一件。
     * 实现不认点名时按原样办，接口层不挡。
     */
    default Action needSeveral(List<ItemRequest> requests, Permissions permissions,
            ItemAcquisition.Scope scope, Consumer<String> onDelivered, TaskRecords records, DigTool digTool) {
        return needSeveral(requests, permissions, scope, onDelivered, records);
    }

    /**
     * 这一场拿到现在为止试过的办法与结果，一句一条、同样的只讲一次：
     * 卡住收场时由发起任务摊平讲给 LLM，不倒出逐层嵌套的进行经过（那串括号读的人要从里面找真正的问题）。
     * 不在拿东西的过程中、或实现不记这件事时为空串。
     */
    default String triedSoFar() {
        return "";
    }

    /**
     * 估一张要货单：只问价不拿，限定（途径、距离、半径）照这次的写法，只管最外层要的那几样，原料不带。
     * 每样一份，合起来取最重的档位、秒数相加；实现不估时每样都是"估不了"。
     */
    default GoalEstimate estimate(List<ItemRequest> requests, Permissions permissions, ItemAcquisition.Scope scope) {
        return GoalEstimate.several(AcquisitionEstimates.describeAll(requests), requests.stream()
                .map(request -> GoalEstimate.unknown(request.wanted().specifier() + " ×" + request.count(),
                        "拿东西的引擎还没接上"))
                .toList());
    }

    /**
     * 估一张要货单，并带上前面步骤推演到的位置、时刻与物品变化：后面的步骤从推演到的位置起算，
     * 不把角色当成还在出发点。实现不认推演时按上面那份现场估算。
     */
    default GoalEstimate estimate(List<ItemRequest> requests, Permissions permissions, ItemAcquisition.Scope scope,
            EstimationState before) {
        return estimate(requests, permissions, scope);
    }
}
