// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.construction;

import java.util.Optional;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.state.BlockState;
import org.maiwithu.maicraft.behavior.construction.spi.PlacementRules;
import org.maiwithu.maicraft.behavior.interaction.InteractionOutcome;
import org.maiwithu.maicraft.behavior.interaction.InteractionResult;
import org.maiwithu.maicraft.game.interaction.InteractionConfirmation;
import org.maiwithu.maicraft.kernel.result.Change;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TaskRecords;

/**
 * 扳手转向：放下来的方块朝向不对、能拿扳手转到要的样子时，照放收下再用扳手转到要的样子。
 * 按此刻的样子重算要点哪几面，拿扳手点第一面，点完再看还要不要转；转到了、转不到、没扳手、
 * 点满四下都照现在的样子收下，还不对的由整机比对交代。
 */
final class WrenchTurning {

    /** 转向的两步：先把扳手换到手上，再用扳手点一面。 */
    private enum Step { HOLD_TOOL, CLICK_FACE }

    private final ConstructionServices services;
    private final TaskRecords records;
    /** 砌筑主线：转向的小动作挂在它名下推进，照现在的样子收下也回到它。 */
    private final PlacingWork placing;
    /** 正在转的这次放格尝试；不在转向时为 null。 */
    private PlacementAttempt attempt;
    private Step step;
    /** 正在等游戏确认的那一下扳手点击。 */
    private ConstructionApi.Clicks.Click click;

    WrenchTurning(ConstructionServices services, TaskRecords records, PlacingWork placing) {
        this.services = services;
        this.records = records;
        this.placing = placing;
    }

    /** 转向进行中吗：砌筑被外来失败打断时靠它决定照现在的样子收下，不再换面重试。 */
    boolean inProgress() {
        return attempt != null;
    }

    /** 砌筑每刻的推进先问转向：换工具到了、点击有结论了就接着转；不在转向时交回 null 让主线走。 */
    ActionStatus advance() {
        if (attempt == null) return null;
        return switch (step) {
            case HOLD_TOOL -> keepTurning();
            case CLICK_FACE -> settle();
        };
    }

    /** 这一格放好了但朝向不对，开始用扳手转到位。 */
    ActionStatus start(PlacementAttempt attempt) {
        this.attempt = attempt;
        return keepTurning();
    }

    /** 这样放出来能不能拿扳手转到要的样子：规则说转得到、身上有那件工具才算。 */
    boolean turnable(BlockState placed, PlannedCell cell) {
        return services.placements().turnsTo(placed, state -> PlacementPrediction.complete(cell, state))
                .filter(turns -> services.site().creative() || services.site().carried(toolId(turns)) > 0)
                .isPresent();
    }

    // 开始或接着转：已经是要的样子就直接收下；转不到（规则不认或点满四下）记一句照现在的样子收下。
    private ActionStatus keepTurning() {
        PlannedCell cell = attempt.cell;
        BlockState live = services.site().state(cell.pos());
        if (PlacementPrediction.complete(cell, live)) return placing.finish();
        Optional<PlacementRules.Turns> turns = attempt.turnsLeft <= 0 ? Optional.empty()
                : services.placements().turnsTo(live, state -> PlacementPrediction.complete(cell, state));
        if (turns.isEmpty() || turns.get().faces().isEmpty()) {
            records.attempt("用扳手把 " + cell.pos().toShortString() + " 转到要的样子", "转不到，现在是 " + live);
            return placing.finish();
        }
        String tool = toolId(turns.get());
        return switch (services.hand().hold(tool)) {
            case ConstructionApi.HoldPlan.Ready ready -> clickFace(turns.get().faces().getFirst(), live);
            case ConstructionApi.HoldPlan.Move move -> {
                step = Step.HOLD_TOOL;
                placing.begin(move.action(), "把 " + tool + " 换到手上");
                yield ActionStatus.progressed();
            }
            case ConstructionApi.HoldPlan.NotCarried notCarried -> {
                records.attempt("用扳手把 " + cell.pos().toShortString() + " 转到要的样子", "身上没有 " + tool);
                yield placing.finish();
            }
            case ConstructionApi.HoldPlan.Cannot cannot -> {
                records.attempt("把 " + tool + " 换到手上", cannot.problem().message());
                yield placing.finish();
            }
        };
    }

    // 点一面：不潜行（潜行右键是拆下来），那一格变了样才算转了一下。
    private ActionStatus clickFace(Direction face, BlockState before) {
        attempt.turnsLeft--;
        BlockPos pos = attempt.cell.pos();
        click = services.clicks().turn(pos, face, InteractionConfirmation.blockChanged(pos, before));
        step = Step.CLICK_FACE;
        placing.begin(click.action(), "用扳手点 " + pos.toShortString() + " 的 " + face.getName() + " 面");
        return ActionStatus.progressed();
    }

    // 转了一下：记一笔接着看还要不要转；没转动、说不清就照现在的样子收下。
    private ActionStatus settle() {
        InteractionResult result = click.result() == null ? null : click.result().get();
        BlockPos pos = attempt.cell.pos();
        if (result != null && result.outcome() == InteractionOutcome.APPLIED) {
            BlockState now = services.site().state(pos);
            records.change(new Change(Change.Kind.BLOCK_CHANGED, BuiltInRegistries.BLOCK.getKey(now.getBlock()).toString(), 1,
                    "用扳手把 " + pos.toShortString() + " 转成 " + now));
            return keepTurning();
        }
        records.attempt("用扳手转 " + pos.toShortString(), result == null ? "没有结论" : "没转动：" + result.scene());
        return placing.finish();
    }

    private static String toolId(PlacementRules.Turns turns) {
        return BuiltInRegistries.ITEM.getKey(turns.tool()).toString();
    }
}
