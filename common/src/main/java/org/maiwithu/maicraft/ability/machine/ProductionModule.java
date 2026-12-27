// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.machine;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;

import org.maiwithu.maicraft.game.ModIdentity;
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
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.TaskFactories;

/** 只有明列在同一张生产单里的独立任务才可同时开工。 */
final class ProductionModule implements AbilityModule {
    private final MachineServices services;
    private final AbilitySpec spec = new AbilitySpec(ModIdentity.MOD_ID + ":machine_production",
            "按生产单安排多台机器同时加工，前置任务完成后再开工",
            AbilityDoc.forAbility("machine_production"),
            ParamSpecs.of(ParamSpec.of("jobs", ParamType.JSON_ARRAY).required()
                            .doc("生产单，1 到 16 项，每项 {x,y,z,item,count?,after?}，after 为从 1 开始的前置任务编号数组").build(),
                    ParamSpec.of("max_seconds", ParamType.INTEGER).range(1, 3600).defaultValue(300)
                            .doc("每项投完料最多等产物多少秒").build()),
            Set.of(), ExecutionMode.CONTROLS_PLAYER, Set.of(), List.of(), Listing.LISTED);
    private static final ParamSpecs ITEM = ParamSpecs.of(ParamSpec.of("item", ParamType.ITEM_OR_TAG)
            .required().doc("这台机器要做的物品").build());

    ProductionModule(MachineServices services) {
        this.services = services;
    }

    @Override public AbilitySpec spec() {
        return spec;
    }

    @Override public StepDecision decide(StepContext step) {
        var params = step.goal().params();
        try {
            var jobs = parse(params.json("jobs").getAsJsonArray());
            int seconds = params.has("max_seconds") ? (int) params.integer("max_seconds") : 300;
            return new StepDecision.Run(new ProductionInput(jobs, seconds, step.goal().permissions()));
        } catch (IllegalArgumentException invalid) {
            String reason = invalid.getMessage();
            return new StepDecision.Finish(TaskResult.failed("生产单写法有误",
                    Problem.of(Problem.Kind.INVALID_PARAMETER, reason)));
        }
    }

    static List<ProductionInput.Job> parse(JsonArray array) {
        if (array.isEmpty() || array.size() > ProductionSchedule.MAX_JOBS) {
            throw new IllegalArgumentException("jobs 需要 1 到 16 项");
        }
        List<ProductionInput.Job> jobs = new ArrayList<>();
        for (JsonElement entry : array) {
            String prefix = "第 " + (jobs.size() + 1) + " 项的 ";
            if (!entry.isJsonObject()) throw new IllegalArgumentException(prefix + "内容要写成对象");
            JsonObject row = entry.getAsJsonObject();
            for (String key : row.keySet()) {
                if (!Set.of("x", "y", "z", "item", "count", "after").contains(key)) {
                    throw new IllegalArgumentException(prefix + key + " 不是生产单字段");
                }
            }
            BlockPos cell = new BlockPos(integer(row.get("x"), prefix + "x"), integer(row.get("y"), prefix + "y"),
                    integer(row.get("z"), prefix + "z"));
            int count = row.has("count") ? integer(row.get("count"), prefix + "count") : 1;
            if (count < 1 || count > 64) throw new IllegalArgumentException(prefix + "count 要在 1 到 64 之间");
            JsonObject item = new JsonObject();
            item.add("item", row.get("item"));
            var parsed = ITEM.parse(item);
            if (!parsed.ok() || parsed.params().text("item").startsWith("#")) {
                throw new IllegalArgumentException(prefix + "item 要写目标物品 ID");
            }
            int after = 0;
            if (row.has("after")) {
                if (!row.get("after").isJsonArray()) throw new IllegalArgumentException(prefix + "after 要写编号数组");
                for (var value : row.getAsJsonArray("after")) {
                    int number = integer(value, prefix + "after");
                    if (number < 1 || number > array.size()) throw new IllegalArgumentException(prefix + "前置编号超出生产单");
                    after |= 1 << (number - 1);
                }
            }
            jobs.add(new ProductionInput.Job(cell, parsed.params().text("item"), count, after));
        }
        // 可以引用后面的项。只有剥去全部能开工的项仍有剩余时，才是互相等着的循环。
        int done = 0;
        while (done != (1 << jobs.size()) - 1) {
            int before = done;
            for (int i = 0; i < jobs.size(); i++) if ((jobs.get(i).after() & ~done) == 0) done |= 1 << i;
            if (before == done) throw new IllegalArgumentException("after 存在循环依赖，请检查前置编号");
        }
        return List.copyOf(jobs);
    }

    private static int integer(JsonElement value, String name) {
        if (value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber()) {
            try {
                return value.getAsBigDecimal().intValueExact();
            } catch (NumberFormatException | ArithmeticException ignored) {
                // 坐标溢出或带小数时不能截到另一台机器上去。
            }
        }
        throw new IllegalArgumentException(name + " 要写整数");
    }

    @Override public void registerTasks(TaskFactories factories) {
        factories.register(ProductionInput.class, input -> new ProductionTask(input, services));
    }
}
