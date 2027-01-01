// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.remember;

import java.util.ArrayList;
import java.util.Locale;
import java.util.List;

import org.maiwithu.maicraft.behavior.worldmemory.RememberedBase;
import org.maiwithu.maicraft.behavior.worldmemory.RememberedRegion;
import org.maiwithu.maicraft.behavior.worldmemory.RememberedStation;
import org.maiwithu.maicraft.behavior.worldmemory.WorldMemory;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.progress.ProgressTracker;
import org.maiwithu.maicraft.kernel.result.ResultDetails;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.Next;
import org.maiwithu.maicraft.kernel.task.PhasedTask;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 记地点任务：把名字与位置写进世界记忆、把一块地方圈成玩家地盘，或把一个名字忘掉。不移动角色、不读地形、
 * 不核实那里能不能站人——这些交给真正去那里的能力。写完当场结束，世界的改变只有记忆里多（少）了一条。
 *
 * <p>同名覆盖是本来的规矩：覆盖前记成什么已在输入里，随结果交给 LLM 对照。
 */
public final class RememberPlaceTask extends PhasedTask<RememberPlaceTask.Phase> {

    /** 只有一个阶段：写（删）完即结束。 */
    public enum Phase { WRITE }

    private final RememberPlaceInput input;
    private final WorldMemory memory;
    private WorldMemory.AreaForgotten areaForgotten;

    public RememberPlaceTask(RememberPlaceInput input, WorldMemory memory) {
        // 一刻内完成的小事，卡住判断只作兜底，不会真的等到。
        super("记地点", Phase.WRITE, new ProgressTracker(20L, Long.MAX_VALUE));
        this.input = input;
        this.memory = memory;
    }

    /** 一块地盘的形状：中心与半径（格）。 */
    record RegionShape(WorldPosition center, int radius) {
        static RegionShape of(RememberedRegion region) {
            return region == null ? null : new RegionShape(region.center(), region.radiusBlocks());
        }
    }

    /** 一座箱式加工站的配置摘要：途径、投料口、取货口与排除表。 */
    record StationShape(String via, WorldPosition input, WorldPosition output, List<String> exclude) {
        static StationShape of(RememberedStation station) {
            return station == null ? null
                    : new StationShape(station.via(), station.input(), station.output(), station.exclude());
        }
    }

    /**
     * 结果细节：名字、做了哪种操作。记地点时 position 是那个位置，圈地盘时 position 是中心、radius 是半径，
     * 标注加工站时 station 是新配置；改记时有 previous_position（圈地盘还有 previous_radius，加工站有 previous_station）；
     * 忘掉时 previous_position 是忘掉的地点，forgotten_region 是忘掉的地盘，forgotten_station 是忘掉的加工站；
     * 按范围清记忆时有 position、radius 与 forgotten。
     */
    record RememberDetails(String name, String operation, WorldPosition position, Integer radius,
            WorldPosition previousPosition, Integer previousRadius, RegionShape forgottenRegion,
            WorldMemory.AreaForgotten forgotten, StationShape station, StationShape previousStation,
            StationShape forgottenStation)
            implements ResultDetails {

        /** 记地点（或忘掉只记过地点的名字）时的细节：没有半径、地盘与加工站。 */
        static RememberDetails ofPlace(String name, String operation, WorldPosition position,
                WorldPosition previousPosition) {
            return new RememberDetails(name, operation, position, null, previousPosition, null, null, null,
                    null, null, null);
        }

        /** 标注箱式加工站时的细节。 */
        static RememberDetails ofStation(String name, RememberedStation current, RememberedStation previous) {
            return new RememberDetails(name, "station", null, null, null, null, null, null,
                    StationShape.of(current), StationShape.of(previous), null);
        }
    }

    @Override protected Action enter(Phase phase) {
        // 写记忆是一刻内的小事，不需要动作。
        return null;
    }

    @Override protected Next<Phase> tick(Phase phase, TickContext context) {
        return switch (input.operation()) {
            case MAIN_BASE, OUTPOST, RETIRE_BASE -> changeBase();
            case FORGET -> forget();
            case FORGET_AREA -> forgetArea();
            case REGION -> region();
            case STATION -> station();
            case REMEMBER -> remember();
        };
    }

    // 换家只改变以后发展和自动取材的地点，实际重生点要在游戏里另行核实。
    private Next<Phase> changeBase() {
        RememberedBase.Status status = switch (input.operation()) {
            case MAIN_BASE -> RememberedBase.Status.MAIN;
            case OUTPOST -> RememberedBase.Status.OUTPOST;
            default -> RememberedBase.Status.RETIRED;
        };
        memory.rememberBase(new RememberedBase(input.name(), input.position(), input.radius(), status));
        String action = switch (status) {
            case MAIN -> "已设为主基地，原主基地停用，请核对重生点和旧工程";
            case OUTPOST -> "已设为分基地";
            case RETIRED -> "已停用，设施和档案保留，仍可点名回访";
        };
        return Next.done(TaskResult.builder(TaskResult.Status.DONE, "「" + input.name() + "」" + action)
                .details(details()).build());
    }

    // 按范围清理失效记忆：清掉范围内命名地点、容器、工作站与产地线索，地盘、加工站、建筑机器档案与临时方块不动。
    private Next<Phase> forgetArea() {
        areaForgotten = memory.forgetArea(input.position(), input.radius());
        String summary;
        if (areaForgotten.totalRemoved() == 0) {
            summary = describe(input.position()) + " 周围 " + input.radius() + " 格内没有要清理的地点或记忆";
        } else {
            summary = "已清理 " + describe(input.position()) + " 周围 " + input.radius() + " 格内的失效记忆：地点 "
                    + areaForgotten.places().size() + " 处、容器 " + areaForgotten.container()
                    + " 条、工作站 " + areaForgotten.workstation() + " 条、产地线索 " + areaForgotten.site() + " 条";
        }
        return Next.done(TaskResult.builder(TaskResult.Status.DONE, summary)
                .details(details())
                .build());
    }

    // 忘掉：同名的地点、地盘与加工站记过哪样忘哪样，结果写清忘掉的是哪几样。
    private Next<Phase> forget() {
        List<String> forgotten = new ArrayList<>();
        if (input.previous() != null) {
            memory.forgetPlace(input.name());
            forgotten.add("地点");
        }
        if (input.previousRegion() != null) {
            memory.forgetRegion(input.name());
            forgotten.add("地盘");
        }
        if (input.previousStation() != null) {
            memory.forgetStation(input.name());
            forgotten.add("加工站");
        }
        return Next.done(TaskResult.builder(TaskResult.Status.DONE,
                        "已忘掉" + joinChinese(forgotten) + "「" + input.name() + "」")
                .details(details())
                .build());
    }

    // 两项用"和"，三项及以上用"、…和…"。
    private static String joinChinese(List<String> items) {
        if (items.size() <= 1) return items.isEmpty() ? "" : items.getFirst();
        if (items.size() == 2) return items.get(0) + "和" + items.get(1);
        return String.join("、", items.subList(0, items.size() - 1)) + "和" + items.getLast();
    }

    // 圈地盘：同名用新中心、新半径覆盖；记下立刻生效，保护判断把里面的方块都当受保护。
    private Next<Phase> region() {
        memory.rememberRegion(input.name(), input.position(), input.radius());
        return Next.done(TaskResult.builder(TaskResult.Status.DONE,
                        "已把「" + input.name() + "」圈成玩家地盘：中心 " + describe(input.position()) + "，半径 "
                                + input.radius() + " 格；里面的方块不拆，箱子不当成能取用的")
                .details(details())
                .build());
    }

    // 标注箱式加工站：同名覆盖，结果写明进出料口与排除项，后续 obtain 烧炼时优先走它。
    private Next<Phase> station() {
        RememberedStation current = input.station();
        memory.rememberStation(current);
        String excluded = current.exclude().isEmpty() ? "" : "，排除 " + String.join("、", current.exclude());
        String summary = "已标注箱式加工站「" + current.name() + "」（" + current.via() + "）：投料口 "
                + describe(current.input()) + "，取货口 " + describe(current.output()) + excluded;
        return Next.done(TaskResult.builder(TaskResult.Status.DONE, summary)
                .details(details())
                .build());
    }

    // 记住：同名用新位置覆盖；覆盖前记在哪随结果说明，位置没变的情况在决定阶段就当场完成不进这里。
    private Next<Phase> remember() {
        memory.remember(input.name(), input.position());
        return Next.done(TaskResult.builder(TaskResult.Status.DONE,
                        "已把「" + input.name() + "」记在 " + describe(input.position()))
                .details(details())
                .build());
    }

    @Override protected ResultDetails details() {
        // 结果在这里一定已经写完；细节与 tick 里给出去的一致。
        return switch (input.operation()) {
            case MAIN_BASE, OUTPOST, RETIRE_BASE -> new RememberDetails(input.name(),
                    input.operation().name().toLowerCase(Locale.ROOT), input.position(), input.radius(),
                    input.previous(), null, null, null, null, null, null);
            case REMEMBER -> RememberDetails.ofPlace(input.name(), "remember", input.position(), input.previous());
            case REGION -> {
                RememberedRegion before = input.previousRegion();
                yield new RememberDetails(input.name(), "region", input.position(), input.radius(),
                        before == null ? null : before.center(), before == null ? null : before.radiusBlocks(),
                        null, null, null, null, null);
            }
            case STATION -> RememberDetails.ofStation(input.name(), input.station(), input.previousStation());
            case FORGET -> new RememberDetails(input.name(), "forget", null, null, input.previous(), null,
                    RegionShape.of(input.previousRegion()), null, null, null,
                    StationShape.of(input.previousStation()));
            case FORGET_AREA -> new RememberDetails(null, "forget_area", input.position(), input.radius(),
                    null, null, null, areaForgotten, null, null, null);
        };
    }

    static String describe(WorldPosition position) {
        return "(" + position.x() + ", " + position.y() + ", " + position.z()
                + (position.dimension() == null ? "" : "，" + position.dimension()) + ")";
    }
}
