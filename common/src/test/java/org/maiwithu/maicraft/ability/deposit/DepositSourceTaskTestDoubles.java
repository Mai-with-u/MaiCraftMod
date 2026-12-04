// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.deposit;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import org.maiwithu.maicraft.behavior.acquire.sources.ContainerBatchTakes;
import org.maiwithu.maicraft.behavior.acquire.sources.MenuContainerTakes;
import org.maiwithu.maicraft.behavior.inventory.ItemsToKeep;
import org.maiwithu.maicraft.behavior.inventory.containers.ContainerChooser;
import org.maiwithu.maicraft.behavior.inventory.containers.RareLootNotice;
import org.maiwithu.maicraft.behavior.inventory.containers.SpotsContainers;
import org.maiwithu.maicraft.behavior.inventory.containers.StoresInContainer;
import org.maiwithu.maicraft.behavior.inventory.spi.NetworkStorage;
import org.maiwithu.maicraft.behavior.menu.MenuChannel;
import org.maiwithu.maicraft.behavior.menu.MenuContent;
import org.maiwithu.maicraft.behavior.menu.MenuOpening;
import org.maiwithu.maicraft.behavior.menu.MenuSlots;
import org.maiwithu.maicraft.behavior.menu.OpenedMenu;
import org.maiwithu.maicraft.behavior.menu.SlotSnapshot;
import org.maiwithu.maicraft.behavior.permission.OthersThingsNotice;
import org.maiwithu.maicraft.behavior.permission.OthersThingsTouched;
import org.maiwithu.maicraft.behavior.permission.Protection;
import org.maiwithu.maicraft.behavior.permission.ReadsBlockOwnership;
import org.maiwithu.maicraft.behavior.permission.ReadsOwnHome;
import org.maiwithu.maicraft.behavior.permission.SeesVillagers;
import org.maiwithu.maicraft.behavior.worldmemory.WorldMemory;
import org.maiwithu.maicraft.game.player.BackpackStack;
import org.maiwithu.maicraft.game.player.BackpackView;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.event.EventFacts;
import org.maiwithu.maicraft.kernel.event.TaskEvent;
import org.maiwithu.maicraft.kernel.event.TaskEventSink;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.result.Change;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.storage.DocumentStore;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TaskRecords;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.kernel.task.TickResult;

/** 转存来源测试（DepositSourceTaskTest）的离线替身与搭台：背包、双向替身箱子、网络存储与别人容器通报都从这里拿。 */
class DepositSourceTaskTestDoubles {

    static final String DIRT = "minecraft:dirt";
    static final String SAND = "minecraft:sand";
    static final String STONE = "minecraft:stone";
    static final String COBBLE = "minecraft:cobblestone";
    static final String OAK_LOG = "minecraft:oak_log";
    static final String STICK = "minecraft:stick";
    static final String PICKAXE = "minecraft:iron_pickaxe";
    static final String SWORD = "minecraft:iron_sword";
    static final String BREAD = "minecraft:bread";

    static ItemStack stack(String id, int count) {
        return new ItemStack(BuiltInRegistries.ITEM.get(ResourceLocation.parse(id)), count);
    }

    /** 离线网络存储替身：把待存批次从角色背包扣掉并记入网络存货账本。 */
    static final class FakeNetwork implements NetworkStorage {
        private final SourceRig rig;
        boolean wireless;
        final List<String> used = new ArrayList<>();
        final Map<String, Integer> stored = new LinkedHashMap<>();

        FakeNetwork(SourceRig rig) {
            this.rig = rig;
        }

        @Override public boolean reachable(TerminalSearch search) {
            return wireless;
        }

        @Override public TerminalPick store(List<BackpackStack> stacks, String purpose, TerminalSearch search,
                TaskRecords records) {
            if (!wireless) {
                return new TerminalPick.NotFound("没有可用的 ME 终端");
            }
            return new TerminalPick.Chosen(new Action() {
                @Override public ActionStatus tick(TickContext context) {
                    used.add("无线终端");
                    for (BackpackStack item : stacks) {
                        int moved = Math.min(item.count(), rig.carried(item.itemId()));
                        rig.takeFromPlayer(item.itemId(), moved);
                        stored.merge(item.itemId(), moved, Integer::sum);
                        records.change(new Change(Change.Kind.ITEM_STORED, item.itemId(), moved,
                                purpose + "：存进了网络"));
                    }
                    return ActionStatus.done();
                }

                @Override public String describe() {
                    return "替身存进网络";
                }
            });
        }
    }

    /** 离线测试台：包含角色 36 格背包、支持双向搬运的箱子、世界记忆与别人容器通报收集。 */
    static final class SourceRig {
        final List<ItemStack> player = new ArrayList<>();
        final Map<WorldPosition, BidirectionalChest> chests = new LinkedHashMap<>();
        final Map<String, WorldPosition> landmarks = new HashMap<>();
        final List<WorldPosition> openedPositions = new ArrayList<>();
        final List<OthersThingsTouched> touchedEvents = new ArrayList<>();
        final WorldMemory memory;
        int opens;
        NetworkStorage network;
        ItemStack offhand = ItemStack.EMPTY;
        String foreignOwnerUuid;
        String foreignOwnerName;
        private long tick;

        SourceRig(Path tempDir) {
            for (int i = 0; i < 36; i++) {
                player.add(ItemStack.EMPTY);
            }
            this.memory = new WorldMemory(new DocumentStore(tempDir.resolve("deposit-source.sqlite")), "w".repeat(64));
        }

        SourceRig carry(String id, int count) {
            player.set(player.indexOf(ItemStack.EMPTY), stack(id, count));
            return this;
        }

        void takeFromPlayer(String id, int amount) {
            for (int i = 0; i < player.size() && amount > 0; i++) {
                ItemStack current = player.get(i);
                if (current.isEmpty() || !itemIdOf(current).equals(id)) continue;
                int delta = Math.min(amount, current.getCount());
                current.shrink(delta);
                amount -= delta;
                if (current.isEmpty()) player.set(i, ItemStack.EMPTY);
            }
        }

        int carried(String id) {
            return player.stream()
                    .filter(item -> !item.isEmpty() && itemIdOf(item).equals(id))
                    .mapToInt(ItemStack::getCount)
                    .sum();
        }

        BidirectionalChest chest(WorldPosition at, String blockTypeId, boolean ownedByOther) {
            BidirectionalChest chest = new BidirectionalChest(this, at, blockTypeId, ownedByOther);
            chests.put(at, chest);
            return chest;
        }

        DepositServices services() {
            SpotsContainers spots = new SpotsContainers() {
                @Override public List<ContainerChooser.Candidate> around(BlockPos center, int radius) {
                    return chests.values().stream()
                            .filter(c -> Math.sqrt(new BlockPos(c.at.x(), c.at.y(), c.at.z()).distSqr(center)) <= radius)
                            .map(c -> c.candidate(center))
                            .toList();
                }

                @Override public boolean scanComplete() {
                    return true;
                }

                @Override public Optional<ContainerChooser.Candidate> at(WorldPosition position) {
                    return Optional.ofNullable(chests.get(position))
                            .map(c -> c.candidate(new BlockPos(position.x(), position.y(), position.z())));
                }
            };
            DepositSeams.FindsPlaces places = new DepositSeams.FindsPlaces() {
                @Override public Optional<WorldPosition> seen(String seenId) { return Optional.empty(); }
                @Override public Optional<WorldPosition> landmark(String name) {
                    return Optional.ofNullable(landmarks.get(name));
                }
                @Override public BlockPos feet() { return BlockPos.ZERO; }
            };
            OthersThingsNotice notice = buildOthersNotice();
            StoresInContainer.Parts storing = new StoresInContainer.Parts((at, permissions) -> {
                opens++;
                WorldPosition pos = WorldPosition.here(at.getX(), at.getY(), at.getZ());
                openedPositions.add(pos);
                return new ImmediateOpening(chests.get(pos));
            }, memory, notice);
            // 来源取货走真的行为层开箱搬货：打开动作换成这里那只替身箱子，别的（取货一轮、结算、通报）都是真的。
            ContainerBatchTakes takes = new MenuContainerTakes(
                    itemId -> itemId.equals(OAK_LOG) ? Set.of("minecraft:logs") : Set.of(),
                    memory, () -> null,
                    (at, permissions) -> {
                        opens++;
                        WorldPosition pos = WorldPosition.here(at.getX(), at.getY(), at.getZ());
                        openedPositions.add(pos);
                        return new ImmediateOpening(chests.get(pos));
                    },
                    at -> false,
                    notice, RareLootNotice.NONE);
            DepositSeams.ClearsOffhand offhandSeam = new DepositSeams.ClearsOffhand() {
                @Override public Optional<BackpackStack> held() {
                    return offhand.isEmpty() ? Optional.empty() : Optional.of(toBackpackStack(offhand));
                }

                @Override public Optional<Action> intoBackpack() {
                    return Optional.of(new Action() {
                        @Override public ActionStatus tick(TickContext context) {
                            player.set(player.indexOf(ItemStack.EMPTY), offhand);
                            offhand = ItemStack.EMPTY;
                            return ActionStatus.done();
                        }

                        @Override public String describe() {
                            return "副手收回背包";
                        }
                    });
                }
            };
            return new DepositServices(
                    spots, storing, places, null,
                    itemId -> itemId.equals(OAK_LOG) ? Set.of("minecraft:logs") : Set.of(),
                    () -> Optional.ofNullable(network), offhandSeam, ItemsToKeep.NOTHING, null, takes);
        }

        private OthersThingsNotice buildOthersNotice() {
            if (foreignOwnerUuid == null) {
                return OthersThingsNotice.NONE;
            }
            Protection protection = new Protection(
                    (dim, x, y, z) -> Optional.of(new ReadsBlockOwnership.PlacedBy(foreignOwnerUuid)),
                    memory,
                    name -> Optional.empty(),
                    "00000000-0000-0000-0000-000000000001",
                    SeesVillagers.NOBODY,
                    ReadsOwnHome.NOWHERE,
                    uuid -> foreignOwnerName);
            TaskEventSink sink = new TaskEventSink() {
                @Override public void publish(TaskEvent.Kind kind, String message) {}

                @Override public void publish(TaskEvent.Kind kind, String message, EventFacts facts) {
                    if (facts instanceof OthersThingsTouched touched) {
                        touchedEvents.add(touched);
                    }
                }
            };
            return new OthersThingsNotice(protection, id -> false, sink);
        }

        BackpackView backpack() {
            return new BackpackView() {
                @Override public List<BackpackStack> stacks() {
                    List<BackpackStack> out = new ArrayList<>();
                    for (ItemStack item : player) {
                        if (!item.isEmpty()) out.add(toBackpackStack(item));
                    }
                    return out;
                }

                @Override public int usedSlots() { return stacks().size(); }
                @Override public int totalSlots() { return 36; }
            };
        }

        TaskResult run(DepositInput input) {
            DepositTask task = new DepositTask(input, services(), backpack());
            task.start(tick());
            for (int i = 0; i < 1200; i++) {
                if (task.tick(tick()) instanceof TickResult.Finished finished) {
                    return finished.result();
                }
            }
            throw new AssertionError("任务超时未结束：" + task.describe());
        }

        TickContext tick() {
            long now = ++tick;
            return new TickContext() {
                @Override public long gameTick() { return now; }
                @Override public PlayerContext player() { return null; }
            };
        }

        private static BackpackStack toBackpackStack(ItemStack item) {
            String id = itemIdOf(item);
            return new BackpackStack(id, item.getCount(), item.getMaxStackSize(),
                    id.endsWith("_pickaxe") || id.endsWith("_sword"), id.equals(BREAD), false, id.equals(COBBLE));
        }

        private static String itemIdOf(ItemStack item) {
            return BuiltInRegistries.ITEM.getKey(item.getItem()).toString();
        }
    }

    /** 支持双向快速移动与拆堆点击的 27 格替身容器：既能当来源箱搬出，也能当目标箱存入。 */
    static final class BidirectionalChest implements OpenedMenu {
        private final SourceRig rig;
        final WorldPosition at;
        private final String blockTypeId;
        private final boolean ownedByOther;
        final List<ItemStack> slots = new ArrayList<>();
        ItemStack cursor = ItemStack.EMPTY;
        boolean open;

        BidirectionalChest(SourceRig rig, WorldPosition at, String blockTypeId, boolean ownedByOther) {
            this.rig = rig;
            this.at = at;
            this.blockTypeId = blockTypeId;
            this.ownedByOther = ownedByOther;
            for (int i = 0; i < 27; i++) {
                slots.add(ItemStack.EMPTY);
            }
        }

        void put(int slotIndex, String itemId, int count) {
            slots.set(slotIndex, stack(itemId, count));
        }

        void fill(String itemId) {
            for (int i = 0; i < slots.size(); i++) {
                slots.set(i, stack(itemId, 64));
            }
        }

        int total(String itemId) {
            return slots.stream()
                    .filter(s -> !s.isEmpty() && BuiltInRegistries.ITEM.getKey(s.getItem()).toString().equals(itemId))
                    .mapToInt(ItemStack::getCount)
                    .sum();
        }

        int totalAll() {
            return slots.stream().filter(s -> !s.isEmpty()).mapToInt(ItemStack::getCount).sum();
        }

        ContainerChooser.Candidate candidate(BlockPos from) {
            double dist = Math.sqrt(new BlockPos(at.x(), at.y(), at.z()).distSqr(from));
            boolean free = slots.stream().anyMatch(ItemStack::isEmpty);
            return new ContainerChooser.Candidate(
                    "容器" + at.x(), blockTypeId, at, null, free, dist,
                    ownedByOther, true, ContainerChooser.Lid.CLEAR, false);
        }

        @Override public Optional<MenuContent.Reading> reading() {
            if (!open) return Optional.empty();
            List<Integer> playerIds = new ArrayList<>();
            List<Integer> playerIndices = new ArrayList<>();
            List<SlotSnapshot> playerSnapshots = new ArrayList<>();
            for (int i = 0; i < 36; i++) {
                playerIds.add(i);
                playerIndices.add(i);
                ItemStack p = rig.player.get(i);
                playerSnapshots.add(p.isEmpty() ? SlotSnapshot.empty() : SlotSnapshot.of(p.copy()));
            }
            List<Integer> chestIds = new ArrayList<>();
            List<SlotSnapshot> chestSnapshots = new ArrayList<>();
            for (int i = 0; i < slots.size(); i++) {
                chestIds.add(36 + i);
                ItemStack c = slots.get(i);
                chestSnapshots.add(c.isEmpty() ? SlotSnapshot.empty() : SlotSnapshot.of(c.copy()));
            }
            return Optional.of(new MenuContent.Reading(
                    CHANNEL, SLOTS, chestIds, playerIds, playerIndices, chestSnapshots, playerSnapshots));
        }

        @Override public boolean busy() { return false; }
        @Override public boolean cursorEmpty() { return cursor.isEmpty(); }
        @Override public SlotSnapshot cursor() {
            return cursor.isEmpty() ? SlotSnapshot.empty() : SlotSnapshot.of(cursor);
        }

        @Override public boolean quickMove(int slotId) {
            if (slotId < 36) {
                moveInto(rig.player, slotId, slots);
            } else {
                moveInto(slots, slotId - 36, rig.player);
            }
            return true;
        }

        private static void moveInto(List<ItemStack> fromSide, int fromIndex, List<ItemStack> toSide) {
            ItemStack moving = fromSide.get(fromIndex);
            if (moving.isEmpty()) return;
            for (ItemStack dest : toSide) {
                if (!dest.isEmpty() && ItemStack.isSameItemSameComponents(dest, moving)) {
                    int room = dest.getMaxStackSize() - dest.getCount();
                    int moved = Math.min(room, moving.getCount());
                    dest.grow(moved);
                    moving.shrink(moved);
                }
            }
            for (int i = 0; i < toSide.size() && !moving.isEmpty(); i++) {
                if (toSide.get(i).isEmpty()) {
                    toSide.set(i, moving.copy());
                    moving.setCount(0);
                }
            }
            if (moving.isEmpty()) {
                fromSide.set(fromIndex, ItemStack.EMPTY);
            }
        }

        @Override public boolean click(int slotId, int button) {
            List<ItemStack> side = slotId < 36 ? rig.player : slots;
            int index = slotId < 36 ? slotId : slotId - 36;
            ItemStack slot = side.get(index);
            if (cursor.isEmpty()) {
                int take = button == 0 ? slot.getCount() : (slot.getCount() + 1) / 2;
                cursor = slot.split(take);
                if (slot.isEmpty()) side.set(index, ItemStack.EMPTY);
                return true;
            }
            int give = button == 0 ? cursor.getCount() : 1;
            if (slot.isEmpty()) {
                side.set(index, cursor.split(give));
            } else if (ItemStack.isSameItemSameComponents(slot, cursor)) {
                int moved = Math.min(give, slot.getMaxStackSize() - slot.getCount());
                slot.grow(moved);
                cursor.shrink(moved);
            }
            if (cursor.isEmpty()) cursor = ItemStack.EMPTY;
            return true;
        }

        @Override public void noteCursorTakenFrom(int slotId) {}

        @Override public Action closing() {
            return new Action() {
                @Override public ActionStatus tick(TickContext context) {
                    open = false;
                    return ActionStatus.done();
                }

                @Override public String describe() {
                    return "关上替身容器";
                }
            };
        }

        @Override public void abandon() {
            open = false;
        }
    }

    record ImmediateOpening(BidirectionalChest chest) implements MenuOpening {
        @Override public Optional<OpenedMenu> opened() {
            return chest != null && chest.open ? Optional.of(chest) : Optional.empty();
        }

        @Override public ActionStatus tick(TickContext context) {
            if (chest == null) {
                return ActionStatus.failed(Problem.of(Problem.Kind.NOT_FOUND, "那一格没有容器", null));
            }
            chest.open = true;
            return ActionStatus.done();
        }

        @Override public String describe() {
            return "打开替身容器";
        }
    }

    static final MenuChannel CHANNEL = new MenuChannel() {
        @Override public boolean stillOpen() { return true; }
        @Override public boolean cursorCarrying() { return false; }
        @Override public SlotSnapshot cursor() { return SlotSnapshot.empty(); }
        @Override public boolean click(int slot, int button) { return true; }
        @Override public boolean quickMove(int slot) { return true; }
        @Override public boolean selectTradeOffer(int offerIndex) { return true; }
        @Override public void requestClose() {}
    };

    static final MenuSlots SLOTS = new MenuSlots() {
        @Override public String menuTypeId() { return "minecraft:generic_9x3"; }
        @Override public int slotCount() { return 63; }
        @Override public boolean playerBacked(int slot) { return slot < 36; }
        @Override public int playerInventoryIndex(int slot) { return slot; }
    };
}
