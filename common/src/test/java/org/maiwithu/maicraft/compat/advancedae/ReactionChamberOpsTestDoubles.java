// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.advancedae;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiFunction;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;

import org.maiwithu.maicraft.ability.machine.spi.MachineSetting;
import org.maiwithu.maicraft.behavior.interaction.Interactions;
import org.maiwithu.maicraft.behavior.inventory.hands.GearChanges;
import org.maiwithu.maicraft.behavior.menu.MenuChannel;
import org.maiwithu.maicraft.behavior.menu.MenuContent;
import org.maiwithu.maicraft.behavior.menu.layout.MenuLayouts;
import org.maiwithu.maicraft.behavior.menu.MenuOpening;
import org.maiwithu.maicraft.behavior.menu.MenuSlots;
import org.maiwithu.maicraft.behavior.menu.OpenedMenu;
import org.maiwithu.maicraft.behavior.menu.SlotSnapshot;
import org.maiwithu.maicraft.behavior.permission.Protection;
import org.maiwithu.maicraft.behavior.recipe.ShownIngredient;
import org.maiwithu.maicraft.behavior.recipe.ShownRecipe;
import org.maiwithu.maicraft.behavior.recipe.ShownStack;
import org.maiwithu.maicraft.behavior.spi.PlayerServices;
import org.maiwithu.maicraft.game.interaction.DigToolRule;
import org.maiwithu.maicraft.game.player.BackpackStack;
import org.maiwithu.maicraft.game.player.BackpackView;
import org.maiwithu.maicraft.game.player.GearSlotName;
import org.maiwithu.maicraft.game.serverlink.ClientRequest;
import org.maiwithu.maicraft.game.serverlink.ServerReads;
import org.maiwithu.maicraft.game.world.BlockScanService;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;

/** 反应仓业务测试（ReactionChamberOpsTest）的离线替身与搭台：仓坐标、读数与界面替身、服务端回答与拼装好的 ops 都从这里拿。 */
final class ReactionChamberOpsTestDoubles {

    static final BlockPos CHAMBER_POS = new BlockPos(12, 64, 18);

    /** 先查一次再查一次：第一查把问话发出去，第二查收回回答；回答要等下一刻才到账，与实机一致。 */
    static void askAndReceive(ReactionChamberOps ops) {
        ops.state(CHAMBER_POS, null);
    }

    static ReactionChamberOps newOps(StubReads reads, ServerReads serverReads,
                                     Map<String, String> extraFluidBuckets) {
        return newOps(reads, serverReads, extraFluidBuckets, (at, p) -> fakeOpening(new StubMenu()));
    }

    static ReactionChamberOps newOps(StubReads reads, ServerReads serverReads,
                                     Map<String, String> extraFluidBuckets,
                                     BiFunction<BlockPos, Permissions, MenuOpening> openings) {
        PlayerServices services = stubServices(serverReads);
        AdvancedAeCompat compat = new AdvancedAeCompat(reads);
        return new ReactionChamberOps(compat, services,
                new AdvancedAeDeviceReadings(serverReads, () -> 1_000L),
                openings,
                fluidId -> extraFluidBuckets != null && extraFluidBuckets.containsKey(fluidId)
                        ? Optional.of(extraFluidBuckets.get(fluidId))
                        : ReactionChamberOps.defaultBucketForFluid(fluidId),
                itemId -> {
                    if (extraFluidBuckets != null) {
                        for (Map.Entry<String, String> entry : extraFluidBuckets.entrySet()) {
                            if (entry.getValue().equals(itemId)) return Optional.of(entry.getKey());
                        }
                    }
                    return ReactionChamberOps.defaultFluidForBucket(itemId);
                });
    }

    static ShownRecipe fluixRecipe(long waterMb) {
        ShownIngredient water = ShownIngredient.of(new ShownStack(ShownStack.Kind.FLUID,
                "minecraft:water", "水", waterMb, 1.0));
        ShownIngredient charged = ShownIngredient.of(ShownStack.item("ae2:charged_certus_quartz_crystal", "充能石英", 16));
        ShownIngredient redstone = ShownIngredient.of(ShownStack.item("minecraft:redstone", "红石", 16));
        return new ShownRecipe("advanced_ae:fluix_crystals", "advanced_ae:reaction", "反应仓",
                List.of(ShownStack.item("advanced_ae:reaction_chamber", "反应仓", 1)),
                List.of(water, charged, redstone), List.of(),
                List.of(ShownStack.item("ae2:fluix_crystal", "福鲁伊克斯水晶", 64)), null);
    }

    static JsonObject chamberReply(String inFluid, long inMb, String outFluid, long outMb) {
        JsonObject reply = new JsonObject();
        reply.addProperty("found", true);
        reply.addProperty("kind", "reaction_chamber");
        reply.addProperty("block_id", "advanced_ae:reaction_chamber");
        JsonObject settings = new JsonObject();
        settings.addProperty("auto_export", "no");
        reply.add("settings", settings);
        JsonArray upgrades = new JsonArray();
        upgrades.add("ae2:speed_card");
        upgrades.add("");
        upgrades.add("");
        upgrades.add("");
        reply.add("upgrades", upgrades);
        JsonObject readings = new JsonObject();
        readings.addProperty("working", false);
        readings.addProperty("powered", true);
        readings.addProperty("active", true);
        readings.addProperty("input_fluid", inFluid);
        readings.addProperty("input_fluid_mb", inMb);
        readings.addProperty("input_fluid_capacity_mb", 16000L);
        readings.addProperty("output_fluid", outFluid);
        readings.addProperty("output_fluid_mb", outMb);
        readings.addProperty("output_fluid_capacity_mb", 16000L);
        readings.addProperty("processing_time", 0);
        readings.addProperty("max_processing_time", 200);
        readings.addProperty("energy_stored", 420000.0);
        readings.addProperty("energy_capacity", 500000.0);
        readings.addProperty("show_warning", false);
        JsonArray sides = new JsonArray();
        sides.add("top");
        readings.add("output_sides", sides);
        reply.add("readings", readings);
        return reply;
    }

    static ServerReads serverReply(BlockPos pos, JsonObject reply) {
        return dynamicServerReply(new AtomicReference<>(reply), new AtomicInteger());
    }

    static ServerReads dynamicServerReply(AtomicReference<JsonObject> replyRef, AtomicInteger askCount) {
        return new ServerReads() {
            @Override public boolean available(String operationId) {
                return AdvancedAeCompat.DEVICE_OPERATION.equals(operationId);
            }
            @Override public Optional<UUID> ask(String operationId, JsonObject body) {
                askCount.incrementAndGet();
                return Optional.of(UUID.randomUUID());
            }
            @Override public Optional<ClientRequest.Snapshot> answer(UUID requestId) {
                return Optional.of(new ClientRequest.Snapshot(requestId, AdvancedAeCompat.DEVICE_OPERATION,
                        1, false, ClientRequest.Status.SUCCEEDED, ClientRequest.Effect.APPLIED,
                        false, "", "", 0L, replyRef.get()));
            }
        };
    }

    private static PlayerServices stubServices(ServerReads serverReads) {
        Protection nobodyOwns = new Protection((dimension, x, y, z) -> Optional.empty(), List::of,
                name -> Optional.empty(), "self");
        return new PlayerServices(() -> null, (target, permissions) -> doneAction(), new Interactions(null),
                itemId -> Optional.of(doneAction()), new GearChanges() {
                    @Override public Optional<Action> wear(String itemId, GearSlotName slot) {
                        return Optional.empty();
                    }
                    @Override public Optional<Action> takeOff(GearSlotName slot) {
                        return Optional.empty();
                    }
                }, inner -> inner, (request, permissions) -> doneAction(), nobodyOwns, itemId -> Set.of(),
                MenuLayouts.VANILLA, new BlockScanService(), serverReads, new BackpackView() {
                    @Override public List<BackpackStack> stacks() { return List.of(); }
                    @Override public int usedSlots() { return 0; }
                    @Override public int totalSlots() { return 36; }
                }, DigToolRule.HELD);
    }

    static String settingValue(List<MachineSetting> settings, String key) {
        return settings.stream().filter(s -> s.key().equals(key)).findFirst()
                .map(MachineSetting::value).orElse("");
    }

    static Action doneAction() {
        return new Action() {
            @Override public ActionStatus tick(TickContext tick) { return ActionStatus.done(); }
            @Override public String describe() { return "立即可完成的替身动作"; }
        };
    }

    static Action runOnce(Runnable task) {
        return new Action() {
            @Override public ActionStatus tick(TickContext tick) {
                task.run();
                return ActionStatus.done();
            }
            @Override public String describe() { return "单步替身动作"; }
        };
    }

    static ActionStatus drive(Action action, int maxTicks) {
        ActionStatus last = ActionStatus.running();
        for (int i = 0; i < maxTicks; i++) {
            last = action.tick(TickContext.of(i, null));
            if (!(last instanceof ActionStatus.Running)) return last;
        }
        return last;
    }

    static MenuOpening fakeOpening(OpenedMenu menu) {
        return new MenuOpening() {
            @Override public Optional<OpenedMenu> opened() { return Optional.of(menu); }
            @Override public ActionStatus tick(TickContext tick) { return ActionStatus.done(); }
            @Override public String describe() { return "替身打开界面"; }
        };
    }

    static final class StubReads implements AdvancedAeReads {
        final Map<String, List<Integer>> semantics = new LinkedHashMap<>();
        ChamberView chamberView;
        String autoExport = "no";
        TankSlot inputFluid = TankSlot.EMPTY;
        TankSlot outputFluid = TankSlot.EMPTY;
        boolean freezeClientTank;
        int openMenuDelayTicks;
        int clearInCalls;
        int clearOutCalls;
        Runnable onClearIn;
        boolean inSubMenu;
        boolean returnedToParent;
        final Set<String> allowedOutputs = new LinkedHashSet<>();

        @Override public Optional<ChamberView> chamberAt(Level level, BlockPos at) {
            return Optional.ofNullable(chamberView);
        }

        @Override public List<Integer> menuSlotsOf(String semanticId) {
            return semantics.getOrDefault(semanticId, List.of());
        }

        @Override public Optional<ChamberMenuView> openChamberMenu() {
            if (inSubMenu) return Optional.empty();
            if (openMenuDelayTicks > 0) {
                openMenuDelayTicks--;
                return Optional.empty();
            }
            return Optional.of(new ChamberMenuView(autoExport, 0, 200, false, inputFluid, outputFluid,
                    List.of("empty", "empty", "empty", "empty")));
        }

        @Override public Optional<Set<String>> openOutputDirections() {
            return inSubMenu ? Optional.of(Set.copyOf(allowedOutputs)) : Optional.empty();
        }

        @Override public boolean sendAutoExportToggle() {
            autoExport = "yes".equals(autoExport) ? "no" : "yes";
            return true;
        }

        @Override public boolean sendClearFluidIn() {
            clearInCalls++;
            if (onClearIn != null) onClearIn.run();
            if (!freezeClientTank) inputFluid = TankSlot.EMPTY;
            return true;
        }

        @Override public boolean sendClearFluidOut() {
            clearOutCalls++;
            if (!freezeClientTank) outputFluid = TankSlot.EMPTY;
            return true;
        }

        @Override public boolean sendOpenOutputDirection() {
            inSubMenu = true;
            return true;
        }

        @Override public boolean sendToggleOutputSide(String relativeSide) {
            if (!inSubMenu) return false;
            if (!allowedOutputs.remove(relativeSide)) allowedOutputs.add(relativeSide);
            return true;
        }

        @Override public boolean sendReturnToParentMenu() {
            if (!inSubMenu) return false;
            inSubMenu = false;
            returnedToParent = true;
            return true;
        }
    }

    static final class StubMenu implements OpenedMenu {
        final Map<Integer, SlotSnapshot> containerSlots = new LinkedHashMap<>();
        final Map<Integer, SlotSnapshot> playerSlots = new LinkedHashMap<>();
        final List<Integer> quickMoved = new ArrayList<>();

        @Override public Optional<MenuContent.Reading> reading() {
            List<Integer> cIds = new ArrayList<>(containerSlots.keySet());
            List<SlotSnapshot> cSnaps = new ArrayList<>(containerSlots.values());
            List<Integer> pIds = new ArrayList<>(playerSlots.keySet());
            List<SlotSnapshot> pSnaps = new ArrayList<>(playerSlots.values());
            List<Integer> pInv = new ArrayList<>();
            for (int i = 0; i < pIds.size(); i++) pInv.add(i);
            MenuChannel channel = new MenuChannel() {
                @Override public boolean stillOpen() { return true; }
                @Override public boolean cursorCarrying() { return false; }
                @Override public SlotSnapshot cursor() { return SlotSnapshot.empty(); }
                @Override public boolean click(int slot, int button) { return false; }
                @Override public boolean quickMove(int slot) { return false; }
                @Override public boolean selectTradeOffer(int offerIndex) { return false; }
                @Override public void requestClose() {}
            };
            MenuSlots slots = new MenuSlots() {
                @Override public String menuTypeId() { return AdvancedAeMachineCatalog.REACTION_CHAMBER_MENU; }
                @Override public int slotCount() { return 62; }
                @Override public boolean playerBacked(int slot) { return playerSlots.containsKey(slot); }
                @Override public int playerInventoryIndex(int slot) { return 0; }
            };
            return Optional.of(new MenuContent.Reading(channel, slots, cIds, pIds, pInv, cSnaps, pSnaps));
        }

        @Override public boolean busy() { return false; }

        @Override public boolean cursorEmpty() { return true; }

        @Override public SlotSnapshot cursor() { return SlotSnapshot.empty(); }

        @Override public boolean quickMove(int slotId) {
            quickMoved.add(slotId);
            if (containerSlots.containsKey(slotId)) {
                containerSlots.put(slotId, SlotSnapshot.empty());
                return true;
            }
            if (playerSlots.containsKey(slotId)) {
                SlotSnapshot moved = playerSlots.put(slotId, SlotSnapshot.empty());
                for (Map.Entry<Integer, SlotSnapshot> entry : containerSlots.entrySet()) {
                    if (entry.getValue().isEmpty()) {
                        entry.setValue(moved);
                        break;
                    }
                }
                return true;
            }
            return false;
        }

        @Override public boolean click(int slotId, int button) { return false; }

        @Override public void noteCursorTakenFrom(int slotId) {}

        @Override public Action closing() { return doneAction(); }

        @Override public void abandon() {}
    }
}
