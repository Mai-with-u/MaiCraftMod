// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.kernel.ability;

import org.maiwithu.maicraft.kernel.task.TaskFactories;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

/**
 * 能力注册表：内核和 MCP 入口认识能力的唯一途径。启动时创建，按清单登记能力，再交给需要它的服务。
 *
 * <p>登记能力时同时登记它的任务，保证"有能力就能创建它的任务"，
 * 不会出现能力列表里有、真去做时却找不到任务的情况。
 *
 * <p>能力需要的联动模组有一个没装，或当前运行环境不支持该能力时，这个能力就不登记：
 * 不出现在能力列表里，任务也不登记；按名字下达或查询时能查到它缺模组还是运行环境不支持，
 * 回话里说清原因，而不是只说"没有这个能力"。
 */
public final class AbilityRegistry {
    private static final Set<RuntimeSide> ALL_SIDES = Set.copyOf(EnumSet.allOf(RuntimeSide.class));

    private final Map<String, AbilityModule> modules = new LinkedHashMap<>();
    /** 因为缺模组没登记的能力：能力 ID → 缺的模组 ID，按字母序。 */
    private final Map<String, List<String>> missingMods = new LinkedHashMap<>();
    /** 因为当前运行环境不支持而没登记的能力：能力 ID → 该能力要求的运行环境。 */
    private final Map<String, RuntimeSide> unsupportedSides = new LinkedHashMap<>();
    private final TaskFactories taskFactories;
    private final Predicate<String> modInstalled;
    private final Set<RuntimeSide> supportedSides;

    /** 不查模组的注册表：当作需要的模组都装了且接收全部运行环境；离线测试与不涉及联动的地方用。 */
    public AbilityRegistry(TaskFactories taskFactories) {
        this(taskFactories, modId -> true, ALL_SIDES);
    }

    /**
     * 客户端默认注册表：接收双端通用与仅客户端能力，只按模组安装状态过滤。
     *
     * @param modInstalled 某个模组 ID 装没装；启动时传加载器环境的回答
     */
    public AbilityRegistry(TaskFactories taskFactories, Predicate<String> modInstalled) {
        this(taskFactories, modInstalled, ALL_SIDES);
    }

    /**
     * 按模组安装状态与允许的运行环境集合构造注册表。
     *
     * @param modInstalled   某个模组 ID 装没装；启动时传加载器环境的回答
     * @param supportedSides 本运行环境允许登记的能力运行环境集合
     */
    public AbilityRegistry(TaskFactories taskFactories, Predicate<String> modInstalled,
                           Set<RuntimeSide> supportedSides) {
        this.taskFactories = Objects.requireNonNull(taskFactories, "taskFactories");
        this.modInstalled = Objects.requireNonNull(modInstalled, "modInstalled");
        this.supportedSides = Set.copyOf(Objects.requireNonNull(supportedSides, "supportedSides"));
    }

    /** 纯服务端模式用的注册表：只登记双端通用能力，自动跳过仅客户端能力。 */
    public static AbilityRegistry forServer(TaskFactories taskFactories, Predicate<String> modInstalled) {
        return new AbilityRegistry(taskFactories, modInstalled, Set.of(RuntimeSide.BOTH));
    }

    /** 登记一个能力；同一个 ID 重复登记直接报错。运行环境不支持或需要的模组没装就不登记，只记下跳过原因。 */
    public void register(AbilityModule module) {
        AbilitySpec spec = Objects.requireNonNull(module, "module").spec();
        if (modules.containsKey(spec.id()) || missingMods.containsKey(spec.id())
                || unsupportedSides.containsKey(spec.id())) {
            throw new IllegalStateException("能力 " + spec.id() + " 重复登记");
        }
        // 先按当前运行环境筛掉本端不能跑的能力，避免在纯服务端模式下注册仅客户端任务工厂。
        if (!supportedSides.contains(spec.runtimeSide())) {
            unsupportedSides.put(spec.id(), spec.runtimeSide());
            return;
        }
        List<String> missing = spec.requiredMods().stream().map(RequiredMod::modId)
                .filter(modId -> !modInstalled.test(modId)).sorted().toList();
        if (!missing.isEmpty()) {
            missingMods.put(spec.id(), missing);
            return;
        }
        modules.put(spec.id(), module);
        module.registerTasks(taskFactories);
    }

    /** 清空全部能力与任务登记：能力模块带着创建它的那份现场，现场丢弃时登记一并作废，换现场后重新登记。 */
    public void clearRegistered() {
        modules.clear();
        missingMods.clear();
        unsupportedSides.clear();
        taskFactories.clear();
    }

    /** 这个能力因为缺模组没登记时，缺的是哪些模组；登记了的、或根本没有这个能力时为空。 */
    public List<String> missingModsFor(String id) {
        return missingMods.getOrDefault(id, List.of());
    }

    /** 这个能力因为当前运行环境不支持没登记时，返回它要求的运行环境；其余情况为空。 */
    public Optional<RuntimeSide> unsupportedSideFor(String id) {
        return Optional.ofNullable(unsupportedSides.get(id));
    }

    /** 本注册表是否允许登记指定运行环境标记的能力。 */
    public boolean supportsSide(RuntimeSide side) {
        return supportedSides.contains(Objects.requireNonNull(side, "side"));
    }

    public Optional<AbilityModule> find(String id) {
        return Optional.ofNullable(modules.get(id));
    }

    /** 按登记顺序的全部能力。 */
    public List<AbilityModule> all() {
        return Collections.unmodifiableList(new ArrayList<>(modules.values()));
    }

    /** 按登记顺序返回指定运行环境标记的全部已登记能力。 */
    public List<AbilityModule> allFor(RuntimeSide side) {
        RuntimeSide expected = Objects.requireNonNull(side, "side");
        // 按原登记顺序过滤，保持对外列表稳定性。
        return modules.values().stream()
                .filter(module -> module.spec().runtimeSide() == expected)
                .toList();
    }

    /** 按登记顺序返回运行环境落在指定集合内的全部已登记能力。 */
    public List<AbilityModule> availableOn(Set<RuntimeSide> sides) {
        Set<RuntimeSide> allowed = Set.copyOf(Objects.requireNonNull(sides, "sides"));
        // 供端侧查询按允许的运行环境集合筛出可用能力，不改变原注册表内容。
        return modules.values().stream()
                .filter(module -> allowed.contains(module.spec().runtimeSide()))
                .toList();
    }

    /** 与本注册表配套的任务工厂表。 */
    public TaskFactories taskFactories() {
        return taskFactories;
    }
}
