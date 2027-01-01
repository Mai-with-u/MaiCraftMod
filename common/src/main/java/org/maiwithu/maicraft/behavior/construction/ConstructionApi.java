// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.construction;

import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.function.Supplier;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.maiwithu.maicraft.behavior.construction.spi.PlacementRules;
import org.maiwithu.maicraft.behavior.interaction.InteractionResult;
import org.maiwithu.maicraft.behavior.permission.PermissionCheck;
import org.maiwithu.maicraft.game.interaction.InteractionConfirmation;
import org.maiwithu.maicraft.behavior.permission.StructureProtection;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;

/**
 * 施工引擎的执行接口：任务只经这些窄接口读工地、拿动作、记账，游戏对象全留在生产实现里，
 * 任务因此能用替身离线测试。
 */
public final class ConstructionApi {

    private ConstructionApi() {}

    /** 工地读数：这一刻的世界与角色，不猜没加载的格。 */
    public interface ReadsSite extends ReadsBlocks {
        /** 角色所在维度的 ID。 */
        String dimension();

        /** 现场勘查只向角色展示视线能到达的格，替身给出的格默认都能看见。 */
        default boolean visible(BlockPos pos) { return loaded(pos); }

        /** 确有天然来源的方块可以随地形一起清理。 */
        default boolean natural(BlockPos pos) { return false; }

        /** 档案的格即便被遮住，也能按记忆指出属于哪一栋或哪台。 */
        default StructureProtection structure(BlockPos pos) { return StructureProtection.NONE; }

        /** 地表图取露天的那一格，楼层图只看指定高度。 */
        default int surface(BlockPos pos) { return pos.getY() - 1; }

        /** 角色脚下那一格。 */
        BlockPos feet();

        /** 角色此刻视线朝向向量；读不到或替身未提供时为 {@link Vec3#ZERO}，挑格退回纯按距离。 */
        default Vec3 lookDirection() {
            return Vec3.ZERO;
        }

        /** 身上这种物品有几件。 */
        int carried(String itemId);

        /** 创造模式不扣耗材。 */
        boolean creative();

        /** 这一格怎么都挖不动（基岩、世界边界之外）。 */
        boolean unbreakable(BlockPos pos);

        /** 身上最不值钱的整块建材，拿来垫临时方块；没有为空。 */
        Optional<String> temporaryMaterial();

        /**
         * 这个工地许不许垫临时方块。在组装好的物理结构上不垫：垫上去就成了船的一部分，改船的重量和样子，
         * 够不着的格照实记够不着。地上的工地照常垫。
         */
        default boolean temporaryBlocksAllowed() {
            return true;
        }

        /** 角色所在的维度里岩浆流得远（下界这类超热维度）：倒岩浆前圈流路时按它取流距。 */
        default boolean lavaSpreadsFar() {
            return false;
        }

        /**
         * 站在这一格里、让原版不肯往这里放方块的生物（女仆、狐狸、船这类，不算角色自己）：有就给它的称呼
         * （名字和实体类型 ID），没有或读不到为空。放不上时拿它分清是生物挡着还是别的原因。
         */
        default Optional<String> creatureIn(BlockPos pos) {
            return Optional.empty();
        }

        /**
         * 挡在角色眼睛和 clicked 那一格 face 面之间的生物：有就给它的称呼（名字和实体类型 ID），没有或读不到为空。
         * 点下去点到了生物而不是那一面时，拿它分清是生物挡着还是站位不好。
         */
        default Optional<String> creatureBetween(BlockPos clicked, Direction face) {
            return Optional.empty();
        }
    }

    /** 许可：角色自己挑的一格能不能挖、能不能放，全仓只有许可检查点回答。 */
    public interface Guards {
        Optional<Problem> allows(PermissionCheck.WorldAction action, BlockPos pos, String blockType);

        /**
         * 这一格是别人放在角色家里的：回报里补的半句"是 玩家甲 放的，在你家（你睡的床旁）"；不是给空串。
         * 清障拆掉它时写进变化的说明，主播看得出动的是谁的东西。
         */
        default String othersAtHomeNote(BlockPos pos) {
            return "";
        }
    }

    /** 放置预测：从现在站的位置点 clicked 的 face 放这一格，原版会放成什么；算不出为空。 */
    public interface PlansPlacement {
        Optional<PlacementPrediction.Placement> predict(PlannedCell cell, BlockPos clicked, Direction face);

        /**
         * 对着 placeAt 放这一格（联动规则说的那一格，动力辊对着下面那一格放）：原版以为在放 placeAt，
         * 预测出来的是落到目标格的样子。不关心对着哪一格放的替身照目标格算。
         */
        default Optional<PlacementPrediction.Placement> predict(PlannedCell cell, BlockPos placeAt, BlockPos clicked, Direction face) {
            return predict(cell, clicked, face);
        }

        /** 被点的方块自己有右键行为时要潜行再点。 */
        boolean requiresSneak(BlockPos clicked);

        /** 放下来的样子用工具转到要的样子要点哪几面；转不到为空。 */
        default Optional<PlacementRules.Turns> turnsTo(BlockState placed, Predicate<BlockState> wanted) {
            return Optional.empty();
        }
    }

    /** 出手：放、倒、舀、点一下；每个动作带它结束后的结论读口。 */
    public interface Clicks {
        /** 点 placement 里的那一面放这一格。 */
        Click place(PlannedCell cell, PlacementPrediction.Placement placement, boolean sneak, PlacementConfirmation confirmation);

        /** 朝这一格倒桶。 */
        Click pour(PlannedCell cell, InteractionConfirmation confirmation);

        /** 用空桶舀这一格的源液体。 */
        Click scoop(BlockPos source, InteractionConfirmation confirmation);

        /** 右键一下这一格（开关门）。 */
        Click use(BlockPos block, InteractionConfirmation confirmation);

        /** 右键这一格朝 face 的那一面（拿扳手转机器，不潜行：潜行是拆）。 */
        default Click turn(BlockPos block, Direction face, InteractionConfirmation confirmation) {
            return use(block, confirmation);
        }

        /** 一次出手：逐刻推进的动作，以及它结束后的结论（没出手就失败时为 null）。 */
        record Click(Action action, Supplier<InteractionResult> result) {}
    }

    /** 备手：要放的东西换到主手。 */
    public interface HoldsItem {
        HoldPlan hold(String itemId);
    }

    /** 备手的打算。 */
    public sealed interface HoldPlan {
        /** 已经在手上。 */
        record Ready() implements HoldPlan {}

        /** 在身上，按这个动作分刻换到主手。 */
        record Move(Action action) implements HoldPlan {}

        /** 身上没有。 */
        record NotCarried() implements HoldPlan {}

        /** 换不过来，带原因。 */
        record Cannot(Problem problem) implements HoldPlan {}
    }

    /** 记账：工地与临时方块记进世界记忆，重启后从那里读回。 */
    public interface Ledger {
        /** 开工：把蓝图包围盒记成"这里在盖东西"。 */
        void siteStarted(Blueprint blueprint);

        /** 放下并确认了一块临时方块。 */
        void temporaryPlaced(BlockPos pos, String blockType, String purpose);

        /** 收回了一块。 */
        void temporaryRemoved(BlockPos pos);

        /** 垫块位置被换成别的东西时，不把后来放的东西当成自己的垫块。 */
        default boolean temporary(BlockPos pos, String blockType) { return temporaries().contains(pos); }

        /** 还没收回的临时方块。 */
        List<BlockPos> temporaries();
    }

    /** 走到没加载的那一片，让它加载出来；给不出走法为空。 */
    public interface Travels {
        Optional<Action> toward(WorldPosition where, Permissions permissions);
    }
}
