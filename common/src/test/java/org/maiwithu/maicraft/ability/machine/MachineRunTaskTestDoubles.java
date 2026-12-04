// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.machine;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;

import org.maiwithu.maicraft.ability.machine.spi.FullRun;
import org.maiwithu.maicraft.ability.machine.spi.MachineRole;
import org.maiwithu.maicraft.ability.machine.spi.MachineState;
import org.maiwithu.maicraft.behavior.inventory.containers.FeedReport;
import org.maiwithu.maicraft.behavior.recipe.GameRecipeTable;
import org.maiwithu.maicraft.behavior.recipe.RecipeLookup;
import org.maiwithu.maicraft.behavior.recipe.ShownIngredient;
import org.maiwithu.maicraft.behavior.recipe.ShownRecipe;
import org.maiwithu.maicraft.behavior.recipe.ShownStack;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.goal.Target;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.kernel.task.TickResult;

/** 用机器做东西任务测试（MachineRunTaskTest）的离线替身与搭台：方块位置、配方、投料与整机自跑的替身、一套 Rig 都从这里拿。 */
final class MachineRunTaskTestDoubles {

    static final BlockPos CELL = new BlockPos(6, 64, 6);
    static final String INGOT = "test:ingot";
    static final String PLATE = "test:plate";

    /** 一条压板配方：一台压机、一个铁锭进、一块铁板出。 */
    static ShownRecipe pressingRecipe() {
        return new ShownRecipe("test:pressing/plate", "test:pressing", "压制",
                List.of(ShownStack.item("test:press", "测试压机", 1)),
                List.of(ShownIngredient.of(ShownStack.item(INGOT, "铁锭", 1))),
                List.of(), List.of(ShownStack.item(PLATE, "铁板", 1)), null);
    }

    /** 一条灌注配方：一个铁锭加 10 份碳（查看器列成"别的东西"）出一块铁板。 */
    static ShownRecipe infusingRecipe() {
        return new ShownRecipe("test:infusing/plate", "test:infusing", "灌注",
                List.of(ShownStack.item("test:press", "测试压机", 1)),
                List.of(ShownIngredient.of(ShownStack.item(INGOT, "铁锭", 1)),
                        ShownIngredient.of(new ShownStack(ShownStack.Kind.OTHER, "test:carbon", "碳", 10, 1))),
                List.of(), List.of(ShownStack.item(PLATE, "铁板", 1)), null);
    }

    /** 交得出实情的投料动作替身：一刻做完，报进去几件与说明。 */
    static final class ReportedFeed implements Action, FeedReport {
        private final int delivered;
        private final List<String> notes;
        private final Runnable onEnd;

        ReportedFeed(int delivered, List<String> notes, Runnable onEnd) {
            this.delivered = delivered;
            this.notes = notes;
            this.onEnd = onEnd;
        }

        @Override public ActionStatus tick(TickContext context) {
            onEnd.run();
            return ActionStatus.done();
        }

        @Override public int delivered() {
            return delivered;
        }

        @Override public List<String> notes() {
            return notes;
        }

        @Override public String describe() {
            return "扔料替身";
        }
    }

    /** 机器自己从头做到尾的替身：一刻做完，报做出几件、做全没有与说明。 */
    record WholeRun(int produced, boolean complete, List<String> notes) implements FullRun {
        @Override public ActionStatus tick(TickContext context) {
            return ActionStatus.done();
        }

        @Override public String describe() {
            return "整段替身";
        }
    }

    static Target positionOf(BlockPos cell) {
        return new Target.Position(cell.getX(), cell.getY(), cell.getZ(), null);
    }

    /** 一套离线替身：投料一完成出口就出满，机器一直读作在转。 */
    static final class Rig {
        final MachineTestDoubles.FakeMachineType type =
                new MachineTestDoubles.FakeMachineType("test:press", "测试压机",
                        MachineRole.PROCESSING, state -> state.is(Blocks.FURNACE));
        final MachineTestDoubles.FakeWorld world = new MachineTestDoubles.FakeWorld();
        final MachineTestDoubles.FakeNeeds needs = new MachineTestDoubles.FakeNeeds();
        final MachineTestDoubles.FakeClose close = new MachineTestDoubles.FakeClose();
        final MachineTestDoubles.FakeClicks clicks = new MachineTestDoubles.FakeClicks();
        final MachineTestDoubles.FakeViewer viewer = new MachineTestDoubles.FakeViewer();
        final MachineServices services;

        Rig() {
            world.blocks.put(CELL, Blocks.FURNACE.defaultBlockState());
            type.state = () -> new MachineState(MachineState.Activity.RUNNING, null, null, List.of(),
                    Map.of(), "");
            services = new MachineServices(() -> null, world, List.of(type), List.of(),
                    new MachineTestDoubles.FakeArea(),
                    new RecipeLookup(List.of(viewer), new GameRecipeTable(Optional::empty)),
                    needs, close, clicks, new MachineTestDoubles.FakeSeen(),
                    new MachineTestDoubles.FakePlaces());
        }

        // 投料一完成，出口立刻长出要做的两件；取货一步收场。
        void machineRunsAtFullSpeed() {
            viewer.putMaking(PLATE, List.of(pressingRecipe()));
            viewer.putAtWorkstation("test:press", List.of(pressingRecipe()));
            type.feedActions.add(new MachineTestDoubles.Scripted(1,
                    () -> type.output.put(PLATE, type.output.getOrDefault(PLATE, 0) + 2)));
            type.takeActions.add(new MachineTestDoubles.Scripted(1, () -> { }));
        }

        /**
         * 出口在界面里的机器：开工前界面里是空的，投料一完成输出格就有 made 件（要回去点开才看得见）。
         *
         * @return 第几刻投的料（投完才写进去）
         */
        long[] menuMachineMakes(int made) {
            machineRunsAtFullSpeed();
            type.outputVisible = false;
            clicks.menu = new HashMap<>();
            clicks.now = () -> ticks;
            long[] fedAt = {-1};
            type.feedActions.clear();
            type.feedActions.add(new MachineTestDoubles.Scripted(1, () -> {
                fedAt[0] = ticks;
                if (made > 0) clicks.menu.merge(PLATE, made, Integer::sum);
            }));
            return fedAt;
        }

        TaskResult run(MachineRunInput input) {
            return finish(start(input));
        }

        MachineRunTask start(MachineRunInput input) {
            MachineRunTask task = new MachineRunTask(input, services);
            task.start(tick());
            return task;
        }

        TickResult step(MachineRunTask task) {
            return task.tick(tick());
        }

        TaskResult finish(MachineRunTask task) {
            for (int i = 0; i < 3000; i++) {
                if (step(task) instanceof TickResult.Finished finished) {
                    return finished.result();
                }
            }
            throw new AssertionError("三千刻都没做完");
        }

        TickContext tick() {
            long now = ++ticks;
            return new TickContext() {
                @Override public long gameTick() {
                    return now;
                }

                @Override public PlayerContext player() {
                    return null;
                }
            };
        }

        long ticks;
    }
}
