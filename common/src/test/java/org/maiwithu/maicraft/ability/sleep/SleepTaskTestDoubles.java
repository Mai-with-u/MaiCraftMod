// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.sleep;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

import net.minecraft.core.BlockPos;

import org.maiwithu.maicraft.behavior.survival.beds.BedCandidate;
import org.maiwithu.maicraft.behavior.survival.beds.BedScanner;
import org.maiwithu.maicraft.behavior.survival.beds.PlacesBed;
import org.maiwithu.maicraft.behavior.acquire.mining.CollectsBlocks;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemNeeds;
import org.maiwithu.maicraft.behavior.approach.ApproachTarget;
import org.maiwithu.maicraft.behavior.approach.BringsPlayerClose;
import org.maiwithu.maicraft.game.interaction.InteractionConfirmation;
import org.maiwithu.maicraft.game.interaction.OverlayMessages;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.world.RespawnPoint;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.kernel.task.Task;
import org.maiwithu.maicraft.kernel.task.TickResult;

/** 睡觉任务测试（SleepTaskTest）的离线替身与搭台：扫床、点床、靠近、放床、弄床和推刻跑任务都从这里拿，替身行为只在这一处定义。 */
final class SleepTaskTestDoubles {

    static final BlockPos BED_A = new BlockPos(4, 64, 2);
    static final BlockPos BED_B = new BlockPos(9, 64, 7);

    // 各接口的替身：按脚本给出扫描结果、动作状态与拒绝提示语。
    static final class FakeScanner implements BedScanner {
        private final Deque<BedScan> scans = new ArrayDeque<>();
        Set<String> lastLandmarks;
        List<Set<BlockPos>> askedExclusions = new ArrayList<>();
        final List<BlockPos> sleptIn = new ArrayList<>();

        void offer(BedScan scan) {
            scans.add(scan);
        }

        @Override
        public BedScan scan(TickContext context, Set<BlockPos> excluded,
                Set<String> protectedLandmarks) {
            lastLandmarks = protectedLandmarks;
            askedExclusions.add(excluded);
            return scans.isEmpty() ? new BedScan(List.of(), true) : scans.remove();
        }

        @Override
        public void sleptIn(BlockPos bed) {
            sleptIn.add(bed);
        }
    }

    /** 一小段脚本动作：按次序返回状态，用完重复最后一个。 */
    static final class Scripted implements Action {
        private final List<ActionStatus> script = new ArrayList<>();
        private int index;

        Scripted(ActionStatus... statuses) {
            script.addAll(List.of(statuses));
        }

        @Override
        public ActionStatus tick(TickContext context) {
            ActionStatus status = script.get(Math.min(index, script.size() - 1));
            index++;
            return status;
        }

        @Override public void pause() {}

        @Override public void close() {}

        @Override public String describe() {
            return "脚本动作";
        }
    }

    static final class StubApproaches implements BringsPlayerClose {
        final List<BlockPos> targets = new ArrayList<>();
        private final Deque<Action> script = new ArrayDeque<>();

        void offer(Action action) {
            script.add(action);
        }

        @Override
        public Action toward(ApproachTarget target, Permissions permissions) {
            targets.add(target.anchorBlock());
            // 没脚本就一次成功：多数场景只关心"出发了、到了"。
            return script.isEmpty() ? new Scripted(ActionStatus.done()) : script.remove();
        }
    }

    static final class StubUsesBeds implements UsesBeds {
        final List<BlockPos> clicked = new ArrayList<>();
        private final Deque<Action> script = new ArrayDeque<>();

        void offer(Action action) {
            script.add(action);
        }

        @Override
        public Action use(BlockPos head, InteractionConfirmation confirmation) {
            clicked.add(head);
            return script.isEmpty() ? new Scripted(ActionStatus.done()) : script.remove();
        }
    }

    static final class StubObtain implements ItemNeeds {
        ItemRequest last;
        private final Deque<Action> script = new ArrayDeque<>();

        void offer(Action action) {
            script.add(action);
        }

        @Override
        public Action actionFor(ItemRequest request, Permissions permissions) {
            this.last = request;
            return script.isEmpty() ? new Scripted(ActionStatus.done()) : script.remove();
        }
    }

    /** 收方块替身：每次收都给一个走不到跟前挖不下来的失败动作。 */
    static final class StubCollects implements CollectsBlocks {
        @Override
        public Optional<Action> collect(BlockPos cell, Permissions permissions) {
            return Optional.of(new Scripted(ActionStatus.failed(
                    Problem.of(Problem.Kind.UNREACHABLE, "走不到床跟前，挖不下来", null))));
        }
    }

    /** 放床替身：放下后床头在给定的一格。 */
    static final class Placed implements PlacesBed.BedPlacement {
        private final BlockPos head;
        private final Action scripted = new Scripted(ActionStatus.done());

        Placed(BlockPos head) {
            this.head = head;
        }

        @Override
        public ActionStatus tick(TickContext context) {
            return scripted.tick(context);
        }

        @Override public void pause() {}

        @Override public void close() {}

        @Override public BlockPos placedHead() {
            return head;
        }

        @Override public String describe() {
            return "在身边放下床";
        }
    }

    static final class StubPlacer implements PlacesBed {
        Set<String> lastLandmarks;
        private BlockPos head;

        void offer(BlockPos head) {
            this.head = head;
        }

        @Override
        public Optional<BedPlacement> placeCarriedBed(Set<String> protectedLandmarks) {
            lastLandmarks = protectedLandmarks;
            // 每次都要能新建：能力先问"放床这条路通不通"再进阶段，问的时候不能把替身用掉。
            return head == null ? Optional.empty() : Optional.of(new Placed(head));
        }
    }

    static TickContext tick() {
        // 角色替身不接世界：维度爆炸检查与确认条件在这条任务路径上不会被触发。
        return new TickContext() {
            @Override public long gameTick() {
                return 100;
            }

            @Override public PlayerContext player() {
                return null;
            }
        };
    }

    static SleepTask task(FakeScanner scanner, StubPlacer placer, StubObtain obtain,
            StubApproaches approaches, StubUsesBeds usesBeds,
            Supplier<OverlayMessages.Shown> actionBar,
            Supplier<Optional<String>> carried) {
        // 缺省可睡窗口全开、排除名单任务自持：多数场景不关心这两样。
        return task(scanner, placer, obtain, approaches, usesBeds, actionBar, carried,
                moment -> true, new HashSet<>());
    }

    static SleepTask task(FakeScanner scanner, StubPlacer placer, StubObtain obtain,
            StubApproaches approaches, StubUsesBeds usesBeds,
            Supplier<OverlayMessages.Shown> actionBar,
            Supplier<Optional<String>> carried, SleepTask.ReadsSleepWindow sleepWindow,
            Set<BlockPos> sharedExclusions) {
        return new SleepTask(new SleepInput(null, Permissions.DEFAULT), scanner, placer, obtain,
                approaches, usesBeds, actionBar, carried::get, sleepWindow, sharedExclusions);
    }

    static NightRestTask nightRest(FakeScanner scanner, StubApproaches approaches,
            StubUsesBeds usesBeds, SleepTask.ReadsSleepWindow sleepWindow, Set<BlockPos> sharedExclusions) {
        return new NightRestTask(new SleepInput(null, Permissions.DEFAULT), scanner, new StubPlacer(),
                new StubObtain(), approaches, usesBeds, () -> null, Optional::empty,
                (cell, permissions) -> Optional.empty(), place -> Optional.empty(), moment -> false,
                sleepWindow, sharedExclusions, new NightRestReports(() -> 1), () -> null);
    }

    static NightRestTask nightRest(FakeScanner scanner, StubPlacer placer, StubObtain obtain,
            StubApproaches approaches, StubUsesBeds usesBeds, Supplier<Optional<String>> carried,
            NightRestTask.ReadsSleepState sleepState) {
        return nightRest(scanner, placer, obtain, approaches, usesBeds, carried, sleepState, () -> null);
    }

    /** @param respawnReadings 真实重生点的读数替身：夜休选床比较与收场交代按它说 */
    static NightRestTask nightRest(FakeScanner scanner, StubPlacer placer, StubObtain obtain,
            StubApproaches approaches, StubUsesBeds usesBeds, Supplier<Optional<String>> carried,
            NightRestTask.ReadsSleepState sleepState, Supplier<RespawnPoint.Reading> respawnReadings) {
        return new NightRestTask(new SleepInput(null, Permissions.DEFAULT), scanner, placer, obtain, approaches,
                usesBeds, () -> null, carried, (cell, permissions) -> Optional.empty(), place -> Optional.empty(),
                sleepState, moment -> true, new HashSet<>(), new NightRestReports(() -> 1), respawnReadings);
    }

    // 推进若干刻，任务提前结束就交出结果；没结束返回 null。
    static TaskResult runTicks(Task task, int ticks) {
        TickContext context = tick();
        task.start(context);
        for (int i = 0; i < ticks; i++) {
            if (task.tick(context) instanceof TickResult.Finished finished) {
                return finished.result();
            }
        }
        return null;
    }

    static TaskResult runToCompletion(Task task) {
        TickContext context = tick();
        task.start(context);
        for (int i = 0; i < 200; i++) {
            TickResult result = task.tick(context);
            if (result instanceof TickResult.Finished finished) {
                return finished.result();
            }
        }
        throw new AssertionError("任务两百刻内没有结束");
    }
}
