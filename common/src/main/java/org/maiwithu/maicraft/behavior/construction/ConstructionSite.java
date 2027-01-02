// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.construction;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.ReasonCounts;

/**
 * 工地的账：蓝图里每一格现在是什么结局、哪些格不碰（受保护、做不了、交给机器）、没做成的按原因分组、
 * 用掉了什么材料。施工任务每做一步在这里记一笔，结束时按它出结果；不动世界。
 */
final class ConstructionSite {

    private final Blueprint blueprint;
    private SiteSurvey survey;
    /** 施工已经动过第一块方块（放好、清掉、倒过）：此后现场的变化都是施工推进自己造成的，快照复核退场。 */
    private boolean touched;

    /** 保留开工前核过的对象，施工途中只复核这次动作要动的格。 */
    SiteSurvey.Report survey(SurveyRequest request, ConstructionServices services) {
        if (survey == null) survey = new SiteSurvey(blueprint, request, services);
        return survey.inspect();
    }

    /**
     * 两遍施工共用整台机器的勘查，后装的格也要在第一铲之前列出；前一遍已经动过工时把这事实接过来，
     * 第二遍开工前不再重跑快照复核——复核保护的「勘查到开工」这一段已经在前一遍用掉了。
     */
    void shareSurvey(SiteSurvey whole, boolean workAlreadyStarted) {
        survey = whole;
        touched = workAlreadyStarted;
    }

    /** 施工动过方块了吗：前后两遍分开施工时，后一遍开工前拿它承接「已动工」。 */
    boolean touchedWorld() {
        return touched;
    }

    /** 走近收场后登记走路引擎垫下的格：它们与刚放好的格同样豁免"现场被换"的复核。 */
    void noteApproachPlaced(BlockPos pos) {
        approachPlaced.add(pos.immutable());
    }

    boolean changed(PlannedCell cell) {
        // 复核保护的是「勘查到开工」之间现场被外人动；施工动过第一块方块后，现场每一下变化
        // 都是施工推进自己造成的（清一片、放一片都会改邻格的通行判断，快照必然对不上），
        // 不再跑快照复核——此后外部碰撞由许可、保护与如实失败兜底。
        if (touched) return false;
        // 还没动工，快照对比里「走近垫下的格」不算被人动过；没动过的蓝图格被外人换上贵重物仍照拦。
        return survey != null && survey.changed(cell, approachPlaced);
    }
    private final CellPlacements placements;
    private final Map<BlockPos, CellEnding> endings = new LinkedHashMap<>();
    private final Map<String, List<BlockPos>> problems = new LinkedHashMap<>();
    /** 每句原因算哪种问题：收场时按格数最多的原因定整次施工的问题种类。 */
    private final Map<String, Problem.Kind> problemKinds = new LinkedHashMap<>();
    private final Map<String, Integer> materialsUsed = new LinkedHashMap<>();
    /** 施工中自己补进来的材料：备料一趟下来每样实际多出几件；其余材料来自开工时的背包。 */
    private final Map<String, Integer> materialsSupplemented = new LinkedHashMap<>();
    /** 这次不再碰的格：受保护、做不了、够不着、交给机器。 */
    private final Set<BlockPos> excluded = new HashSet<>();
    /** 受保护格被拒时许可检查给的建议（怎样能继续，按拒绝的路数生成），按格记：格后来对上了连建议一起撤。 */
    private final Map<BlockPos, String> protectedSuggestions = new LinkedHashMap<>();
    /** 走近途中带人走位的走路引擎垫下的方块：施工自己人造成的现场变化，复核不算"被外人动过"。 */
    private final Set<BlockPos> approachPlaced = new HashSet<>();

    ConstructionSite(Blueprint blueprint) {
        this(blueprint, CellPlacements.none());
    }

    /** 带联动放置规则的工地：每格的物品已按规则换过，排顺序与等别的格都问它。 */
    ConstructionSite(Blueprint blueprint, CellPlacements placements) {
        this.blueprint = blueprint;
        this.placements = placements;
        for (PlannedCell cell : blueprint.cells()) endings.put(cell.pos(), CellEnding.UNKNOWN);
    }

    Blueprint blueprint() {
        return blueprint;
    }

    CellPlacements placements() {
        return placements;
    }

    /**
     * 对图核一遍，更新每格的结局；这次放过、清过、倒过的仍记原来的结局。返回没加载的格。
     * 先认"这一格已经对上了"再看别的：早先记成受保护、够不着、没能确认的格，现场已经是要的样子
     * （上一下其实放成了、别人先放好了），就按对上收下，那一格记过的问题一并撤掉。
     */
    List<BlockPos> check(ReadsBlocks world) {
        BlueprintCheck.Result result = BlueprintCheck.compare(blueprint, world, Set.of());
        List<BlockPos> unloaded = new ArrayList<>();
        for (PlannedCell cell : blueprint.cells()) {
            CellState state = result.states().get(cell.pos());
            if (state == CellState.UNKNOWN) unloaded.add(cell.pos());
            if (state == CellState.MATCHES) {
                settleMatching(cell.pos());
                continue;
            }
            if (excluded.contains(cell.pos())) continue;
            CellEnding prior = endings.get(cell.pos());
            endings.put(cell.pos(), switch (state) {
                case WRONG_BLOCK -> CellEnding.WRONG_BLOCK;
                case WRONG_STATE -> CellEnding.WRONG_STATE;
                case MISSING -> CellEnding.MISSING;
                case UNKNOWN -> CellEnding.UNKNOWN;
                case CHECKED_BY_MACHINE -> {
                    excluded.add(cell.pos());
                    yield CellEnding.CHECKED_BY_MACHINE;
                }
                case MATCHES, EXTRA -> prior;
            });
        }
        return unloaded;
    }

    /**
     * 动手前再看一眼现场：这一格已经是要的样子就按对上收下，不再问保护、不再去点或去挖。
     * 结局只按开工时核对的记着，中途放成了的（确认说不清、被打断回来）不重核就会被当成还缺。
     */
    boolean alreadyMatches(PlannedCell cell, ReadsBlocks world) {
        if (!world.loaded(cell.pos()) || !PlacementPrediction.complete(cell, world.state(cell.pos()))) return false;
        settleMatching(cell.pos());
        return true;
    }

    // 现场对上了：这次放过、清过、倒过的仍记原来的结局，其余记对上；不再算不碰的格，记过的问题撤掉。
    private void settleMatching(BlockPos pos) {
        CellEnding prior = endings.get(pos);
        endings.put(pos, prior == CellEnding.PLACED || prior == CellEnding.CLEARED || prior == CellEnding.POURED ? prior : CellEnding.MATCHES);
        excluded.remove(pos);
        protectedSuggestions.remove(pos);
        problems.values().forEach(cells -> cells.remove(pos));
        problems.values().removeIf(List::isEmpty);
        problemKinds.keySet().retainAll(problems.keySet());
    }

    /** 这一格这次不碰了：受保护或做不了，记原因和它算哪种问题。 */
    void exclude(BlockPos pos, CellEnding ending, Problem.Kind kind, String reason) {
        excluded.add(pos);
        endings.put(pos, ending);
        problem(kind, reason, pos);
    }

    /**
     * 这一格受保护没动：拒绝问题照记，许可检查按拒绝的路数给的建议（撤掉圈地、摘掉地标、提许可档位）
     * 也留住——收场汇总照它转述怎样能继续，不再自己编一条跟拒绝原因对不上的指引。
     */
    void excludeProtected(BlockPos pos, Problem refusal) {
        exclude(pos, CellEnding.PROTECTED, refusal.kind(), refusal.message());
        if (refusal.suggestion() != null) protectedSuggestions.put(pos, refusal.suggestion());
    }

    /** 受保护格被拒的建议，同样的只说一次、按记下的先后：多种拒绝都在时逐句都转述。 */
    List<String> protectedSuggestions() {
        return List.copyOf(new LinkedHashSet<>(protectedSuggestions.values()));
    }

    /** 这一格这次放弃了（够不着也垫不了、走不到、挖不下来）：结局照核对的记，原因记一笔，这次不再回头。 */
    void giveUp(BlockPos pos, Problem.Kind kind, String reason) {
        excluded.add(pos);
        problem(kind, reason, pos);
    }

    boolean needsWork(BlockPos pos) {
        CellEnding ending = endings.get(pos);
        return !excluded.contains(pos)
                && (ending == CellEnding.WRONG_BLOCK || ending == CellEnding.WRONG_STATE || ending == CellEnding.MISSING);
    }

    /** 这一格要等的、蓝图里写了而且还没做好的格（带漏斗等下面的带子）。 */
    List<BlockPos> waitingFor(PlannedCell cell) {
        return placements.waitsFor(cell).stream()
                .filter(pos -> declared().contains(pos) && needsWork(pos)).toList();
    }

    CellEnding ending(BlockPos pos) {
        return endings.get(pos);
    }

    /**
     * 要先清掉的格：要求清空的格里有东西；放方块的格里是别的、不可替换的方块，或方块对了但点名的属性不对
     * （要拆了重放）。从上往下清，上面的先掉。
     */
    List<PlannedCell> pendingClear(ReadsBlocks world) {
        List<PlannedCell> out = new ArrayList<>();
        for (PlannedCell cell : blueprint.cells()) {
            if (!needsWork(cell.pos()) || !world.loaded(cell.pos())) continue;
            BlockState live = world.state(cell.pos());
            if (live.isAir() || live.getBlock() instanceof LiquidBlock) continue;
            if (cell.kind() == CellKind.AIR || !live.canBeReplaced() && !PlacementPrediction.isProgress(cell, Blocks.AIR.defaultBlockState(), live)) out.add(cell);
        }
        out.sort(Comparator.comparingInt((PlannedCell cell) -> -cell.pos().getY())
                .thenComparingInt(cell -> cell.pos().getZ()).thenComparingInt(cell -> cell.pos().getX()));
        return out;
    }

    /** 要放的格：放方块的格里还缺东西；门上半、床头跟着主格一起出来，不单独放。低层先，同层骨架先。 */
    List<PlannedCell> pendingPlace() {
        List<PlannedCell> out = new ArrayList<>();
        for (PlannedCell cell : blueprint.cells()) {
            if (cell.kind() != CellKind.BLOCK || !needsWork(cell.pos()) || BlockStateRules.isSecondaryHalf(cell.state())) continue;
            out.add(cell);
        }
        out.sort(BuildOrder.lowToHigh(placements::waits));
        return out;
    }

    /** 要倒的格。 */
    List<PlannedCell> pendingPour() {
        List<PlannedCell> out = new ArrayList<>();
        for (PlannedCell cell : blueprint.cells()) {
            if (cell.kind() == CellKind.FLUID_SOURCE && needsWork(cell.pos())) out.add(cell);
        }
        // 低层先倒；同一层按蓝图里写的先后倒（排序是稳定的）。先倒哪桶决定水和岩浆在哪碰上，是设计的一部分，
        // 照 LLM 写的来：原先按坐标排，刷石机写了先岩浆后水也是先倒水，水流过去把岩浆源冲成了黑曜石。
        out.sort(Comparator.comparingInt((PlannedCell cell) -> cell.pos().getY()));
        return out;
    }

    /** 声明范围内不该在的源液体：要清空或要放方块的格里现在是源液体，用空桶收走。 */
    List<BlockPos> straySources(ReadsBlocks world) {
        List<BlockPos> out = new ArrayList<>();
        for (PlannedCell cell : blueprint.cells()) {
            if (cell.kind() == CellKind.FLUID_SOURCE || !needsWork(cell.pos()) || !world.loaded(cell.pos())) continue;
            BlockState live = world.state(cell.pos());
            if (live.getBlock() instanceof LiquidBlock && live.getFluidState().isSource()) out.add(cell.pos());
        }
        return out;
    }

    /** 还缺什么料：按没做成的格算，减去身上有的。 */
    Map<String, Integer> missingMaterials(ConstructionApi.ReadsSite site) {
        List<PlannedCell> pending = new ArrayList<>(pendingPlace());
        pending.addAll(pendingPour());
        Map<String, Integer> missing = new LinkedHashMap<>();
        if (pending.isEmpty()) return missing;
        Blueprint.materialsOf(pending).forEach((itemId, wanted) -> {
            int lacking = wanted - site.carried(itemId);
            if (lacking > 0) missing.put(itemId, lacking);
        });
        return missing;
    }

    void placed(PlannedCell cell, int consumed) {
        endings.put(cell.pos(), CellEnding.PLACED);
        touched = true;
        for (var effect : PlacementPrediction.generatedBy(cell.pos(), cell.state())) {
            if (endings.containsKey(effect.pos()) && !excluded.contains(effect.pos())) endings.put(effect.pos(), CellEnding.PLACED);
        }
        if (consumed > 0) materialsUsed.merge(BuiltInRegistries.ITEM.getKey(cell.item()).toString(), consumed, Integer::sum);
    }

    /** 清掉了：要求清空的格就算对了；要放方块的格接着算缺。 */
    void cleared(PlannedCell cell) {
        endings.put(cell.pos(), cell.kind() == CellKind.AIR ? CellEnding.CLEARED : CellEnding.MISSING);
        touched = true;
    }

    void poured(PlannedCell cell) {
        endings.put(cell.pos(), CellEnding.POURED);
        touched = true;
        materialsUsed.merge(BuiltInRegistries.ITEM.getKey(cell.item()).toString(), 1, Integer::sum);
    }

    /** 记一格没做成的原因：原因写成不带坐标的结论句，同样的事合成一组；种类按这句原因头一次记的。 */
    void problem(Problem.Kind kind, String reason, BlockPos pos) {
        // 同一格同一个原因只记一次：验收后再修一轮会把缺料的格又过一遍，原先三台机械手报成"还缺 6 格的量"。
        List<BlockPos> cells = problems.computeIfAbsent(reason, ignored -> new ArrayList<>());
        problemKinds.putIfAbsent(reason, kind);
        if (!cells.contains(pos)) cells.add(pos.immutable());
    }

    /** 蓝图声明的总格数。 */
    int totalCells() {
        return endings.size();
    }

    /** 此刻已被排除或放弃的未完成格数（受保护、挖不动或放弃；不含尚未走去加载核对的未加载格）。 */
    int skippedWork() {
        int count = 0;
        for (Map.Entry<BlockPos, CellEnding> entry : endings.entrySet()) {
            if (notDone(entry.getValue()) && excluded.contains(entry.getKey())) count++;
        }
        return count;
    }

    /** 此刻仍待施工或待加载核对的未完成格数（不含已被排除或放弃的格）。 */
    int remainingWork() {
        return Math.max(0, notDone() - skippedWork());
    }

    /** 全部格都对了（或这次放好、清好、倒好、交给机器）。 */
    boolean allSettled() {
        return notDone() == 0;
    }

    /** 还有几格没做成（不算交给机器的、受保护的）。 */
    int unsettled() {
        int count = 0;
        for (CellEnding ending : endings.values()) {
            if (ending == CellEnding.WRONG_BLOCK || ending == CellEnding.WRONG_STATE || ending == CellEnding.MISSING
                    || ending == CellEnding.UNKNOWN) count++;
        }
        return count;
    }

    Map<String, Integer> counts() {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (CellEnding ending : CellEnding.values()) counts.put(ending.key(), 0);
        for (CellEnding ending : endings.values()) counts.merge(ending.key(), 1, Integer::sum);
        return counts;
    }

    Map<String, Integer> materialsUsed() {
        return Map.copyOf(materialsUsed);
    }

    /** 备料收场时对一笔账：这一样身上的库存比去备前多出几件，就是这次自己补进来的。 */
    void supplemented(String itemId, int count) {
        if (count > 0) materialsSupplemented.merge(itemId, count, Integer::sum);
    }

    Map<String, Integer> materialsSupplemented() {
        return Map.copyOf(materialsSupplemented);
    }

    List<ConstructionDetails.ProblemGroup> problemGroups() {
        List<ConstructionDetails.ProblemGroup> groups = new ArrayList<>();
        problems.forEach((reason, cells) -> groups.add(new ConstructionDetails.ProblemGroup(reason, cells.size(), cells)));
        return groups;
    }

    /**
     * 没做成的格按原因合并计数，每句原因带着它算哪种问题：收场时拼成交给上一层的结论。
     * 只数收场时还没做成的格：中途记过缺料、后来补料放上了的格不再算进去，原因的格数才和开头的格数对得上。
     */
    ReasonCounts reasonCounts() {
        ReasonCounts counts = new ReasonCounts();
        problems.forEach((reason, cells) -> counts.add(problemKinds.get(reason), reason,
                (int) cells.stream().filter(pos -> notDone(endings.get(pos))).count()));
        return counts;
    }

    /**
     * 收场时没做成的格一共几格：还缺、不对、没加载、挖不动（基岩、世界边界）、受保护没动的都算，
     * 对上了、这次做好、交给机器的不算。结果的总述和问题开头的格数都用这一个数，两处说的才一样。
     */
    int notDone() {
        int count = 0;
        for (CellEnding ending : endings.values()) if (notDone(ending)) count++;
        return count;
    }

    // 这个结局算不算没做成：和"全部格都对了"的判断互为反面。
    private static boolean notDone(CellEnding ending) {
        return switch (ending) {
            case MATCHES, PLACED, CLEARED, POURED, CHECKED_BY_MACHINE -> false;
            case null -> false;
            default -> true;
        };
    }

    /** 这次确认放好的格：盖房子记"她真放下过哪几格"用。 */
    Set<BlockPos> placed() {
        Set<BlockPos> placed = new LinkedHashSet<>();
        endings.forEach((pos, ending) -> {
            if (ending == CellEnding.PLACED) placed.add(pos);
        });
        return placed;
    }

    /** 受保护的格有几格。 */
    int protectedCount() {
        int count = 0;
        for (CellEnding ending : endings.values()) if (ending == CellEnding.PROTECTED) count++;
        return count;
    }

    ConstructionDetails details(String dimension, List<BlockPos> temporariesLeft, Integer fixturesSkipped) {
        Blueprint.Bounds bounds = blueprint.bounds();
        BlockPos anchor = blueprint.anchor();
        return new ConstructionDetails(new WorldPosition(anchor.getX(), anchor.getY(), anchor.getZ(), dimension),
                bounds.min(), bounds.max(), counts(), problemGroups(), materialsUsed(), materialsSupplemented(),
                temporariesLeft, fixturesSkipped);
    }

    /** 蓝图里声明的全部格位置：垫临时方块时避开它们（那些格本来就要有方块或要空着）。 */
    Set<BlockPos> declared() {
        return endings.keySet();
    }

    /** 蓝图最低那层的 y：人站得比它高就是在往上盖，不问留出口。 */
    int lowestDeclaredY() {
        return blueprint.bounds().min().getY();
    }
}
