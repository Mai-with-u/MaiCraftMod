// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.construction;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import org.maiwithu.maicraft.behavior.construction.ConstructionApi.ReadsSite;
import org.maiwithu.maicraft.behavior.permission.StructureProtection;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.ResultDetails;

/** 先按整张蓝图核对影响，开工后每次动手复核那一格。确认只覆盖这批对象和通行变化。 */
public final class SiteSurvey {
    /** 选址只是同高度平移的估计，保留未看清数量，不拿未知位置当空地。 */
    public record Alternative(String anchor, int clear, int unsupported, int unknown) {}

    /** 交给模型的现场事实。图上只画邻近一片，清理和冲突清单覆盖整张图纸。 */
    public record Report(String anchor, String bounds, Map<String, Integer> clear, List<String> impacts,
                         int unloaded, List<Alternative> alternatives, SiteMap siteMap, String confirmSite)
            implements ResultDetails {}

    private final Blueprint plan;
    private final SurveyRequest request;
    private final ConstructionServices services;
    private final ReadsSite world;
    private final SiteAccess access;
    private final Set<String> approved = new HashSet<>();
    private final Map<BlockPos, StructureProtection> owners = new LinkedHashMap<>();
    private final Map<BlockPos, BlockState> approvedBlocks = new LinkedHashMap<>();

    private boolean reviewed;

    /** 施工已经动过第一块方块：此后现场的变化都是施工推进自己造成的，快照复核退场。 */
    private boolean touched;

    /** 施工动过方块（清掉、放好、倒过）之后调：现场此后由施工自己改，快照复核退场。 */
    void markTouched() {
        touched = true;
    }

    /** 一台机器分两遍施工时，两遍共用同一份开工前的现场。 */
    public SiteSurvey(Blueprint plan, SurveyRequest request, ConstructionServices services) {
        this.plan = plan;
        this.request = request;
        this.services = services;
        world = services.site();
        access = new SiteAccess(world, plan);
    }

    /** C：保留仍在用的设备和通道。需要改动时先让玩家看到全部影响，再按确认的范围施工。 */
    Report inspect() {
        if (reviewed) return null;
        Map<String, Integer> clear = new LinkedHashMap<>();
        Set<String> impacts = new LinkedHashSet<>();
        Set<BlockPos> conflicts = new HashSet<>();
        int unloaded = 0;
        for (PlannedCell cell : plan.cells()) {
            BlockPos p = cell.pos();
            if (!world.loaded(p)) {
                unloaded++;
                continue;
            }
            BlockState state = world.state(p);
            if (cell.placedBy() == PlacedBy.MACHINE || PlacementPrediction.complete(cell, state)) continue;
            Set<String> changes = new LinkedHashSet<>();
            if (replacing(cell, state)) {
                StructureProtection owner = world.structure(p);
                boolean visible = world.visible(p);
                String type = visible ? id(state) : "遮挡，种类未知";
                clear.merge(type, 1, Integer::sum);
                if (needsConsent(p, state, owner)) {
                    changes.add("替换 " + type + " @ " + p.toShortString() + " " + owner.describe());
                    approvedBlocks.put(p, state);
                    owners.put(p, owner);
                }
            }
            access.effects(cell, changes);
            if (!changes.isEmpty()) {
                conflicts.add(p);
                impacts.addAll(changes);
            }
        }
        approved.addAll(impacts);
        String confirmation = impacts.isEmpty() ? null : confirmation(impacts);
        if (!request.only() && (confirmation == null || confirmation.equals(request.confirmation()))) {
            reviewed = true;
            return null;
        }
        Blueprint.Bounds box = plan.bounds();
        BlockPos center = new BlockPos((box.min().getX() + box.max().getX()) >> 1,
                plan.anchor().getY(), (box.min().getZ() + box.max().getZ()) >> 1);
        int radius = Math.clamp(Math.max(box.max().getX() - center.getX(), box.max().getZ() - center.getZ()) + 4, 8, 16);
        return new Report(plan.anchor().toShortString(), box.min().toShortString() + " 至 " + box.max().toShortString(),
                clear, List.copyOf(impacts), unloaded, alternatives(), SiteMap.draw(world, center, radius, false, plan, conflicts),
                confirmation);
    }

    private String confirmation(Set<String> impacts) {
        StringBuilder facts = new StringBuilder(plan.dimension()).append('|').append(plan.anchor()).append(request.target());
        for (PlannedCell cell : plan.cells()) {
            facts.append('|').append(cell.pos()).append(cell.state()).append(cell.placedBy());
        }
        approvedBlocks.forEach((pos, state) -> facts.append('|').append(pos).append(state));
        impacts.forEach(effect -> facts.append('|').append(effect));
        return UUID.nameUUIDFromBytes(facts.toString().getBytes(StandardCharsets.UTF_8)).toString();
    }

    private static String id(BlockState state) {
        return BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
    }

    private static boolean replacing(PlannedCell cell, BlockState state) {
        return !state.isAir() && (cell.kind() == CellKind.AIR
                || !PlacementPrediction.isProgress(cell, Blocks.AIR.defaultBlockState(), state));
    }

    private boolean needsConsent(BlockPos p, BlockState state, StructureProtection owner) {
        if (request.includes(p, state, owner)) return false;
        return owner.protects() || state.hasBlockEntity() || !world.natural(p) && !services.ledger().temporary(p, id(state));
    }

    /** 靠近、备料、重试期间现场可能换块。已被别人清掉的照常跳过；施工自己刚放与走近垫下的格不算被人动过。 */
    boolean changed(PlannedCell cell, Predicate<BlockPos> justPlaced) {
        // 复核保护的是「勘查到开工」之间现场被外人动；施工动过第一块方块后，现场每一下变化
        // 都是施工推进自己造成的（清一片、放一片都会改邻格的通行判断，快照必然对不上），
        // 不再跑快照复核——此后外部碰撞由许可、保护与如实失败兜底。
        if (touched) return false;
        // 要清的格本身就是要被这次施工变掉的：无论现场现在是什么（被换成别的方块也照清，
        // 挖不动或挖不得由许可与工具如实拦），复核不拦清障。
        if (cell.kind() == CellKind.AIR) return false;
        BlockPos p = cell.pos();
        if (!world.loaded(p)) return true;
        BlockState state = world.state(p);
        if (PlacementPrediction.complete(cell, state)) return false;
        if (replacing(cell, state) && needsConsent(p, state, world.structure(p)) && !justPlaced.test(p)
                && (!state.equals(approvedBlocks.get(p)) || !world.structure(p).equals(owners.get(p)))) return true;
        Set<String> effects = new LinkedHashSet<>();
        new SiteAccess(world, plan, justPlaced).effects(cell, effects);
        return !approved.containsAll(effects);
    }

    static Problem changedAt(BlockPos p) {
        return Problem.of(Problem.Kind.NEED_APPROVAL, "施工影响已变化，停在 " + p.toShortString(), "重新勘查后再决定");
    }

    /** 只比较邻近的同高度锚点，按清理、缺支撑和未知格排序。候选不自动执行。 */
    private List<Alternative> alternatives() {
        // 只有整张图都落在近处勘查范围内时才比较平移，避免把远处未勘查的大工程说成附近空地。
        if (request.original() != null || plan.cells().stream().allMatch(c -> c.kind() == CellKind.AIR)) return List.of();
        Blueprint.Bounds bounds = plan.bounds();
        if (bounds.max().getX() - bounds.min().getX() > 32 || bounds.max().getZ() - bounds.min().getZ() > 32) return List.of();
        List<Alternative> answers = new ArrayList<>();
        for (Direction direction : Direction.Plane.HORIZONTAL) {
            for (int distance : List.of(3, 6, 9)) {
                BlockPos delta = BlockPos.ZERO.relative(direction, distance);
                Alternative alternative = candidate(delta);
                if (alternative != null) answers.add(alternative);
            }
        }
        answers.sort(Comparator.comparingInt(Alternative::unknown)
                .thenComparingInt(a -> a.clear() + a.unsupported()));
        return answers;
    }

    private Alternative candidate(BlockPos delta) {
        int clear = 0;
        int unsupported = 0;
        int unknown = 0;
        Blueprint shifted = new Blueprint(plan.dimension(), plan.anchor().offset(delta),
                plan.cells().stream().map(c -> c.placedAt(delta, Rotation.NONE)).toList());
        SiteAccess shiftedAccess = new SiteAccess(world, shifted);
        Set<String> effects = new HashSet<>();
        for (PlannedCell cell : shifted.cells()) {
            BlockPos p = cell.pos();
            // 已知档案可以排除遮挡后的重叠候选，其他看不清的位置只计未知。
            if (world.structure(p).protects()) return null;
            if (!world.loaded(p) || !world.visible(p)) {
                unknown++;
                continue;
            }
            BlockState state = world.state(p);
            if (world.unbreakable(p)) return null;
            if (!state.isAir()) {
                if (!world.natural(p)) return null;
                clear++;
            }
            shiftedAccess.effects(cell, effects);
            if (!effects.isEmpty()) return null;
            if (cell.kind() != CellKind.AIR && shifted.cellAt(p.below()).isEmpty()
                    && world.loaded(p.below()) && world.state(p.below()).isAir()) unsupported++;
        }
        return unknown == shifted.cells().size() ? null
                : new Alternative(shifted.anchor().toShortString(), clear, unsupported, unknown);
    }
}
