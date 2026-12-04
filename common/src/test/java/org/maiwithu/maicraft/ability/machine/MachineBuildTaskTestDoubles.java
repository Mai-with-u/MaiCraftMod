// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.machine;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import org.maiwithu.maicraft.ability.machine.spi.InstallReport;
import org.maiwithu.maicraft.ability.machine.spi.MachineRole;
import org.maiwithu.maicraft.behavior.acquire.mining.DigsBlocks;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemNeeds;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.approach.ApproachTarget;
import org.maiwithu.maicraft.behavior.approach.BringsPlayerClose;
import org.maiwithu.maicraft.behavior.construction.Blueprint;
import org.maiwithu.maicraft.behavior.construction.ConstructionApi;
import org.maiwithu.maicraft.behavior.construction.ConstructionServices;
import org.maiwithu.maicraft.behavior.construction.PlacementConfirmation;
import org.maiwithu.maicraft.behavior.construction.PlacementPrediction;
import org.maiwithu.maicraft.behavior.construction.PlannedCell;
import org.maiwithu.maicraft.behavior.construction.ReadsBlocks;
import org.maiwithu.maicraft.behavior.construction.spi.PlacementRules;
import org.maiwithu.maicraft.behavior.interaction.InteractionResult;
import org.maiwithu.maicraft.behavior.permission.PermissionCheck;
import org.maiwithu.maicraft.behavior.recipe.GameRecipeTable;
import org.maiwithu.maicraft.behavior.recipe.RecipeLookup;
import org.maiwithu.maicraft.behavior.worldmemory.WorldMemory;
import org.maiwithu.maicraft.game.interaction.InteractionConfirmation;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.result.Change;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.storage.DocumentStore;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.kernel.task.TickResult;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 按机器蓝图施工任务测试（MachineBuildTaskTest）的离线替身与搭台：锚点与方块样例、蓝图、装段动作、现场替身与一套 Rig 都从这里拿。 */
final class MachineBuildTaskTestDoubles {

    static final String DIM = "minecraft:overworld";
    static final BlockPos ANCHOR = new BlockPos(100, 64, 100);
    static BlockState FURNACE;

    static {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        FURNACE = Blocks.FURNACE.defaultBlockState();
    }

    /** 一份最小蓝图：锚点上一格熔炉；参数按需要加部件、安装段与设置。 */
    static MachineBlueprint blueprint(MachineBlueprint.Part part, MachineBlueprint.Segment segment,
            MachineBlueprint.Setting setting) {
        return new MachineBlueprint(List.of(PlannedCell.block(new BlockPos(0, 0, 0), FURNACE, Set.of())),
                part == null ? List.of() : List.of(part),
                segment == null ? List.of() : List.of(segment),
                setting == null ? List.of() : List.of(setting),
                List.of());
    }

    static MachineBuildInput buildInput(MachineBlueprint merged, MachineArchive archive, String name) {
        return new MachineBuildInput(false, merged, new WorldPosition(ANCHOR.getX(), ANCHOR.getY(),
                ANCHOR.getZ(), DIM), name, archive, Permissions.DEFAULT, "测试施工");
    }

    /** 一刻失败的安装段动作替身。 */
    record FailingInstall(Problem problem) implements Action {
        @Override public ActionStatus tick(TickContext context) {
            return ActionStatus.failed(problem);
        }

        @Override public String describe() {
            return "装不上的安装段替身";
        }
    }

    /** 一刻失败、交得出附带变化的安装段动作替身。 */
    record ReportingInstall(Change change) implements Action, InstallReport {
        @Override public ActionStatus tick(TickContext context) {
            return ActionStatus.failed(Problem.of(Problem.Kind.STUCK, "第二下没连上"));
        }

        @Override public List<Change> changes() {
            return List.of(change);
        }

        @Override public String describe() {
            return "交得出附带变化的安装段替身";
        }
    }

    /** 一套离线替身：现场与施工引擎的接口全在一个假对象上，什么都能一刻做完。 */
    static final class FakeSite implements ConstructionApi.ReadsSite, ConstructionApi.PlansPlacement,
            ConstructionApi.Clicks, DigsBlocks, ItemNeeds, ConstructionApi.HoldsItem, ConstructionApi.Guards,
            ConstructionApi.Ledger, BringsPlayerClose {
        /** 与机器现场视图共用的同一张世界表：引擎放成什么，机器比对读到的就是什么。 */
        final Map<BlockPos, BlockState> world;
        final Map<String, Integer> carried = new HashMap<>();
        final List<BlockPos> temporaries = new ArrayList<>();
        final List<PlacementRules> rules = new ArrayList<>();
        boolean fail;
        /** 施工走近时交出的动作；没给就一刻走到。用来演"施工正走在半路"。 */
        Action approach;

        FakeSite(Map<BlockPos, BlockState> sharedWorld) {
            this.world = sharedWorld;
        }

        @Override public boolean loaded(BlockPos pos) { return true; }
        @Override public BlockState state(BlockPos pos) { return world.getOrDefault(pos, Blocks.AIR.defaultBlockState()); }
        @Override public String dimension() { return DIM; }
        @Override public BlockPos feet() { return ANCHOR.west(); }
        @Override public int carried(String itemId) { return carried.getOrDefault(itemId, 0); }
        @Override public boolean creative() { return false; }
        @Override public boolean unbreakable(BlockPos pos) { return false; }
        @Override public Optional<String> temporaryMaterial() { return Optional.of("minecraft:cobblestone"); }

        @Override public Optional<PlacementPrediction.Placement> predict(PlannedCell cell, BlockPos clicked, Direction face) {
            return Optional.of(new PlacementPrediction.Placement(clicked, face, cell.state()));
        }

        @Override public boolean requiresSneak(BlockPos clicked) { return false; }

        @Override public Click place(PlannedCell cell, PlacementPrediction.Placement placement, boolean sneak,
                PlacementConfirmation confirmation) {
            return click(() -> world.put(cell.pos(), placement.predicted()));
        }

        @Override public Click pour(PlannedCell cell, InteractionConfirmation confirmation) {
            return click(() -> world.put(cell.pos(), cell.state()));
        }

        @Override public Click scoop(BlockPos source, InteractionConfirmation confirmation) {
            return click(() -> world.put(source, Blocks.AIR.defaultBlockState()));
        }

        @Override public Click use(BlockPos block, InteractionConfirmation confirmation) {
            return click(() -> { });
        }

        private Click click(Runnable effect) {
            return new Click(immediate(effect), () -> InteractionResult.applied("替身确认"));
        }

        @Override public Optional<Action> dig(BlockPos target) {
            return Optional.of(immediate(() -> world.put(target, Blocks.AIR.defaultBlockState())));
        }

        @Override public Action actionFor(ItemRequest request, Permissions permissions) {
            if (fail) {
                return failing("附近找不到 " + request.wanted().itemId());
            }
            return immediate(() -> carried.merge(request.wanted().itemId(), request.count(), Integer::sum));
        }

        @Override public ConstructionApi.HoldPlan hold(String itemId) {
            return new ConstructionApi.HoldPlan.Ready();
        }

        /** 一步就报失败的动作。 */
        private Action failing(String why) {
            return new Action() {
                @Override public ActionStatus tick(TickContext context) {
                    return ActionStatus.failed(Problem.of(Problem.Kind.NOT_FOUND, why, null));
                }

                @Override public String describe() {
                    return "替身失败";
                }
            };
        }

        @Override public Optional<Problem> allows(PermissionCheck.WorldAction action, BlockPos pos, String blockType) {
            return Optional.empty();
        }

        @Override public void siteStarted(Blueprint blueprint) { }
        @Override public void temporaryPlaced(BlockPos pos, String blockType, String purpose) { temporaries.add(pos); }
        @Override public void temporaryRemoved(BlockPos pos) { temporaries.remove(pos); }
        @Override public List<BlockPos> temporaries() { return List.copyOf(temporaries); }
        @Override public Action toward(ApproachTarget target, Permissions permissions) {
            return approach != null ? approach : immediate(() -> { });
        }

        ConstructionServices services() {
            return new ConstructionServices(this, this, this, this, this, this, this, this, this, null, List.of(), rules);
        }
    }

    /** 一刻做完的动作。 */
    record Immediate(Runnable effect) implements Action {
        @Override public ActionStatus tick(TickContext context) {
            effect.run();
            return ActionStatus.done();
        }

        @Override public String describe() { return "替身动作"; }
    }

    static Immediate immediate(Runnable effect) {
        return new Immediate(effect);
    }

    /** 一套搭建好的环境：机器类型、现场视图、档案库、世界记忆与施工服务替身。 */
    static final class Rig {
        final MachineTestDoubles.FakeMachineType type =
                new MachineTestDoubles.FakeMachineType("test:press", "测试压机", MachineRole.PROCESSING,
                        state -> state.is(Blocks.FURNACE));
        final MachineTestDoubles.FakeWorld world = new MachineTestDoubles.FakeWorld();
        final MachineTestDoubles.FakeClicks clicks = new MachineTestDoubles.FakeClicks();
        final FakeSite site = new FakeSite(world.blocks);
        final DocumentStore documents;
        final MachineArchives archives;
        final WorldMemory memory;
        final MachineServices services;

        Rig(Path tempDir) {
            world.dimension = DIM;
            world.playerAt = ANCHOR.west();
            // 脚下一片实地：站位判断要站得稳、看得见。
            for (int x = ANCHOR.getX() - 3; x <= ANCHOR.getX() + 3; x++) {
                for (int z = ANCHOR.getZ() - 3; z <= ANCHOR.getZ() + 3; z++) {
                    world.blocks.put(new BlockPos(x, ANCHOR.getY() - 1, z), Blocks.STONE.defaultBlockState());
                }
            }
            documents = new DocumentStore(tempDir.resolve("state.sqlite"));
            archives = new MachineArchives(documents, "world1");
            memory = new WorldMemory(documents, "world1");
            services = new MachineServices(() -> null, world, List.of(type), List.of(),
                    new MachineTestDoubles.FakeArea(), new RecipeLookup(List.of(), new GameRecipeTable(Optional::empty)),
                    site, site, clicks, new MachineTestDoubles.FakeSeen(), new MachineTestDoubles.FakePlaces());
        }

        /** 推进建机器直到那一下开始做；途中收场说明没走到那一步。 */
        MachineBuildTask runUntilBusy(MachineBuildInput input, MachineTestDoubles.Held held) {
            MachineBuildTask task = new MachineBuildTask(input, services, archives, memory,
                    permissions -> site.services());
            task.start(tick());
            for (int i = 0; i < 400 && held.ticks == 0; i++) {
                assertFalse(task.tick(tick()) instanceof TickResult.Finished, "建机器没走到那一下就收场了");
            }
            assertTrue(held.ticks > 0, "走到了那一下");
            return task;
        }

        TaskResult run(MachineBuildInput input) {
            MachineBuildTask task = new MachineBuildTask(input, services, archives, memory,
                    permissions -> site.services());
            task.start(tick());
            for (long i = 0; i < 20000; i++) {
                if (task.tick(tick()) instanceof TickResult.Finished finished) {
                    return finished.result();
                }
            }
            throw new AssertionError("两万刻都没做完");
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

        private long ticks;
    }
}
