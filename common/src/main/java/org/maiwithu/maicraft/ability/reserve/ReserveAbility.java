// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.reserve;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import com.google.gson.JsonElement;

import org.maiwithu.maicraft.behavior.acquire.WantedItemEntries;
import org.maiwithu.maicraft.behavior.acquire.engine.ReadsItemRegistry;
import org.maiwithu.maicraft.behavior.inventory.ReservedItems;
import org.maiwithu.maicraft.kernel.ability.AbilityDoc;
import org.maiwithu.maicraft.kernel.ability.AbilityModule;
import org.maiwithu.maicraft.kernel.ability.AbilitySpec;
import org.maiwithu.maicraft.kernel.ability.ExecutionMode;
import org.maiwithu.maicraft.kernel.ability.Listing;
import org.maiwithu.maicraft.kernel.goal.StepContext;
import org.maiwithu.maicraft.kernel.goal.StepDecision;
import org.maiwithu.maicraft.kernel.param.ParamSpec;
import org.maiwithu.maicraft.kernel.param.ParamSpecs;
import org.maiwithu.maicraft.kernel.param.ParamType;
import org.maiwithu.maicraft.kernel.param.ParamValues;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.TaskFactories;

/**
 * 预留能力：调用方攒着东西时写下"身上这几样各留够几件"，角色自己做主时（现做工具、垫脚、趁空吃、腾背包……）
 * 就不动它们；下令的目标要用时先用不留的，不够才动预留的并扣掉。不占身体，execute 当场返回，手上的活照做；
 * 写下的预留一直有效，跟着这个世界存下来，用 cancel 撤。
 *
 * <p>参数在这里一次核对齐：物品 ID 写岔、件数写成 count、写了不认识的字段，全部攒齐一次报全，一条都不写进去。
 */
public final class ReserveAbility implements AbilityModule {

    /** 一次最多写几样：攒料用的预留是几样要紧的东西，几十样就该想想是不是在把整个背包锁住。 */
    static final int MAX_ITEMS = 32;

    private final ReservedItems reserved;
    private final ReadsItemRegistry registry;

    public ReserveAbility(ReservedItems reserved, ReadsItemRegistry registry) {
        this.reserved = Objects.requireNonNull(reserved, "reserved");
        this.registry = Objects.requireNonNull(registry, "registry");
    }

    @Override
    public AbilitySpec spec() {
        return new AbilitySpec(
                "maicraft:reserve",
                "预留身上攒着的东西：写下这几样各留够几件，角色自己做主时不动它们，下令的目标不够才用、用了扣掉；一直有效，不占身体",
                AbilityDoc.forAbility("reserve"),
                ParamSpecs.of(
                        ParamSpec.of("operation", ParamType.CHOICE).defaultValue("set")
                                .choices("set", "cancel")
                                .doc("set 写下这几样各留够几件（默认，没提到的不变）；cancel 这几样不再留，不给 items 就全部撤掉").build(),
                        ParamSpec.of("items", ParamType.JSON_ARRAY)
                                .doc("[{item, at_least}]：item 是物品 ID 或 # 标签；at_least 是身上要留够的件数（1 起），"
                                        + "不写就是这一样全都留着；cancel 时只看 item，也可以直接写物品 ID 的列表").build()),
                Set.of(),
                ExecutionMode.MEMORY_ONLY,
                Set.of(),
                List.of(),
                Listing.LISTED);
    }

    @Override
    public StepDecision decide(StepContext step) {
        ParamValues params = step.goal().params();
        boolean cancel = params.has("operation") && "cancel".equals(params.text("operation"));
        List<String> wrong = new ArrayList<>();
        if (!cancel && !params.has("items")) {
            wrong.add("要预留什么：items 写 [{\"item\": …, \"at_least\": …}]");
        }
        List<ReservedItems.Reservation> entries = params.has("items")
                ? read(params.json("items"), cancel, wrong) : List.of();
        if (!wrong.isEmpty()) {
            return new StepDecision.Finish(TaskResult.failed("预留的参数不对，一条都没写进去",
                    Problem.of(Problem.Kind.INVALID_PARAMETER, String.join("；", wrong),
                            "写 items: [{\"item\": \"minecraft:oak_planks\", \"at_least\": 40}]；撤掉写 operation=cancel")));
        }
        if (cancel) {
            return new StepDecision.Run(params.has("items")
                    ? ReserveInput.cancel(entries.stream().map(ReservedItems.Reservation::item).toList())
                    : ReserveInput.cancelAll());
        }
        return new StepDecision.Run(ReserveInput.set(entries));
    }

    // 逐项读：形状与拿东西、存东西共用一份读法（WantedItemEntries），这里只声明预留自己的约定——
    // 也认直接写物品 ID 的字符串（全都留着）、cancel 不看件数、件数写成 count 的单独提醒、
    // 不认识的字段报出来、空数组至少写一样；同一样写两次取后写的。
    private List<ReservedItems.Reservation> read(JsonElement raw, boolean cancel, List<String> wrong) {
        List<WantedItemEntries.Entry> entries = WantedItemEntries.read(raw,
                new WantedItemEntries.Declaration(MAX_ITEMS, cancel ? null : "at_least",
                        WantedItemEntries.Duplicates.KEEP_LAST, registry, true, true,
                        Set.of("item", "at_least"), "的件数写 at_least（身上留够几件），不是 count"),
                WantedItemEntries.ItemKeys.ITEM_KEY, wrong);
        return entries.stream()
                .map(entry -> new ReservedItems.Reservation(entry.specifier(),
                        entry.valueGiven() ? entry.value() : null))
                .toList();
    }

    @Override
    public void registerTasks(TaskFactories factories) {
        // 预留表是客户端全程一份、进世界时换成那个世界存着的；任务只把这次的改动写进去。
        factories.register(ReserveInput.class, input -> new ReserveTask(input, reserved));
    }
}
