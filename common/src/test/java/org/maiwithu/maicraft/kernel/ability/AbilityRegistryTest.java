// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.kernel.ability;

import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.kernel.goal.StepContext;
import org.maiwithu.maicraft.kernel.goal.StepDecision;
import org.maiwithu.maicraft.kernel.goal.TargetKind;
import org.maiwithu.maicraft.kernel.param.ParamSpecs;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.CloseReason;
import org.maiwithu.maicraft.kernel.task.Task;
import org.maiwithu.maicraft.kernel.task.TaskFactories;
import org.maiwithu.maicraft.kernel.task.TaskInput;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.kernel.task.TickResult;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 能力注册：登记能力时同时登记它的任务；同一个能力不能登记两次；需要的模组没装就不登记；能力 ID 形如 maicraft:小写名。 */
class AbilityRegistryTest {

    private record Remember(String name) implements TaskInput {
        @Override public String describe() {
            return "记住" + name;
        }
    }

    // 最小的能力：记住一个地点；登记时顺带登记它的任务。
    private static final class RememberModule implements AbilityModule {
        private final Set<RequiredMod> requiredMods;

        RememberModule() {
            this(Set.of());
        }

        RememberModule(Set<RequiredMod> requiredMods) {
            this.requiredMods = requiredMods;
        }

        @Override public AbilitySpec spec() {
            return rememberSpec("maicraft:remember", requiredMods);
        }

        @Override public StepDecision decide(StepContext step) {
            return new StepDecision.Run(new Remember("家"));
        }

        @Override public void registerTasks(TaskFactories factories) {
            factories.register(Remember.class, input -> new Task() {
                @Override public TickResult tick(TickContext context) {
                    return TickResult.finished(TaskResult.done("记住了" + input.name()));
                }

                @Override public void pause() {}

                @Override public TaskResult close(CloseReason reason) {
                    return TaskResult.done("记住了" + input.name());
                }

                @Override public String describe() {
                    return input.describe();
                }
            });
        }
    }

    private static AbilitySpec rememberSpec(String id) {
        return rememberSpec(id, Set.of());
    }

    private static AbilitySpec rememberSpec(String id, Set<RequiredMod> requiredMods) {
        return new AbilitySpec(id, "记住一个地点", AbilityDoc.forAbility("remember"), ParamSpecs.EMPTY,
                Set.of(TargetKind.HERE), ExecutionMode.MEMORY_ONLY, requiredMods, List.of(), Listing.LISTED);
    }

    @Test
    void registersModuleTogetherWithItsTasks() {
        AbilityRegistry registry = new AbilityRegistry(new TaskFactories());
        registry.register(new RememberModule());

        assertTrue(registry.find("maicraft:remember").isPresent());
        assertTrue(registry.taskFactories().supports(Remember.class), "登记能力时必须同时登记它的任务");
        assertEquals("remember", registry.all().getFirst().spec().name());
    }

    @Test
    void rejectsDuplicateRegistration() {
        AbilityRegistry registry = new AbilityRegistry(new TaskFactories());
        registry.register(new RememberModule());

        assertThrows(IllegalStateException.class, () -> registry.register(new RememberModule()));
    }

    @Test
    void skipsAbilitiesWhoseRequiredModsAreMissing() {
        AbilityRegistry registry = new AbilityRegistry(new TaskFactories(), modId -> modId.equals("create"));
        registry.register(new RememberModule(Set.of(RequiredMod.of("ae2"), RequiredMod.of("create"))));

        assertTrue(registry.find("maicraft:remember").isEmpty());
        assertTrue(registry.all().isEmpty(), "缺模组的能力不出现在能力列表里");
        assertFalse(registry.taskFactories().supports(Remember.class), "没登记的能力不该留下它的任务");
        assertEquals(List.of("ae2"), registry.missingModsFor("maicraft:remember"));
        assertTrue(registry.missingModsFor("maicraft:nothing").isEmpty());
    }

    @Test
    void registersAbilitiesWhenEveryRequiredModIsInstalled() {
        AbilityRegistry registry = new AbilityRegistry(new TaskFactories(), modId -> true);
        registry.register(new RememberModule(Set.of(RequiredMod.of("create"))));

        assertTrue(registry.find("maicraft:remember").isPresent());
        assertTrue(registry.missingModsFor("maicraft:remember").isEmpty());
    }

    private record Capture(String view) implements TaskInput {
        @Override public String describe() {
            return "拍画面" + view;
        }
    }

    // 仅客户端能力替身：用来验证纯服务端注册表会跳过仅客户端能力并记录原因。
    private static final class ClientOnlyModule implements AbilityModule {
        @Override public AbilitySpec spec() {
            return new AbilitySpec("maicraft:client_preview", "仅客户端画面预览", AbilityDoc.forAbility("remember"),
                    ParamSpecs.EMPTY, Set.of(TargetKind.HERE), ExecutionMode.READ_ONLY, Set.of(), List.of(),
                    Listing.LISTED, RuntimeSide.CLIENT_ONLY);
        }

        @Override public StepDecision decide(StepContext step) {
            return new StepDecision.Run(new Capture("当前视角"));
        }

        @Override public void registerTasks(TaskFactories factories) {
            factories.register(Capture.class, input -> new Task() {
                @Override public TickResult tick(TickContext context) {
                    return TickResult.finished(TaskResult.done("已拍画面"));
                }

                @Override public void pause() {}

                @Override public TaskResult close(CloseReason reason) {
                    return TaskResult.done("已拍画面");
                }

                @Override public String describe() {
                    return input.describe();
                }
            });
        }
    }

    @Test
    void rejectsMalformedAbilityIds() {
        assertThrows(IllegalArgumentException.class, () -> rememberSpec("remember"));
        assertThrows(IllegalArgumentException.class, () -> rememberSpec("maicraft:Remember"));
        assertThrows(IllegalArgumentException.class, () -> rememberSpec("other:remember"));
    }

    @Test
    void defaultsRuntimeSideToBothAndValidatesNull() {
        // 既有 9 参构造器不传运行环境时默认视为双端可用，保证现有能力零改动兼容。
        AbilitySpec defaultSpec = rememberSpec("maicraft:remember");
        assertEquals(RuntimeSide.BOTH, defaultSpec.runtimeSide());
        assertTrue(RuntimeSide.BOTH.supportsServer());
        assertFalse(RuntimeSide.CLIENT_ONLY.supportsServer());

        assertThrows(NullPointerException.class, () -> new AbilitySpec(
                "maicraft:remember", "记住一个地点", AbilityDoc.forAbility("remember"), ParamSpecs.EMPTY,
                Set.of(TargetKind.HERE), ExecutionMode.MEMORY_ONLY, Set.of(), List.of(), Listing.LISTED, null));
    }

    @Test
    void defaultRegistryAcceptsBothSidesAndFiltersQueriesByRuntimeSide() {
        AbilityRegistry registry = new AbilityRegistry(new TaskFactories());
        registry.register(new RememberModule());
        registry.register(new ClientOnlyModule());

        // 客户端默认注册表接收全部运行环境，按运行环境查询可精准筛选且保持登记顺序。
        assertTrue(registry.supportsSide(RuntimeSide.BOTH));
        assertTrue(registry.supportsSide(RuntimeSide.CLIENT_ONLY));
        assertEquals(2, registry.all().size());
        assertEquals(List.of("maicraft:remember"),
                registry.allFor(RuntimeSide.BOTH).stream().map(m -> m.spec().id()).toList());
        assertEquals(List.of("maicraft:client_preview"),
                registry.allFor(RuntimeSide.CLIENT_ONLY).stream().map(m -> m.spec().id()).toList());
        assertEquals(List.of("maicraft:remember"),
                registry.availableOn(Set.of(RuntimeSide.BOTH)).stream().map(m -> m.spec().id()).toList());
        assertEquals(List.of("maicraft:remember", "maicraft:client_preview"),
                registry.availableOn(Set.of(RuntimeSide.BOTH, RuntimeSide.CLIENT_ONLY))
                        .stream().map(m -> m.spec().id()).toList());
        assertTrue(registry.unsupportedSideFor("maicraft:client_preview").isEmpty());
    }

    @Test
    void serverRegistrySkipsClientOnlyAbilitiesAndRecordsUnsupportedSide() {
        AbilityRegistry registry = AbilityRegistry.forServer(new TaskFactories(), modId -> true);
        registry.register(new RememberModule());
        registry.register(new ClientOnlyModule());

        // 纯服务端注册表只登记双端能力；仅客户端能力不进列表、不注册任务，但保留跳过原因供报错说明。
        assertTrue(registry.supportsSide(RuntimeSide.BOTH));
        assertFalse(registry.supportsSide(RuntimeSide.CLIENT_ONLY));
        assertTrue(registry.find("maicraft:remember").isPresent());
        assertTrue(registry.find("maicraft:client_preview").isEmpty());
        assertEquals(1, registry.all().size());
        assertTrue(registry.taskFactories().supports(Remember.class));
        assertFalse(registry.taskFactories().supports(Capture.class), "被运行环境跳过的能力不应登记任务");
        assertEquals(Optional.of(RuntimeSide.CLIENT_ONLY), registry.unsupportedSideFor("maicraft:client_preview"));
        assertTrue(registry.unsupportedSideFor("maicraft:remember").isEmpty());

        // 即使先前因运行环境被跳过，同一 ID 再次登记仍视为重复登记。
        assertThrows(IllegalStateException.class, () -> registry.register(new ClientOnlyModule()));

        // 清空登记后一并清掉跳过记录，换现场重新登记时不受历史状态污染。
        registry.clearRegistered();
        assertTrue(registry.unsupportedSideFor("maicraft:client_preview").isEmpty());
        assertTrue(registry.all().isEmpty());
    }
}
