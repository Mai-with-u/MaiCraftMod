// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.enchant;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Supplier;

import net.minecraft.core.BlockPos;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import org.maiwithu.maicraft.behavior.menu.MenuOpening;
import org.maiwithu.maicraft.behavior.menu.SlotSnapshot;
import org.maiwithu.maicraft.behavior.travel.planning.SceneSeenTargets;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.ability.AbilityDoc;
import org.maiwithu.maicraft.kernel.ability.AbilityModule;
import org.maiwithu.maicraft.kernel.ability.AbilitySpec;
import org.maiwithu.maicraft.kernel.ability.ExecutionMode;
import org.maiwithu.maicraft.kernel.ability.Listing;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.goal.StepContext;
import org.maiwithu.maicraft.kernel.goal.StepDecision;
import org.maiwithu.maicraft.kernel.goal.Target;
import org.maiwithu.maicraft.kernel.goal.TargetKind;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.param.ParamSpec;
import org.maiwithu.maicraft.kernel.param.ParamSpecs;
import org.maiwithu.maicraft.kernel.param.ParamType;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.TaskFactories;

/** 在指定铁砧给物品改名、给装备打书或合并两本附魔书。没有等级上限就只看报价。 */
public final class AnvilModule implements AbilityModule {
    private final Supplier<PlayerContext> contexts;
    private final BiFunction<BlockPos, Permissions, MenuOpening> openings;
    private final SceneSeenTargets seen;

    private final AbilitySpec spec = new AbilitySpec("maicraft:anvil",
            "用铁砧改名、打书或合并附魔书。只给 item 查材料格号，不给 max_levels 只看报价",
            AbilityDoc.forAbility("anvil"), ParamSpecs.of(
                    ParamSpec.of("item", ParamType.TEXT).required().doc("左边那件物品的注册 ID").build(),
                    ParamSpec.of("inventory_slot", ParamType.INTEGER).range(0, 35).doc("左边原物的背包格号").build(),
                    ParamSpec.of("book_slot", ParamType.INTEGER).range(0, 35).doc("右边附魔书的背包格号").build(),
                    ParamSpec.of("name", ParamType.TEXT).doc("改成的名字，只打书时省略").build(),
                    ParamSpec.of("max_levels", ParamType.INTEGER).range(0, Integer.MAX_VALUE)
                            .doc("最多允许铁砧收多少级，省略时只看成品和报价").build()),
            Set.of(TargetKind.POSITION, TargetKind.SEEN), ExecutionMode.CONTROLS_PLAYER,
            Set.of(), List.of(), Listing.LISTED);

    public AnvilModule(Supplier<PlayerContext> contexts, BiFunction<BlockPos, Permissions, MenuOpening> openings,
                       SceneSeenTargets seen) {
        this.contexts = contexts;
        this.openings = openings;
        this.seen = seen;
    }

    @Override public AbilitySpec spec() { return spec; }

    @Override public StepDecision decide(StepContext step) {
        PlayerContext context = contexts.get();
        if (context == null || context.player() == null || context.gameLevel() == null) return StepDecision.NOT_READY;
        var args = step.goal().params();
        String id = args.text("item");
        var items = context.player().getInventory().items;
        // 只查身上有哪些候选。需要动手时始终按格号取，不自动挑选同名物品。
        if (!args.has("inventory_slot") && !args.has("name") && !args.has("book_slot") && !args.has("max_levels")) {
            List<String> choices = new ArrayList<>();
            for (int i = 0; i < Math.min(items.size(), 36); i++) {
                ItemStack stack = items.get(i);
                if (!stack.isEmpty() && (stack.is(Items.ENCHANTED_BOOK) || ItemFacts.of(stack).itemId().equals(id))) {
                    choices.add("背包格 " + i + " " + AnvilQuote.describe(stack));
                }
            }
            return new StepDecision.Finish(TaskResult.done(choices.isEmpty()
                    ? "身上没有 " + id + " 或附魔书" : String.join("，", choices)));
        }
        if (!args.has("inventory_slot") || (!args.has("name") && !args.has("book_slot"))) {
            return fail(Problem.Kind.INVALID_PARAMETER, "指定 inventory_slot，并给出 name 或 book_slot");
        }
        int slot = (int) args.integer("inventory_slot");
        int book = args.has("book_slot") ? (int) args.integer("book_slot") : -1;
        if (book == slot) return fail(Problem.Kind.INVALID_PARAMETER, "左右两件材料不能是同一格");
        if (items.get(slot).isEmpty() || !ItemFacts.of(items.get(slot)).itemId().equals(id)) {
            return fail(Problem.Kind.NEED_ITEM, "背包格 " + slot + " 里没有 " + id);
        }
        if (book >= 0 && !items.get(book).is(Items.ENCHANTED_BOOK)) {
            return fail(Problem.Kind.NEED_ITEM, "背包格 " + book + " 里没有附魔书");
        }
        WorldPosition at = resolve(step.goal().target());
        if (at == null) return fail(Problem.Kind.INVALID_PARAMETER, "请指定铁砧的方块观察编号或完整坐标");
        if (at.dimension() != null && !at.dimension().equals(context.gameLevel().dimension().location().toString())) {
            return fail(Problem.Kind.UNREACHABLE, "铁砧在另一个维度 " + at.dimension());
        }
        return new StepDecision.Run(new AnvilInput(new BlockPos(at.x(), at.y(), at.z()), step.goal().permissions(),
                slot, SlotSnapshot.of(items.get(slot)), book, book < 0 ? SlotSnapshot.empty() : SlotSnapshot.of(items.get(book)),
                args.has("name") ? args.text("name") : null, args.has("max_levels") ? (int) args.integer("max_levels") : null));
    }

    private WorldPosition resolve(Target target) {
        if (target instanceof Target.Seen block && block.id().startsWith("b")) return seen.positionOf(block.id()).orElse(null);
        if (target instanceof Target.Position pos && pos.y() != null) {
            return new WorldPosition(pos.x(), pos.y(), pos.z(), pos.dimension());
        }
        return null;
    }

    private static StepDecision fail(Problem.Kind kind, String why) {
        return new StepDecision.Finish(TaskResult.failed(why, Problem.of(kind, why)));
    }

    @Override public void registerTasks(TaskFactories factories) {
        factories.register(AnvilInput.class, input -> new AnvilTask(input,
                openings.apply(input.at(), input.permissions()), contexts));
    }
}
