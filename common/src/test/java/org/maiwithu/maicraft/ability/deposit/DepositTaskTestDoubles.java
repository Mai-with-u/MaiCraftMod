// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.deposit;

import org.maiwithu.maicraft.behavior.inventory.containers.BucketInput;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

import org.maiwithu.maicraft.behavior.inventory.ItemsToKeep;
import org.maiwithu.maicraft.behavior.inventory.containers.ContainerChooser;
import org.maiwithu.maicraft.behavior.inventory.containers.SpotsContainers;
import org.maiwithu.maicraft.behavior.inventory.containers.StoresInContainer;
import org.maiwithu.maicraft.behavior.inventory.spi.NetworkStorage;
import org.maiwithu.maicraft.behavior.menu.MenuChannel;
import org.maiwithu.maicraft.behavior.menu.MenuContent;
import org.maiwithu.maicraft.behavior.menu.MenuOpening;
import org.maiwithu.maicraft.behavior.menu.MenuSlots;
import org.maiwithu.maicraft.behavior.menu.OpenedMenu;
import org.maiwithu.maicraft.behavior.menu.SlotSnapshot;
import org.maiwithu.maicraft.game.player.BackpackStack;
import org.maiwithu.maicraft.game.player.BackpackView;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.goal.Target;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.result.Change;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.kernel.task.TaskRecords;
import org.maiwithu.maicraft.kernel.task.TickResult;

/** 存东西任务测试（DepositTaskTest）的离线替身与搭台：背包、箱子、网络存储、界面通道都从这里拿，替身行为只在这一处定义。 */
final class DepositTaskTestDoubles {

    static final String DIRT = "minecraft:dirt";
    static final String SAND = "minecraft:sand";
    static final String STONE = "minecraft:stone";
    static final String COBBLE = "minecraft:cobblestone";
    static final WorldPosition NEAR = WorldPosition.here(2, 64, 0);
    static final WorldPosition FAR = WorldPosition.here(9, 64, 0);

    static int stored(TaskResult result) {
        return result.changes().stream().filter(change -> change.kind() == Change.Kind.ITEM_STORED)
                .mapToInt(Change::count).sum();
    }

    static ItemStack stack(String id, int count) {
        return new ItemStack(BuiltInRegistries.ITEM.get(ResourceLocation.parse(id)), count);
    }

    /**
     * 网络存储替身：身上带不带无线终端、哪几格装着终端。挑终端照真的挑法（在身边且带着无线终端就用它，
     * 不然找 near 周围 radius 格内装着的）；存的时候从背包表里拿掉，记下走的哪条路、照什么挑法找的终端。
     */
    static final class FakeNetwork implements NetworkStorage {
        final Rig rig;
        boolean wireless;
        final Set<BlockPos> terminals = new HashSet<>();
        final List<String> used = new ArrayList<>();
        final List<TerminalSearch> searches = new ArrayList<>();
        final List<Integer> batches = new ArrayList<>();

        FakeNetwork(Rig rig) {
            this.rig = rig;
        }

        @Override public boolean reachable(TerminalSearch search) {
            return way(search) != null;
        }

        @Override public TerminalPick store(List<BackpackStack> stacks, String purpose, TerminalSearch search,
                TaskRecords records) {
            searches.add(search);
            String way = way(search);
            if (way == null) {
                return new TerminalPick.NotFound((search.nearMeFirst() ? "身上没有绑了访问点的无线终端，" : "")
                        + "附近 " + search.radius() + " 格内没有 ME 终端");
            }
            batches.add(stacks.size());
            return new TerminalPick.Chosen(new Action() {
                @Override public ActionStatus tick(TickContext context) {
                    used.add(way);
                    for (BackpackStack stack : stacks) {
                        int moved = Math.min(stack.count(), rig.carried(stack.itemId()));
                        rig.take(stack.itemId(), moved);
                        records.change(new Change(Change.Kind.ITEM_STORED, stack.itemId(), moved,
                                purpose + "：存进了网络"));
                    }
                    return ActionStatus.done();
                }

                @Override public String describe() {
                    return "替身存进网络";
                }
            });
        }

        // 在身边且带着无线终端就用它；不然找 near（在身边时是脚下）周围 radius 格内装着的。
        private String way(TerminalSearch search) {
            if (search.nearMeFirst() && wireless) return "无线终端";
            BlockPos center = search.nearMeFirst() ? BlockPos.ZERO : search.near();
            return terminals.stream().anyMatch(at -> Math.abs(at.getX() - center.getX()) <= search.radius()
                    && Math.abs(at.getY() - center.getY()) <= search.radius()
                    && Math.abs(at.getZ() - center.getZ()) <= search.radius()) ? "装着的终端" : null;
        }
    }

    /** 一套离线替身：背包、附近的箱子、打开箱子。 */
    static final class Rig {
        /** 角色背包的 36 格，槽位号 0–35。 */
        final List<ItemStack> player = new ArrayList<>();
        final Map<WorldPosition, FakeChest> chests = new HashMap<>();
        final Map<WorldPosition, String> blocks = new HashMap<>();
        BucketInput buckets;
        int opens;
        /** 点名得到的生物身上的储物：观察编号 → 储物替身；实体编号按登记先后从 100 起。 */
        final Map<String, FakeChest> creatures = new LinkedHashMap<>();
        int creatureOpens;
        /** 网络存储替身；没有为 null。 */
        NetworkStorage network;
        /** 副手拿着的。 */
        ItemStack offhand = ItemStack.EMPTY;
        private long tick;

        Rig() {
            for (int i = 0; i < 36; i++) player.add(ItemStack.EMPTY);
        }

        Rig carry(String id, int count) {
            player.set(player.indexOf(ItemStack.EMPTY), stack(id, count));
            return this;
        }

        // 从背包表里拿走几件（网络存储替身用）。
        void take(String id, int amount) {
            for (int i = 0; i < player.size() && amount > 0; i++) {
                ItemStack item = player.get(i);
                if (item.isEmpty() || !BuiltInRegistries.ITEM.getKey(item.getItem()).toString().equals(id)) continue;
                int taken = Math.min(amount, item.getCount());
                item.shrink(taken);
                amount -= taken;
                if (item.isEmpty()) player.set(i, ItemStack.EMPTY);
            }
        }

        int carried(String id) {
            return player.stream().filter(item -> !item.isEmpty()
                    && BuiltInRegistries.ITEM.getKey(item.getItem()).toString().equals(id))
                    .mapToInt(ItemStack::getCount).sum();
        }

        FakeChest chest(WorldPosition at, boolean someoneElses) {
            FakeChest chest = new FakeChest(this, at, someoneElses);
            chests.put(at, chest);
            return chest;
        }

        DepositInput input(Target target, List<String> items, Integer count) {
            return new DepositInput(target, items, count, 32, Permissions.DEFAULT);
        }

        DepositTask task(DepositInput input) {
            SpotsContainers spots = new SpotsContainers() {
                @Override public List<ContainerChooser.Candidate> around(BlockPos center, int radius) {
                    return chests.values().stream().map(FakeChest::candidate).toList();
                }

                @Override public boolean scanComplete() {
                    return true;
                }

                @Override public Optional<ContainerChooser.Candidate> at(WorldPosition position) {
                    return Optional.ofNullable(chests.get(position)).map(FakeChest::candidate);
                }
            };
            DepositApi.FindsPlaces places = new DepositApi.FindsPlaces() {
                @Override public Optional<BucketInput> bucketInputAt(WorldPosition at) {
                    return Optional.ofNullable(buckets);
                }
                @Override public Optional<WorldPosition> seen(String seenId) { return Optional.empty(); }
                @Override public Optional<WorldPosition> landmark(String name) { return Optional.empty(); }
                @Override public Optional<String> blockIdAt(WorldPosition at) {
                    return Optional.ofNullable(blocks.get(at));
                }
                @Override public BlockPos feet() { return BlockPos.ZERO; }
            };
            DepositServices services = new DepositServices(spots, new StoresInContainer.Parts((at, permissions) -> {
                opens++;
                return new FakeOpening(chests.get(WorldPosition.here(at.getX(), at.getY(), at.getZ())));
            }, null), places, null, itemId -> itemId.equals("minecraft:oak_log") ? Set.of("minecraft:logs") : Set.of(),
                    () -> Optional.ofNullable(network), offhandClearing(), ItemsToKeep.NOTHING, creatureStorage(), null);
            DepositTask task = new DepositTask(input, services, backpack());
            task.start(tick());
            return task;
        }

        // 生物身上的储物替身：点名的编号对上登记的就是它；存的时候开的是它身上那一份。
        private DepositApi.CreatureStorage creatureStorage() {
            List<String> ids = new ArrayList<>(creatures.keySet());
            return new DepositApi.CreatureStorage() {
                @Override public Optional<Creature> creature(String seenId) {
                    FakeChest storage = creatures.get(seenId);
                    return storage == null ? Optional.empty() : Optional.of(new Creature(100 + ids.indexOf(seenId),
                            "minecraft:chest_minecart", storage.at, null));
                }

                @Override public StoresInContainer.Parts parts(int entityId) {
                    return new StoresInContainer.Parts((at, permissions) -> {
                        creatureOpens++;
                        return new FakeOpening(creatures.get(ids.get(entityId - 100)));
                    }, null);
                }
            };
        }

        // 副手替身：拿着的那一堆换进背包第一个空格。
        private DepositApi.ClearsOffhand offhandClearing() {
            return new DepositApi.ClearsOffhand() {
                @Override public Optional<BackpackStack> held() {
                    return offhand.isEmpty() ? Optional.empty() : Optional.of(snapshot(offhand));
                }

                @Override public Optional<Action> intoBackpack() {
                    return Optional.of(new Action() {
                        @Override public ActionStatus tick(TickContext context) {
                            player.set(player.indexOf(ItemStack.EMPTY), offhand);
                            offhand = ItemStack.EMPTY;
                            return ActionStatus.done();
                        }

                        @Override public String describe() {
                            return "替身把副手的放回背包";
                        }
                    });
                }
            };
        }

        private static BackpackStack snapshot(ItemStack item) {
            String id = BuiltInRegistries.ITEM.getKey(item.getItem()).toString();
            return new BackpackStack(id, item.getCount(), item.getMaxStackSize(),
                    id.endsWith("_pickaxe") || id.equals("minecraft:shield"), id.equals("minecraft:bread"), false,
                    id.equals(COBBLE));
        }

        // 背包视图按替身背包现读：建材按方块物品认，食物与工具按名字认。
        private BackpackView backpack() {
            return new BackpackView() {
                @Override public List<BackpackStack> stacks() {
                    List<BackpackStack> stacks = new ArrayList<>();
                    for (ItemStack item : player) {
                        if (item.isEmpty()) continue;
                        stacks.add(snapshot(item));
                    }
                    return stacks;
                }

                @Override public int usedSlots() { return stacks().size(); }
                @Override public int totalSlots() { return 36; }
            };
        }

        TaskResult run(DepositInput input) {
            return finish(task(input));
        }

        TaskResult finish(DepositTask task) {
            for (int i = 0; i < 600; i++) {
                if (task.tick(tick()) instanceof TickResult.Finished finished) return finished.result();
            }
            throw new AssertionError("任务六百刻都没结束：" + task.describe());
        }

        TickContext tick() {
            long now = ++tick;
            return new TickContext() {
                @Override public long gameTick() { return now; }
                @Override public PlayerContext player() { return null; }
            };
        }
    }

    /** 一只替身箱子：27 格，槽位号 36 起；快速移动与左右键按原版的规矩并堆、拿半堆、放一个。 */
    static final class FakeChest implements OpenedMenu {
        private final Rig rig;
        private final WorldPosition at;
        private final boolean someoneElses;
        final List<ItemStack> slots = new ArrayList<>();
        ItemStack cursor = ItemStack.EMPTY;
        boolean locked;
        boolean open;
        boolean closed;
        /** 接下来有几下点击本刻发不出去（界面刚刷新还没画好），什么都不做、回报假。 */
        int notReadyClicks;
        /** 实际发出去的点击（含快速移动）次数。 */
        int sentClicks;
        /** 不收东西的格（箱子侧第几格）：像熔炉产出格、机器的输出格。 */
        final Set<Integer> refusing = new HashSet<>();
        /** 每次快速移动后被下面的溜槽抽走几件（像补料箱）。 */
        int drainPerMove;

        FakeChest(Rig rig, WorldPosition at, boolean someoneElses) {
            this.rig = rig;
            this.at = at;
            this.someoneElses = someoneElses;
            for (int i = 0; i < 27; i++) slots.add(ItemStack.EMPTY);
        }

        ContainerChooser.Candidate candidate() {
            return new ContainerChooser.Candidate("箱子" + at.x(), "minecraft:chest", at, null, true, at.x(),
                    someoneElses, true, ContainerChooser.Lid.CLEAR, false);
        }

        void fill(String id) {
            for (int i = 0; i < slots.size(); i++) slots.set(i, stack(id, 64));
        }

        int total(String id) {
            return slots.stream().filter(item -> !item.isEmpty()
                    && BuiltInRegistries.ITEM.getKey(item.getItem()).toString().equals(id))
                    .mapToInt(ItemStack::getCount).sum();
        }

        @Override public Optional<MenuContent.Reading> reading() {
            if (!open) return Optional.empty();
            List<Integer> playerIds = new ArrayList<>();
            List<Integer> playerIndices = new ArrayList<>();
            List<SlotSnapshot> playerSnapshots = new ArrayList<>();
            for (int i = 0; i < 36; i++) {
                // 替身背包按原版数据结构的格号摆：快捷栏 0-8 在前、主背包 9-35 在后。
                playerIds.add(i);
                playerIndices.add(i);
                playerSnapshots.add(snapshot(rig.player.get(i)));
            }
            List<Integer> chestIds = new ArrayList<>();
            List<SlotSnapshot> chestSnapshots = new ArrayList<>();
            for (int i = 0; i < slots.size(); i++) {
                chestIds.add(36 + i);
                chestSnapshots.add(snapshot(slots.get(i)));
            }
            // 收不收东西按这只箱子自己的设定回答，其余照共用的替身通道。
            MenuChannel channel = new MenuChannel() {
                @Override public boolean stillOpen() { return CHANNEL.stillOpen(); }
                @Override public boolean cursorCarrying() { return CHANNEL.cursorCarrying(); }
                @Override public SlotSnapshot cursor() { return SlotSnapshot.empty(); }
                @Override public boolean click(int slot, int button) { return CHANNEL.click(slot, button); }
                @Override public boolean quickMove(int slot) { return CHANNEL.quickMove(slot); }
                @Override public boolean selectTradeOffer(int offerIndex) { return CHANNEL.selectTradeOffer(offerIndex); }
                @Override public void requestClose() { CHANNEL.requestClose(); }
                @Override public boolean accepts(int slot, ItemStack stack) { return !refusing.contains(slot - 36); }
            };
            return Optional.of(new MenuContent.Reading(channel, SLOTS, chestIds, playerIds, playerIndices,
                    chestSnapshots, playerSnapshots));
        }

        private static SlotSnapshot snapshot(ItemStack item) {
            return item.isEmpty() ? SlotSnapshot.empty() : SlotSnapshot.of(item.copy());
        }

        @Override public boolean busy() { return false; }
        @Override public boolean cursorEmpty() { return cursor.isEmpty(); }
        @Override public SlotSnapshot cursor() { return cursor.isEmpty() ? SlotSnapshot.empty() : SlotSnapshot.of(cursor); }

        // 本刻发不发得出去：还有"没准备好"的次数就先消耗一次，回报假。
        private boolean sendable() {
            if (notReadyClicks > 0) {
                notReadyClicks--;
                return false;
            }
            sentClicks++;
            return true;
        }

        // 快速移动：先并进同种的堆，再占空格，放不下的留在原格。
        @Override public boolean quickMove(int slotId) {
            if (!sendable()) return false;
            ItemStack moving = rig.player.get(slotId);
            for (ItemStack slot : slots) {
                if (!slot.isEmpty() && ItemStack.isSameItemSameComponents(slot, moving)) {
                    int room = slot.getMaxStackSize() - slot.getCount();
                    int moved = Math.min(room, moving.getCount());
                    slot.grow(moved);
                    moving.shrink(moved);
                }
            }
            for (int i = 0; i < slots.size() && !moving.isEmpty(); i++) {
                if (slots.get(i).isEmpty()) {
                    slots.set(i, moving.copy());
                    moving.setCount(0);
                }
            }
            if (moving.isEmpty()) rig.player.set(slotId, ItemStack.EMPTY);
            // 下面的溜槽一边往外抽。
            int drain = drainPerMove;
            for (ItemStack slot : slots) {
                if (drain <= 0) break;
                int taken = Math.min(drain, slot.getCount());
                slot.shrink(taken);
                drain -= taken;
            }
            return true;
        }

        // 左右键：空光标左键拿整份、右键拿半堆；拿着东西左键放整份、右键放一个。
        @Override public boolean click(int slotId, int button) {
            if (!sendable()) return false;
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
                    closed = true;
                    return ActionStatus.done();
                }

                @Override public String describe() { return "关上替身箱子"; }
            };
        }

        @Override public void abandon() {
            open = false;
            closed = true;
        }
    }

    /** 打开替身箱子：锁着的点不开；能开的走两刻后开着。 */
    record FakeOpening(FakeChest chest, int[] ran) implements MenuOpening {
        FakeOpening(FakeChest chest) {
            this(chest, new int[1]);
        }

        @Override public Optional<OpenedMenu> opened() {
            return chest.open ? Optional.of(chest) : Optional.empty();
        }

        @Override public ActionStatus tick(TickContext context) {
            if (chest.locked) {
                return ActionStatus.failed(Problem.of(Problem.Kind.REFUSED_BY_GAME, "箱子上锁了", null));
            }
            if (++ran[0] < 2) return ActionStatus.progressed();
            chest.open = true;
            chest.closed = false;
            return ActionStatus.done();
        }

        @Override public String describe() { return "打开替身箱子"; }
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
        // 替身背包按原版数据结构的格号：快捷栏 0-8 在前、主背包 9-35 在后。
        @Override public int playerInventoryIndex(int slot) { return slot; }
    };
}
