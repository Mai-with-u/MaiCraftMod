// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.construction;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluids;
import org.maiwithu.maicraft.behavior.approach.ApproachTarget;
import org.maiwithu.maicraft.behavior.approach.ProtectedCells;
import org.maiwithu.maicraft.behavior.interaction.InteractionResult;
import org.maiwithu.maicraft.behavior.interaction.InteractionOutcome;
import org.maiwithu.maicraft.game.interaction.InteractionConfirmation;
import org.maiwithu.maicraft.game.world.LavaFlow;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.result.Change;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TaskRecords;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 倒桶：实心格都放完后处理流体格。先用空桶收走声明范围内不该在的源液体，再逐格倒桶；
 * 倒进去变成了别的东西（黑曜石、圆石）如实记变化，不判失败。源格被原版自补的跳过。
 * 倒岩浆前先圈出岩浆倒下去会流到的格，先挑脚和头都不落在里面的站位；圈不清就先挑源格那一层之上的。
 * 这只是挑站位的先后：这样的站位一个都站不了就照常挑最好的站位倒，试过什么如实记下，不为它不倒、不多问。
 * 倒水不圈：水冲到身上不伤人。
 */
final class PouringWork extends ConstructionWork {

    private static final String EMPTY_BUCKET = "minecraft:bucket";
    /** 倒岩浆时站位最低比源格低几层：再低的站位不挑，岩浆往下落到那么深也就不用算。类别：玩家常识。 */
    private static final int LOWEST_STAND_BELOW_SOURCE = 2;

    private enum Step { HOLD, APPROACH, CLICK }

    private final Permissions permissions;
    private final Deque<BlockPos> strays;
    private final Deque<PlannedCell> pours;
    private PlannedCell cell;
    private BlockPos stray;
    private Step step;
    private BlockState before;
    private ConstructionApi.Clicks.Click click;
    /** 正带着"岩浆流到的格不站"去靠近；站不了就照常靠近，只换一次。 */
    private boolean avoidingLava;

    PouringWork(ConstructionServices services, ConstructionSite site, TaskRecords records, Permissions permissions,
                List<BlockPos> strays, List<PlannedCell> pours) {
        super(services, site, records);
        this.permissions = permissions;
        this.strays = new ArrayDeque<>(strays);
        this.pours = new ArrayDeque<>(pours);
    }

    @Override protected ActionStatus advance(TickContext context) {
        if (stray != null || cell != null) {
            return switch (step) {
                case HOLD -> approach();
                case APPROACH -> clickNow();
                case CLICK -> settle();
            };
        }
        return next();
    }

    // 先收不该在的源液体，再倒；要倒的格已经是源液体（原版自补了）就跳过。
    private ActionStatus next() {
        while (!strays.isEmpty()) {
            stray = strays.poll();
            if (!services.site().loaded(stray) || !services.site().state(stray).getFluidState().isSource()) continue;
            // 缺桶、缺岩浆桶水桶都算缺东西。
            if (!services.site().creative() && services.site().carried(EMPTY_BUCKET) <= 0) {
                site.problem(Problem.Kind.NEED_ITEM, "没有空桶收不走源液体", stray);
                continue;
            }
            return hold(EMPTY_BUCKET);
        }
        stray = null;
        while (!pours.isEmpty()) {
            cell = pours.poll();
            if (!site.needsWork(cell.pos()) || !services.site().loaded(cell.pos())) continue;
            if (services.site().state(cell.pos()).getFluidState().isSource()) {
                site.poured(cell);
                continue;
            }
            String bucket = BuiltInRegistries.ITEM.getKey(cell.item()).toString();
            if (!services.site().creative() && services.site().carried(bucket) <= 0) {
                site.problem(Problem.Kind.NEED_ITEM, "缺 " + bucket, cell.pos());
                continue;
            }
            return hold(bucket);
        }
        cell = null;
        return ActionStatus.done();
    }

    private ActionStatus hold(String itemId) {
        return switch (services.hand().hold(itemId)) {
            case ConstructionApi.HoldPlan.Ready ready -> approach();
            case ConstructionApi.HoldPlan.Move move -> {
                step = Step.HOLD;
                begin(move.action(), "把 " + itemId + " 换到手上");
                yield ActionStatus.progressed();
            }
            case ConstructionApi.HoldPlan.NotCarried notCarried -> {
                site.problem(Problem.Kind.NEED_ITEM, "缺 " + itemId, target());
                stray = null;
                cell = null;
                yield next();
            }
            case ConstructionApi.HoldPlan.Cannot cannot -> {
                records.attempt("把 " + itemId + " 换到手上", cannot.problem().message());
                stray = null;
                cell = null;
                yield next();
            }
        };
    }

    private ActionStatus approach() {
        step = Step.APPROACH;
        // 桶按服务端真实射线作用：到达站位后仍要守住原触及距离与视线。
        ApproachTarget at = ApproachTarget.ofBlock(target()).requiringSightOnArrival();
        // 要倒的是岩浆：先挑它流不到的站位，站错了岩浆一流开就淹到脚下。收走源液体和倒水照常靠近。
        avoidingLava = cell != null && stray == null && cell.state().getFluidState().is(Fluids.LAVA);
        begin(avoidingLava ? services.close().toward(at, permissions, outsideLavaFlow(cell.pos()))
                : services.close().toward(at, permissions), "走到 " + target().toShortString() + " 跟前");
        return ActionStatus.progressed();
    }

    // 岩浆流得到的格：这一回先不挑脚格或头格在里面的站位，比源格低两层以上的也不挑。圈不清（旁边有没加载的格、
    // 流路太大）时先挑源格那一层之上的，岩浆不往上流，站在高处怎么流都碰不到人。
    private ProtectedCells outsideLavaFlow(BlockPos source) {
        int lowest = source.getY() - LOWEST_STAND_BELOW_SOURCE;
        Optional<Set<BlockPos>> flow = LavaFlow.reach(services.site()::loaded, services.site()::state, source,
                services.site().lavaSpreadsFar(), lowest);
        if (flow.isEmpty()) return feet -> feet.getY() <= source.getY();
        Set<BlockPos> cells = flow.get();
        return feet -> feet.getY() < lowest || cells.contains(feet) || cells.contains(feet.above());
    }

    private ActionStatus clickNow() {
        BlockPos pos = target();
        // 拿桶回来时核对源格，不能把后来出现的设施当成原来的空位。
        if (stray == null && site.changed(cell)) return ActionStatus.failed(SiteSurvey.changedAt(pos));
        before = services.site().state(pos);
        InteractionConfirmation confirmation = InteractionConfirmation.blockChanged(pos, before);
        click = stray != null ? services.clicks().scoop(pos, confirmation) : services.clicks().pour(cell, confirmation);
        step = Step.CLICK;
        begin(click.action(), (stray != null ? "收走 " : "倒进 ") + pos.toShortString());
        return ActionStatus.progressed();
    }

    private ActionStatus settle() {
        InteractionResult result = click.result() == null ? null : click.result().get();
        BlockPos pos = target();
        String what = stray != null ? EMPTY_BUCKET : BuiltInRegistries.ITEM.getKey(cell.item()).toString();
        if (result != null && result.outcome() == InteractionOutcome.APPLIED) {
            BlockState now = services.site().state(pos);
            records.change(new Change(Change.Kind.BLOCK_CHANGED, BuiltInRegistries.BLOCK.getKey(now.getBlock()).toString(), 1,
                    (stray != null ? "收走了 " : "倒进了 ") + pos.toShortString() + "，现在是 " + now.getBlock().getName().getString()));
            records.change(new Change(Change.Kind.ITEM_CONSUMED, what, 1, null));
            if (cell != null) site.poured(cell);
        } else if (result == null || result.outcome() == InteractionOutcome.NOT_APPLIED) {
            records.attempt((stray != null ? "收走 " : "倒进 ") + pos.toShortString(), result == null ? "没有结论" : "没生效：" + result.scene());
            // 倒下去没生效、结果说不清都算卡住：再倒一次多半还是一样，不是到不了也不是不支持。
            if (cell != null) site.problem(Problem.Kind.STUCK, "倒不进去", pos);
        } else {
            records.unconfirmed(new Change(Change.Kind.ITEM_CONSUMED, what, 1, pos.toShortString() + "：" + result.scene()));
            if (cell != null) site.problem(Problem.Kind.STUCK, "倒桶结果没能确认", pos);
        }
        stray = null;
        cell = null;
        return next();
    }

    private BlockPos target() {
        return stray != null ? stray : cell.pos();
    }

    @Override protected ActionStatus failed(TickContext context, ActionStatus.Failed failure) {
        // 岩浆流不到的站位一个都站不了（四周全在流路里、走不过去）：照常挑最好的站位倒，倒下去流到哪看现场，
        // 不为预计会流到脚下就不倒。
        if (step == Step.APPROACH && avoidingLava) {
            avoidingLava = false;
            records.attempt("站到岩浆流不到的地方倒 " + target().toShortString(),
                    failure.problem().message() + "；照常挑站位倒");
            begin(services.close().toward(ApproachTarget.ofBlock(target()).requiringSightOnArrival(), permissions),
                    "走到 " + target().toShortString() + " 跟前");
            return ActionStatus.progressed();
        }
        records.attempt(describe(), failure.problem().message());
        // 结果里只转述结论：走不到能倒的位置算到不了，同样的格合成一句；换手、倒的那一下没成照它自己的种类和结论句记。
        if (cell != null && step == Step.APPROACH) {
            site.problem(Problem.Kind.UNREACHABLE, "走不到能倒桶的位置", cell.pos());
        } else if (cell != null) {
            site.problem(failure.problem().kind(), failure.problem().headline(), cell.pos());
        }
        stray = null;
        cell = null;
        return next();
    }
}
