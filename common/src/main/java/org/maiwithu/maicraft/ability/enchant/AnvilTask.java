// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.enchant;

import java.util.function.Supplier;

import net.minecraft.world.inventory.AnvilMenu;

import org.maiwithu.maicraft.behavior.menu.MenuOpening;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.progress.ProgressTracker;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.Next;
import org.maiwithu.maicraft.kernel.task.PhasedTask;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.behavior.menu.SlotSnapshot;

/** 走近铁砧并打开，只操作这一次认领的界面，途中关窗也不重放。 */
final class AnvilTask extends PhasedTask<AnvilTask.Phase> {
    enum Phase { OPEN, WORK }

    private final AnvilInput input;
    private final MenuOpening opening;
    private final Supplier<PlayerContext> contexts;
    private AnvilMenuWork work;

    AnvilTask(AnvilInput input, MenuOpening opening, Supplier<PlayerContext> contexts) {
        super("铁砧", Phase.OPEN, new ProgressTracker(20 * 150, Long.MAX_VALUE));
        this.input = input;
        this.opening = opening;
        this.contexts = contexts;
    }

    @Override protected Action enter(Phase phase) {
        if (phase == Phase.OPEN) return opening;
        return work;
    }

    @Override protected Next<Phase> tick(Phase phase, TickContext context) {
        if (phase == Phase.OPEN) return runActionThen(context, () -> {
            work = new AnvilMenuWork(input, opening.opened().orElseThrow(), this::quote, this::rename, records());
            return Next.go(Phase.WORK, "已打开界面，核对铁砧和材料");
        });
        return runActionThen(context, () -> Next.done(TaskResult.done(work.summary())));
    }

    private AnvilQuote quote() {
        PlayerContext context = contexts.get();
        if (context == null || context.player() == null
                || !(context.player().containerMenu instanceof AnvilMenu anvil)) return null;
        // 费用按铁砧同步的读数，角色经验按玩家本人的等级，两者到达时机可能不同。
        return new AnvilQuote(SlotSnapshot.of(anvil.getSlot(2).getItem()), anvil.getCost(),
                context.player().experienceLevel, context.player().hasInfiniteMaterials());
    }

    private void rename(String name) {
        PlayerContext context = contexts.get();
        context.menuActions().nameOnAnvil(context, name);
    }
}
