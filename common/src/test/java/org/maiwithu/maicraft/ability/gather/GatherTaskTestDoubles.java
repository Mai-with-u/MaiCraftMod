// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.gather;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;

import net.minecraft.core.BlockPos;

import org.maiwithu.maicraft.behavior.acquire.mining.DigsBlocks;
import org.maiwithu.maicraft.behavior.acquire.mining.TellsToolUse;
import org.maiwithu.maicraft.behavior.acquire.cook.ReadsToolRequirements;
import org.maiwithu.maicraft.behavior.acquire.field.ReplantsCrops;
import org.maiwithu.maicraft.behavior.interaction.HitsItemFrames;
import org.maiwithu.maicraft.behavior.inventory.drops.PicksUpDrops;
import org.maiwithu.maicraft.game.interaction.DigToolUse;
import org.maiwithu.maicraft.game.player.BackpackStack;
import org.maiwithu.maicraft.game.player.BackpackView;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TaskRecords;
import org.maiwithu.maicraft.kernel.task.TickContext;

/** 采集任务测试（GatherTaskTest）的离线替身：背包、现场、挖与捡、工具门槛、补种、展示框。 */
class GatherTaskTestDoubles {

    /** 替身：背包是可改的格子表。 */
    static final class FakeBackpack implements BackpackView {
        final List<BackpackStack> stacks = new ArrayList<>();

        @Override public List<BackpackStack> stacks() {
            return List.copyOf(stacks);
        }

        @Override public int usedSlots() {
            return stacks.size();
        }

        @Override public int totalSlots() {
            return 36;
        }

        void add(String itemId, int count) {
            stacks.add(new BackpackStack(itemId, count, 64, false, false, false, false));
        }
    }

    /** 替身：现场摆死——一格是什么、熟没熟；柱列顶面给固定值。 */
    record FakeWorld(String blockType, boolean mature) implements ReadsSpot {
        @Override public Optional<String> blockTypeAt(WorldPosition at) {
            return Optional.ofNullable(blockType);
        }

        @Override public boolean isCrop(String type) {
            return type.equals("minecraft:wheat");
        }

        @Override public boolean matureCrop(WorldPosition at, String type) {
            return mature;
        }

        @Override public OptionalInt surfaceY(int x, int z) {
            return OptionalInt.of(64);
        }
    }

    /** 替身：靠近一步就算到；挖一格记一笔，做完时按设定往背包里放掉落；个别场景可覆盖挖的动作。 */
    static class FakeActions implements ApproachesTargets, DigsBlocks, PicksUpDrops {
        final FakeBackpack backpack;
        final String dropItem;
        final int dropCount;
        final List<String> log = new ArrayList<>();
        boolean digsWired = true;
        /** 挖这一格用了什么工具：设了就让挖的那一步说出来，用来核对工具现场有没有记进结果。 */
        List<DigToolUse> dugWith = List.of();

        FakeActions(FakeBackpack backpack, String dropItem, int dropCount) {
            this.backpack = backpack;
            this.dropItem = dropItem;
            this.dropCount = dropCount;
        }

        @Override public Action toward(BlockPos target, Permissions permissions, TaskRecords records) {
            return simple("走近 " + target, "走近");
        }

        @Override public Set<Integer> nearby() {
            return Set.of();
        }

        @Override public Action pickUpNewSince(Set<Integer> before) {
            log.add("捡");
            return simple("捡掉落物", "捡");
        }

        @Override public Optional<Action> dig(BlockPos target) {
            if (!digsWired) return Optional.empty();
            log.add("挖 " + target);
            return Optional.of(new TellsToolUse() {
                @Override public List<DigToolUse> toolUses() {
                    return dugWith;
                }

                @Override public ActionStatus tick(TickContext context) {
                    log.add("挖");
                    backpack.add(dropItem, dropCount);
                    return ActionStatus.done();
                }

                @Override public String describe() {
                    return "挖一格";
                }
            });
        }

        private Action simple(String describe, String what) {
            return new Action() {
                @Override public ActionStatus tick(TickContext context) {
                    log.add(what);
                    if (what.equals("挖")) {
                        backpack.add(dropItem, dropCount);
                    }
                    return ActionStatus.done();
                }

                @Override public String describe() {
                    return describe;
                }
            };
        }
    }

    /** 替身：挖任何方块都要一把铁镐；用于核对工具门槛。 */
    record IronPickRequired() implements ReadsToolRequirements {
        @Override public Optional<String> toolRequired(String blockTypeId) {
            return blockTypeId.equals("minecraft:stone") ? Optional.of("#minecraft:iron_tool") : Optional.empty();
        }

        @Override public boolean sufficient(String toolItemId, String blockTypeId) {
            return toolItemId.equals("minecraft:iron_pickaxe");
        }
    }

    /** 替身：什么工具都够格——不需要工具门槛的场景用。 */
    record NoToolsNeeded() implements ReadsToolRequirements {
        @Override public Optional<String> toolRequired(String blockTypeId) {
            return Optional.empty();
        }

        @Override public boolean sufficient(String toolItemId, String blockTypeId) {
            return true;
        }
    }

    /** 替身：补种记一笔，照常做完；失败时以问题收场。 */
    static final class FakeReplants implements ReplantsCrops {
        boolean fail;

        @Override public Optional<Action> replant(BlockPos harvestedSpot, String cropType) {
            return Optional.of(new Action() {
                @Override public ActionStatus tick(TickContext context) {
                    log = fail ? "补种失败" : "补种了";
                    return fail
                            ? ActionStatus.failed(Problem.of(Problem.Kind.REFUSED_BY_GAME, "种子没了"))
                            : ActionStatus.done();
                }

                @Override public String describe() {
                    return "补种";
                }
            });
        }

        String log;
    }

    /** 展示框替身：框里放着什么，打一下成不成；打成了框里就空了。 */
    static final class FakeFrames implements HitsItemFrames {
        String inside;
        boolean hitWorks = true;
        int hits;

        FakeFrames(String inside) {
            this.inside = inside;
        }

        @Override public Optional<String> contents(int frame) {
            return Optional.ofNullable(inside);
        }

        @Override public Action approach(int frame, Permissions permissions) {
            return done("走到展示框跟前");
        }

        @Override public Action hit(int frame) {
            hits++;
            return new Action() {
                @Override public ActionStatus tick(TickContext context) {
                    if (!hitWorks) {
                        return ActionStatus.failed(Problem.of(Problem.Kind.REFUSED_BY_GAME, "攻击没得到游戏确认"));
                    }
                    inside = "";
                    return ActionStatus.done();
                }

                @Override public String describe() {
                    return "打一下展示框";
                }
            };
        }

        private static Action done(String describe) {
            return new Action() {
                @Override public ActionStatus tick(TickContext context) {
                    return ActionStatus.done();
                }

                @Override public String describe() {
                    return describe;
                }
            };
        }
    }
}
