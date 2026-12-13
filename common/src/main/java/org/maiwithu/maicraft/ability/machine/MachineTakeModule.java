// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.machine;

import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.maiwithu.maicraft.game.ModIdentity;
import org.maiwithu.maicraft.kernel.ability.AbilityDoc;
import org.maiwithu.maicraft.kernel.ability.AbilityModule;
import org.maiwithu.maicraft.kernel.ability.AbilitySpec;
import org.maiwithu.maicraft.kernel.ability.ExecutionMode;
import org.maiwithu.maicraft.kernel.ability.Listing;
import org.maiwithu.maicraft.kernel.goal.StepContext;
import org.maiwithu.maicraft.kernel.goal.StepDecision;
import org.maiwithu.maicraft.kernel.goal.TargetKind;
import org.maiwithu.maicraft.kernel.param.ParamSpec;
import org.maiwithu.maicraft.kernel.param.ParamSpecs;
import org.maiwithu.maicraft.kernel.param.ParamType;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.TaskFactories;

/**
 * 从机器里取东西的能力：点开机器的界面，把点名的那样东西（燃料格里的空桶、输出格压着的旧货）
 * 拿几件回背包，一台机器一次。做东西用 machine_run，往机器里放东西用 deposit，这里是反方向的一步。
 */
final class MachineTakeModule implements AbilityModule {

    private final MachineServices services;
    private final AbilitySpec spec = new AbilitySpec(
            ModIdentity.MOD_ID + ":machine_take",
            "从一台机器的界面格子里取东西：燃料格、输入格、输出格里的几件拿回背包",
            AbilityDoc.forAbility("machine_take"),
            ParamSpecs.of(
                    ParamSpec.of("item", ParamType.ITEM_OR_TAG).required()
                            .doc("要拿出什么（具体物品 ID）").build(),
                    ParamSpec.of("count", ParamType.INTEGER).range(1, 64).defaultValue(1)
                            .doc("要拿几件；机器里现成的不够时拿光现有的并写明").build()),
            Set.of(TargetKind.HERE, TargetKind.SEEN, TargetKind.LANDMARK, TargetKind.POSITION),
            ExecutionMode.CONTROLS_PLAYER,
            Set.of(),
            List.of(),
            Listing.LISTED);

    MachineTakeModule(MachineServices services) {
        this.services = services;
    }

    @Override public AbilitySpec spec() {
        return spec;
    }

    // 参数在参数规格里已校过；item 统一小写；取的是具体的东西，给标签当场说清。
    @Override public StepDecision decide(StepContext step) {
        var params = step.goal().params();
        String item = params.text("item").toLowerCase(Locale.ROOT);
        int count = (int) (params.has("count") ? params.integer("count") : 1);
        if (item.startsWith("#")) {
            String message = "machine_take 只认具体物品 ID，不收标签：" + item;
            return new StepDecision.Finish(TaskResult.failed(message,
                    Problem.of(Problem.Kind.INVALID_PARAMETER, message, null)));
        }
        return new StepDecision.Run(new MachineTakeInput(step.goal().target(), item, count,
                step.goal().permissions()));
    }

    @Override public void registerTasks(TaskFactories factories) {
        factories.register(MachineTakeInput.class, input -> new MachineTakeTask(input, services));
    }
}
