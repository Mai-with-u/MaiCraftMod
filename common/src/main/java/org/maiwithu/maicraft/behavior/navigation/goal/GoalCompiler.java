// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.navigation.goal;

import org.maiwithu.maicraft.behavior.navigation.calc.ApproachAvoiding;
import org.maiwithu.maicraft.behavior.navigation.calc.AwayFromThreats;
import org.maiwithu.maicraft.behavior.navigation.calc.NavGoal;
import org.maiwithu.maicraft.behavior.navigation.calc.NavGoalFingerprint;
import org.maiwithu.maicraft.behavior.navigation.calc.ThreatField;
import org.maiwithu.maicraft.behavior.navigation.util.BlockPassability;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import it.unimi.dsi.fastutil.longs.LongSets;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 把“站到这一格”“走到方块旁边”“靠近这一片”等意图转换成导航要求，并附上途中不能破坏的目标格。
 * 目标位置和被保护的位置不是总相同：靠近箱子时保护箱子本身，站到空地则没有要保护的箱子。
 */
public final class GoalCompiler {

    private GoalCompiler() {}

    /**
     * 编译后的导航约定。只由本类的各意图工厂构造：要不要保护哪些格子是寻路的内部安排，
     * 调用方只表达"走到哪"，不碰格子键集合。
     */
    public static final class Compiled {
        private final NavGoal goal;
        private final LongSet sacred;

        private Compiled(NavGoal goal, LongSet sacred) {
            this.goal = goal;
            this.sacred = sacred;
        }

        /** 搜索目标，表示在移动图节点域中的到达条件。 */
        public NavGoal goal() { return goal; }

        /** 路线不得破坏或掩埋的格子键（{@link BlockPos#asLong()}）；属于 {@code CalculationContext} 的检查范围，无方块目标时为空。 */
        public LongSet sacred() { return sacred; }

        /**
         * 用于比较实时目标的冻结值键。复制基础类型构成的 sacred 集合，避免调用方在寻路器背后修改先前 tick 的基线。
         */
        public CompiledFingerprint semanticFingerprint() {
            return new CompiledFingerprint(goal.semanticFingerprint(), sacred);
        }
    }

    /**
     * 走向一个已经拼好的目标，途中不保护任何格：目标可能是单个柱列、组合目标或脱身圈，
     * 调用方只知道"要走到这"，没有途中要保住不被挖掉的方块。
     */
    public static Compiled of(NavGoal goal) {
        return new Compiled(goal, LongSets.emptySet());
    }

    public record CompiledFingerprint(
            NavGoalFingerprint goal,
            Set<Long> sacred) {
        public CompiledFingerprint {
            sacred = Set.copyOf(sacred);
        }
    }

    /**
     * 一个挖矿站位：包含矿石（作为 sacred 保护目标）、脚位范围所依附的站位基准（通常是矿石本身；竖向矿脉的顶块可能以其下方一格为基准，见 {@code MineCompanionTask.coalesce}），
     * 以及最终脚位允许低于基准多少格（{@link NavGoal#mineColumn}）。
     */

    /**
     * 用于在方块上操作、打开或工作（工作台、箱子、熔炉、门）：终点必须能触及方块（{@link NavGoal#getToBlock} 以目标高度为基准，不接受高处格），
     * 目标方块自身受 sacred 保护，且只有角色落地并处于交互距离内才算到达。
     */
    public static Compiled interact(BlockPos target) {
        BlockPos t = target.immutable();
        return new Compiled(NavGoal.getToBlock(t), single(t));
    }

    /** 要求占据指定方块格；没有 sacred 保护格。 */
    public static Compiled standOn(BlockPos cell) {
        BlockPos c = cell.immutable();
        return new Compiled(NavGoal.exact(c), LongSets.emptySet());
    }

    /** 多个脚位都能操作同一方块时，一次搜索选择可达路径，并保护将要点击的方块不被通行拆掉。 */
    public static Compiled interactionStances(BlockPos target, List<BlockPos> stances) {
        if (stances.isEmpty()) return interact(target);
        return new Compiled(NavGoal.composite(stances.stream().map(NavGoal::exact).toList()), single(target));
    }

    /**
     * 几个站位里走到哪一个都行，一次搜索挑走得到的：干的要站进那一格并落地，水里的走到够得着它就算。
     * 靠近在"从这里到不了"之后把剩下的站位合起来再算一次时用；和逐个上路时一样不保护任何格。
     */
    public static Compiled anyStance(List<BlockPos> dry, List<BlockPos> wet) {
        List<NavGoal> members = new ArrayList<>(dry.size() + wet.size());
        for (BlockPos feet : dry) members.add(NavGoal.exact(feet.immutable()));
        for (BlockPos feet : wet) members.add(NavGoal.getToBlock(feet.immutable()));
        return new Compiled(NavGoal.composite(members), LongSets.emptySet());
    }

    /** 要求正交相邻站在 {@code target} 旁作为放置站位；目标格受 sacred 保护，路线不能在任务即将填入方块的位置搭设脚手架。 */
    public static Compiled standAdjacent(BlockPos target) {
        BlockPos t = target.immutable();
        return new Compiled(NavGoal.adjacent(t), single(t));
    }

    /**
     * 用于通常会移动的地面目标：在目标高度上下各一格内按水平方向半径接近（{@link NavGoal#nearGround}，有意不用三维球形范围）；没有 sacred 保护格。
     */
    public static Compiled near(BlockPos center, double radius) {
        BlockPos c = center.immutable();
        return new Compiled(NavGoal.nearGround(c, radius), LongSets.emptySet());
    }

    /**
     * 用于走近拾取地面掉落物：原版拾取盒往下只探 0.625 格，站在比掉落物高一格的台阶唇沿吸不到，
     * 因此要求终点脚底进入实际可拾取高度（不高于掉落物所在格，可同高或低一格）；没有保护格。
     */
    public static Compiled pickup(BlockPos center, double radius) {
        BlockPos c = center.immutable();
        return new Compiled(NavGoal.nearPickup(c, radius), LongSets.emptySet());
    }

    /** 替代 {@code resolveBlockGoal}：目标为空地时将其作为站位；目标已被占据时则走到方块旁，不消耗该方块。 */
    public static Compiled block(Level level, BlockPos cell) {
        return block(BlockPassability.canWalkThrough(level, cell), cell);
    }

    /** {@link #block(Level, BlockPos)} 的纯逻辑核心，可在无游戏环境下测试。 */
    public static Compiled block(boolean cellWalkable, BlockPos cell) {
        return cellWalkable ? standOn(cell) : interact(cell);
    }

    /**
     * 用一次搜索处理完整挖矿目标：组合每个矿物的站位，并为附近每个掉落物添加一个可行走目标，使同一路线也能收集它们。
     *
     * <p>目标格有意不加入 sacred 集合，允许路线经过时顺手挖掉目标。站位可能位于目标自身柱列中（例如树干下方的脚位本身也是原木格），
     * 禁止路线破坏目标会让尚未砍伐的树干站位全部无法满足。途中挖掉目标不会丢失结果：方块会从实时目标索引移除，角色沿路线经过时再按原生方式拾取掉落物。
     */
    public static Compiled mineField(List<BlockPos> ores, List<BlockPos> drops) {
        List<NavGoal> members = new ArrayList<>(ores.size() + drops.size());
        for (BlockPos ore : ores) {
            members.add(NavGoal.mineStance(ore));
        }
        for (BlockPos drop : drops) {
            members.add(NavGoal.exact(drop));     // 目标是物品实体位置，而不是方块。
        }
        return new Compiled(NavGoal.composite(members), LongSets.emptySet());
    }

    /**
     * 走到这些同类方块中的任意一个旁边（“前往最近的某类方块”）：组合每个候选的 {@link NavGoal#getToBlock} 目标，
     * 并将每个候选都设为 sacred，路线不能破坏或掩埋正在前往的方块；最终选择成本最低的一项。
     */
    public static Compiled anyOf(List<BlockPos> candidates) {
        List<NavGoal> members = new ArrayList<>(candidates.size());
        LongSet sacred = new LongOpenHashSet(candidates.size());
        for (BlockPos c : candidates) {
            BlockPos t = c.immutable();
            members.add(NavGoal.getToBlock(t));
            sacred.add(t.asLong());
        }
        return new Compiled(NavGoal.composite(members), sacred);
    }

    /**
     * 离开这些威胁：走到每一只的脱身圈外就到（战斗里退开等引信熄、冷却中退到够不着的地方、撤离躲开追兵）；
     * 路上同样尽量不进别的怪的危险半径。没有保护格。
     */
    public static Compiled awayFrom(List<ThreatField.Threat> threats) {
        return new Compiled(new AwayFromThreats(new ThreatField(ThreatField.DEFAULT_PENALTY, threats)),
                LongSets.emptySet());
    }

    /**
     * 走到原目标要求的地方，路上绕开这些威胁、终点也要在每一只的脱身圈外；保护格沿用原目标的。
     * 没有威胁时就是原目标，不白包一层。
     */
    public static Compiled approachAvoiding(Compiled approach, List<ThreatField.Threat> threats) {
        if (threats.isEmpty()) return approach;
        return new Compiled(new ApproachAvoiding(approach.goal(),
                new ThreatField(ThreatField.DEFAULT_PENALTY, threats)), approach.sacred());
    }

    /** 离一个点的三维距离落在 [inner, outer] 之间（近战接敌按真实够到距离，台阶上的也算）；没有保护格。 */
    public static Compiled band(Vec3 focus, double inner, double outer) {
        return new Compiled(NavGoal.distanceBand(focus, inner, outer), LongSets.emptySet());
    }

    private static LongSet single(BlockPos pos) {
        LongSet set = new LongOpenHashSet(1);
        set.add(pos.asLong());
        return set;
    }
}
