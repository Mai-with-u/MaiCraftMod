// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.mining;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;

import org.maiwithu.maicraft.behavior.interaction.spi.BreakAccelerator;
import org.maiwithu.maicraft.behavior.inventory.drops.PicksUpDrops;
import org.maiwithu.maicraft.game.interaction.DigToolUse;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.result.Change;
import org.maiwithu.maicraft.kernel.task.TaskRecords;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;

/** 下挖楼梯测试（ClientStairsDownTest）的离线替身与搭台：替身世界、挖与捡、记账、一刻动作都从这里拿。 */
class ClientStairsDownTestDoubles {

    record Tick(long gameTick) implements TickContext {
        @Override public PlayerContext player() {
            return null;
        }
    }

    /** 替身世界：地面在 64 层，61–63 层是土，60 层往下是石头；个别格子可以另摆。 */
    static final class World implements ClientStairsDown.Site {
        final Map<BlockPos, String> placed = new HashMap<>();
        BlockPos feet = new BlockPos(0, 64, 0);
        Direction facing = Direction.NORTH;
        final List<BlockPos> walkedTo = new ArrayList<>();
        /** 身上能垫的废料；默认没有。 */
        List<String> fillers = List.of();
        /** 旁边有没有能对着垫的实地；没有时垫不了。 */
        boolean placeable = true;
        /** 垫过哪几格。 */
        final List<BlockPos> filledAt = new ArrayList<>();

        String type(BlockPos cell) {
            String set = placed.get(cell);
            if (set != null) return set;
            if (cell.getY() >= 64) return "minecraft:air";
            return cell.getY() >= 61 ? "minecraft:dirt" : "minecraft:stone";
        }

        @Override public Optional<BlockPos> feet(TickContext context) {
            return Optional.of(feet);
        }
        @Override public boolean onGround(TickContext context) {
            return true;
        }
        @Override public Direction facing(TickContext context) {
            return facing;
        }
        @Override public ClientStairsDown.Ground ground(TickContext context, BlockPos cell) {
            return switch (type(cell)) {
                case "minecraft:air" -> ClientStairsDown.Ground.OPEN;
                case "minecraft:water", "minecraft:lava" -> ClientStairsDown.Ground.FLUID;
                case "minecraft:bedrock" -> ClientStairsDown.Ground.UNBREAKABLE;
                case "minecraft:crafting_table" -> ClientStairsDown.Ground.FACILITY;
                default -> ClientStairsDown.Ground.DIGGABLE;
            };
        }
        @Override public String blockType(TickContext context, BlockPos cell) {
            return type(cell);
        }
        @Override public String dimension(TickContext context) {
            return "minecraft:overworld";
        }
        // 岩浆块站上去烫脚：生产实现问通行判断，替身按方块名认。
        @Override public boolean hurtsToStandOn(TickContext context, BlockPos cell) {
            return type(cell).equals("minecraft:magma_block");
        }
        @Override public List<String> fillers(TickContext context) {
            return fillers;
        }
        @Override public Optional<Action> placeFiller(TickContext context, BlockPos cell, String filler) {
            if (!placeable) return Optional.empty();
            return Optional.of(done("垫一块", () -> {
                filledAt.add(cell);
                placed.put(cell, filler);
            }));
        }
        /** 下一次走下一级照这段脚本演（跳在半空、落地）；为 null 时一刻走到。 */
        Action nextStep;

        @Override public Action stepTo(BlockPos target) {
            if (nextStep != null) {
                Action step = nextStep;
                nextStep = null;
                return step;
            }
            return done("走下一级", () -> {
                walkedTo.add(target);
                feet = target;
            });
        }
    }

    /** 替身：挖一格当场挖成空气，按先后记下挖了哪些格、挖掉的是什么。 */
    static final class Digs implements DigsBlocks {
        final World world;
        final List<BlockPos> dug = new ArrayList<>();
        final List<String> types = new ArrayList<>();

        Digs(World world) {
            this.world = world;
        }

        @Override public Optional<Action> dig(BlockPos target) {
            return Optional.of(done("挖一格", () -> {
                dug.add(target);
                types.add(world.type(target));
                world.placed.put(target, "minecraft:air");
            }));
        }

        /** 装了连锁挖时才连锁；记下每次连锁的形状、命中面和挖掉了几格。 */
        boolean chaining;
        String forcedChainRefusal;
        int chainAttempts;
        int skippedChainDigs;
        final List<String> chains = new ArrayList<>();

        @Override public Optional<Action> digSkippingChain(BlockPos target, ToolPrep prep, String skippedReason) {
            skippedChainDigs++;
            return dig(target);
        }

        @Override public Optional<Action> digChained(BlockPos trigger, Direction face,
                BreakAccelerator.ChainShape shape, Predicate<BlockPos> mayBreak) {
            if (!chaining) return dig(trigger);
            chainAttempts++;
            if (forcedChainRefusal != null) {
                String why = forcedChainRefusal;
                return Optional.of(new TellsToolUse() {
                    @Override public ActionStatus tick(TickContext context) {
                        dug.add(trigger);
                        types.add(world.type(trigger));
                        world.placed.put(trigger, "minecraft:air");
                        return ActionStatus.done();
                    }
                    @Override public String notChainedReason() { return why; }
                    @Override public List<DigToolUse> toolUses() { return List.of(); }
                    @Override public String describe() { return "拒连单挖"; }
                });
            }
            boolean down = shape == BreakAccelerator.ChainShape.DOWNWARD_LINE;
            Direction heading = face.getAxis().isVertical() ? world.facing : face.getOpposite();
            List<BlockPos> line = new ArrayList<>();
            for (int k = 0; k < 64; k++) {
                BlockPos cell = trigger.relative(heading, k).below(down ? k : 0);
                if (world.type(cell).equals("minecraft:air")) break;
                line.add(cell);
            }
            if (line.size() < 2 || !line.stream().allMatch(mayBreak)) return dig(trigger);
            return Optional.of(done("连锁挖", () -> {
                chains.add(shape + " " + face + " " + line.size());
                for (BlockPos cell : line) {
                    dug.add(cell);
                    types.add(world.type(cell));
                    world.placed.put(cell, "minecraft:air");
                }
            }));
        }
    }

    static final class Drops implements PicksUpDrops {
        @Override public Set<Integer> nearby() {
            return Set.of();
        }
        @Override public Action pickUpNewSince(Set<Integer> before) {
            return done("捡起来", () -> {});
        }
    }

    static Action done(String what, Runnable effect) {
        return new Action() {
            @Override public ActionStatus tick(TickContext context) {
                effect.run();
                return ActionStatus.done();
            }
            @Override public String describe() {
                return what;
            }
        };
    }

    /** 记账替身：收下动作报上来的变化。 */
    static final class ChangeLog implements TaskRecords {
        final List<Change> changes = new ArrayList<>();

        @Override public void change(Change change) {
            changes.add(change);
        }
        @Override public void unconfirmed(Change change) {
            changes.add(change);
        }
        @Override public void attempt(String tried, String whatHappened) {}
    }
}
