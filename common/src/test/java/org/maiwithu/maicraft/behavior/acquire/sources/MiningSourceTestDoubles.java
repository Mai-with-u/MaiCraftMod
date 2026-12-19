// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.sources;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.function.Predicate;

import net.minecraft.core.BlockPos;

import org.maiwithu.maicraft.behavior.acquire.cook.ReadsToolRequirements;
import org.maiwithu.maicraft.behavior.acquire.cook.ReadsWorkTools;
import org.maiwithu.maicraft.behavior.acquire.mining.CollectsBlocks;
import org.maiwithu.maicraft.behavior.acquire.mining.DigsStairsDown;
import org.maiwithu.maicraft.behavior.acquire.mining.MinableSpot;
import org.maiwithu.maicraft.behavior.acquire.mining.ScansMinables;
import org.maiwithu.maicraft.behavior.acquire.field.DropsFrom;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemNeeds;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceContext;
import org.maiwithu.maicraft.behavior.acquire.spi.WantedItem;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.behavior.acquire.StubTick;

/** 采掘来源测试（MiningSourceTest）的离线替身与搭台：现场、记需求的备料、可挖方块、挖的动作与工具规矩都从这里拿。 */
final class MiningSourceTestDoubles {

    static final SourceContext CONTEXT = SourceContext.unscoped(
            WorldPosition.here(0, 64, 0), Permissions.DEFAULT);

    /** 替身：记下递归进来的内部需求，动作当场做完。 */
    static final class CapturingNeeds implements ItemNeeds {
        final List<ItemRequest> asked = new ArrayList<>();

        @Override public Action actionFor(ItemRequest request, Permissions permissions) {
            asked.add(request);
            return new Action() {
                @Override public ActionStatus tick(TickContext context) {
                    return ActionStatus.done();
                }
                @Override public String describe() {
                    return "备" + request.wanted().describe();
                }
            };
        }
    }

    /** 替身：固定一批可挖的方块，或声明世界上根本没有方块直接掉它；buried 表示要的是埋在脚下的石头掉的；complete 表示扫完了。 */
    record FakeMinables(List<MinableSpot> spots, boolean anyDrops, boolean buried, boolean complete)
            implements ScansMinables {
        FakeMinables(List<MinableSpot> spots, boolean anyDrops) {
            this(spots, anyDrops, false, true);
        }
        FakeMinables(List<MinableSpot> spots, boolean anyDrops, boolean buried) {
            this(spots, anyDrops, buried, true);
        }
        @Override public boolean scanComplete() {
            return complete;
        }
        @Override public List<MinableSpot> minable(WantedItem wanted, DropsFrom dropsFrom, WorldPosition center, int radiusBlocks) {
            // 问做石制工具的料时只认掉圆石的格子：一片树林里看不见石头；问别的东西时掉圆石的格子不算它的来路。
            if ("minecraft:stone_tool_materials".equals(wanted.tagId())) {
                return spots.stream().filter(spot -> spot.droppedItem().equals("minecraft:cobblestone")).toList();
            }
            return spots.stream().filter(spot -> !spot.droppedItem().equals("minecraft:cobblestone")
                    || spot.droppedItem().equals(wanted.itemId())).toList();
        }
        @Override public boolean anyBlockDrops(WantedItem wanted, DropsFrom dropsFrom) {
            return anyDrops;
        }
        @Override public boolean buriedUnderfoot(WantedItem wanted) {
            return buried;
        }
        @Override public boolean dropsWanted(WantedItem wanted, DropsFrom dropsFrom, String blockTypeId) {
            return blockTypeId.equals("minecraft:stone");
        }
        // 粗铁是铁矿掉的，知道铁矿在哪几层生成：附近看不见时长程挖矿。远古残骸掉自己，在下界的那几层。
        @Override public Optional<String> depositOre(WantedItem wanted) {
            if ("minecraft:ancient_debris".equals(wanted.itemId())) return Optional.of("minecraft:ancient_debris");
            return "minecraft:raw_iron".equals(wanted.itemId()) ? Optional.of("minecraft:iron_ore") : Optional.empty();
        }
        // 连锁逐格核：64 层都是天然煤矿，只有 x=4 那格是搭出来的。
        @Override public Optional<String> minableAt(WantedItem wanted, DropsFrom dropsFrom, BlockPos pos) {
            return pos.getY() == 64 && pos.getX() != 4 ? Optional.of("minecraft:coal_ore") : Optional.empty();
        }
    }

    /** 替身：记下要往下挖几格、哪些方块算数，动作当场做完；长程挖矿记下往哪一层挖。 */
    static final class FakeStairs implements DigsStairsDown {
        int wantedCells;
        Predicate<String> yields;
        Tunnel tunnel;

        @Override public Optional<Action> tunnelToward(Tunnel tunnel, Permissions permissions) {
            this.tunnel = tunnel;
            return Optional.of(new Action() {
                @Override public ActionStatus tick(TickContext context) {
                    return ActionStatus.done();
                }
                @Override public String describe() {
                    return "长程挖矿";
                }
            });
        }

        @Override public Action digDown(Predicate<String> yields, int wantedCells,
                Permissions permissions) {
            this.yields = yields;
            this.wantedCells = wantedCells;
            return new Action() {
                @Override public ActionStatus tick(TickContext context) {
                    return ActionStatus.done();
                }
                @Override public String describe() {
                    return "往下挖楼梯";
                }
            };
        }
    }

    /** 替身：挖一格记一格，当场做完；接不上时返回 empty。 */
    static final class FakeDigs implements CollectsBlocks {
        final List<BlockPos> dug = new ArrayList<>();
        private boolean wired = true;

        FakeDigs wired(boolean wired) {
            this.wired = wired;
            return this;
        }

        @Override public Optional<Action> collect(BlockPos target, Permissions permissions) {
            return collectBatch(List.of(target), permissions);
        }

        /** 成批收：一批记一次，格子按先后记进 dug。 */
        final List<List<BlockPos>> batches = new ArrayList<>();

        /** 来源交来的连锁判断：连锁挖到的格能不能挖。 */
        Predicate<BlockPos> chainable;

        @Override public Optional<Action> collectBatch(List<BlockPos> cells, Permissions permissions,
                Predicate<BlockPos> chainable) {
            this.chainable = chainable;
            return collectBatch(cells, permissions);
        }

        @Override public Optional<Action> collectBatch(List<BlockPos> cells, Permissions permissions) {
            if (!wired) return Optional.empty();
            dug.addAll(cells);
            batches.add(List.copyOf(cells));
            return Optional.of(new Action() {
                @Override public ActionStatus tick(TickContext context) {
                    return ActionStatus.done();
                }
                @Override public String describe() {
                    return "收 " + cells.size() + " 格";
                }
            });
        }
    }

    /** 替身许可：矿石要铁镐，石头要木镐；带对了镐才算够格。 */
    static final class FakeTools implements ReadsToolRequirements {
        @Override public Optional<String> toolRequired(String blockType) {
            if (blockType.equals("minecraft:stone")) return Optional.of("minecraft:wooden_pickaxe");
            return blockType.endsWith("_ore") ? Optional.of("minecraft:iron_pickaxe") : Optional.empty();
        }
        @Override public boolean sufficient(String toolItemId, String blockType) {
            return blockType.equals("minecraft:stone") ? toolItemId.endsWith("_pickaxe")
                    : toolItemId.equals("minecraft:iron_pickaxe");
        }
    }

    static MinableSpot coalAt(int x, int z) {
        return new MinableSpot(new BlockPos(x, 64, z), "minecraft:coal_ore", "minecraft:coal");
    }

    static void runAll(Action action) {
        for (int tick = 1; tick <= 100; tick++) {
            if (!(action.tick(new StubTick(tick)) instanceof ActionStatus.Running)) return;
        }
        throw new AssertionError("一百刻还没做完");
    }

    /** 替身：附近看不见煤，只知道煤矿在哪几层；这一列的地表在 surfaceY。 */
    record CoalUnseen(int surfaceY) implements ScansMinables {
        @Override public List<MinableSpot> minable(WantedItem wanted, DropsFrom dropsFrom, WorldPosition center, int radiusBlocks) {
            return List.of();
        }
        @Override public boolean anyBlockDrops(WantedItem wanted, DropsFrom dropsFrom) {
            return true;
        }
        @Override public boolean scanComplete() {
            return true;
        }
        @Override public boolean buriedUnderfoot(WantedItem wanted) {
            return false;
        }
        @Override public boolean dropsWanted(WantedItem wanted, DropsFrom dropsFrom, String blockTypeId) {
            return blockTypeId.equals("minecraft:coal_ore");
        }
        @Override public Optional<String> depositOre(WantedItem wanted) {
            return Optional.of("minecraft:coal_ore");
        }
        @Override public OptionalInt surfaceY(WorldPosition feet) {
            return OptionalInt.of(surfaceY);
        }
    }

    /** 替身：一开始附近看不见铁矿，挖进通道以后看见一格。 */
    static final class SeenLater implements ScansMinables {
        List<MinableSpot> spots = List.of();
        @Override public List<MinableSpot> minable(WantedItem wanted, DropsFrom dropsFrom, WorldPosition center, int radiusBlocks) { return spots; }
        @Override public boolean anyBlockDrops(WantedItem wanted, DropsFrom dropsFrom) { return true; }
        @Override public boolean scanComplete() { return true; }
        @Override public boolean buriedUnderfoot(WantedItem wanted) { return false; }
        @Override public boolean dropsWanted(WantedItem wanted, DropsFrom dropsFrom, String blockTypeId) { return blockTypeId.equals("minecraft:iron_ore"); }
        @Override public Optional<String> depositOre(WantedItem wanted) { return Optional.of("minecraft:iron_ore"); }
    }

    /** 替身效率工具：成批砍原木该先备石斧；开局还要先徒手砍几根由 bootstrap 定。 */
    static ReadsWorkTools axeFirst(int bootstrap) {
        return new ReadsWorkTools() {
            @Override public Optional<String> toolFor(String blockTypeId, int work) {
                return blockTypeId.endsWith("_log") ? Optional.of("minecraft:stone_axe") : Optional.empty();
            }

            @Override public int headCount(String tool) {
                return 3;
            }

            @Override public int bootstrap(String blockTypeId) {
                return bootstrap;
            }
        };
    }

    static List<MinableSpot> tree(int height) {
        List<MinableSpot> logs = new ArrayList<>();
        for (int y = 0; y < height; y++) {
            logs.add(new MinableSpot(new BlockPos(0, 64 + y, 0), "minecraft:oak_log", "minecraft:oak_log"));
        }
        return logs;
    }
}
