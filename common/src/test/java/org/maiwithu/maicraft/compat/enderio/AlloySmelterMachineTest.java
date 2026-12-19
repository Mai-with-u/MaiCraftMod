// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.enderio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.ability.machine.spi.FeedPlan;
import org.maiwithu.maicraft.ability.machine.spi.ExchangePoint;
import org.maiwithu.maicraft.ability.machine.spi.MachineRole;
import org.maiwithu.maicraft.ability.machine.spi.MachineSetting;
import org.maiwithu.maicraft.ability.machine.spi.MachineState;
import org.maiwithu.maicraft.compat.MachineCatalogEntry;
import org.maiwithu.maicraft.behavior.inventory.containers.MenuFeed;
import org.maiwithu.maicraft.behavior.interaction.Interactions;
import org.maiwithu.maicraft.behavior.menu.layout.MenuLayout;
import org.maiwithu.maicraft.behavior.menu.action.MenuModAction;
import org.maiwithu.maicraft.behavior.menu.take.MachineSlotTake;
import org.maiwithu.maicraft.behavior.menu.layout.MenuLayouts;
import org.maiwithu.maicraft.behavior.menu.MenuSlots;
import org.maiwithu.maicraft.behavior.recipe.ShownIngredient;
import org.maiwithu.maicraft.behavior.recipe.ShownRecipe;
import org.maiwithu.maicraft.behavior.recipe.ShownStack;
import org.maiwithu.maicraft.behavior.permission.Protection;
import org.maiwithu.maicraft.behavior.spi.PlayerServices;
import org.maiwithu.maicraft.behavior.inventory.hands.GearChanges;
import org.maiwithu.maicraft.game.interaction.DigToolRule;
import org.maiwithu.maicraft.game.player.BackpackStack;
import org.maiwithu.maicraft.game.player.BackpackView;
import org.maiwithu.maicraft.game.player.GearSlotName;
import org.maiwithu.maicraft.game.serverlink.ClientRequest;
import org.maiwithu.maicraft.game.serverlink.ServerReads;
import org.maiwithu.maicraft.game.world.BlockScanService;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.task.Action;

/**
 * EnderIO 合金炉的认领与读数：认领合金炉方块（role=加工）、六面进电与界面里的料口、
 * 状态组装（离线/在干活/空转两步）、投料计划电容排在主料前、界面五格布局、输出格只出不进。
 */
class AlloySmelterMachineTest {

    private static final BlockPos AT = new BlockPos(3, 64, 3);

    /** 一份说电容槽空着的权威回答：投料计划据此先把电容排上。 */
    private static final JsonObject EMPTY_CAPACITOR_REPLY = reply(
            EnderIOReplyFields.ACTIVITY.name(), "IDLE",
            EnderIOReplyFields.SLOTS_CAPACITOR.name(), new JsonArray());

    @BeforeAll
    static void bootMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    /** 服务端读数替身：available 时答一份固定回答，读数键按登记写。 */
    private static ServerReads serving(JsonObject reply) {
        return new ServerReads() {
            @Override public boolean available(String operationId) {
                return EnderIODeviceReadings.OPERATION.equals(operationId);
            }

            @Override public Optional<UUID> ask(String operationId, JsonObject body) {
                return Optional.of(UUID.randomUUID());
            }

            @Override public Optional<ClientRequest.Snapshot> answer(UUID request) {
                return Optional.of(new ClientRequest.Snapshot(request, EnderIODeviceReadings.OPERATION, 1,
                        false, ClientRequest.Status.SUCCEEDED, ClientRequest.Effect.APPLIED, false, "", "", 1L,
                        reply));
            }
        };
    }

    private static JsonObject reply(String key, Object value, String key2, Object value2) {
        JsonObject reply = new JsonObject();
        reply.addProperty("found", true);
        JsonObject readings = new JsonObject();
        if (value instanceof String text) readings.addProperty(key, text); else readings.add(key, (JsonArray) value);
        if (value2 instanceof String text2) readings.addProperty(key2, text2); else readings.add(key2, (JsonArray) value2);
        reply.add("readings", readings);
        return reply;
    }

    private static AlloySmelterMachineType type(ServerReads reads) {
        return new AlloySmelterMachineType(AlloySmelterMachineCatalog.kinds().getFirst(),
                new EnderIOCompat(EnderIOReads.NONE), new EnderIODeviceReadings(reads, () -> 1_000L),
                offlineServices());
    }

    /** 不在世界里的玩家行为：角色为空，背包空，靠近与交互都碰不到；够建出机器类型判计划与动作。 */
    private static PlayerServices offlineServices() {
        Protection nobodyOwns = new Protection((dimension, x, y, z) -> Optional.empty(), List::of,
                name -> Optional.empty(), "self");
        return new PlayerServices(() -> null, (target, permissions) -> null, new Interactions(null),
                itemId -> Optional.empty(), new GearChanges() {
                    @Override public Optional<Action> wear(String itemId, GearSlotName slot) {
                        return Optional.empty();
                    }
                    @Override public Optional<Action> takeOff(GearSlotName slot) {
                        return Optional.empty();
                    }
                }, inner -> inner, (request, permissions) -> null, nobodyOwns, itemId -> Set.of(),
                MenuLayouts(), new BlockScanService(), ServerReads.NONE, new BackpackView() {
                    @Override public List<BackpackStack> stacks() { return List.of(); }
                    @Override public int usedSlots() { return 0; }
                    @Override public int totalSlots() { return 36; }
                }, DigToolRule.HELD);
    }

    private static MenuLayouts MenuLayouts() {
        return new MenuLayouts(List.of());
    }

    private static ShownRecipe recipe(boolean smelting) {
        JsonObject definition = new JsonObject();
        if (smelting) definition.addProperty("is_smelting", true);
        return new ShownRecipe("enderio:test",
                AlloyModes.ALLOY_CATEGORY, null, List.of(),
                List.of(ShownIngredient.of(
                        new ShownStack(
                                ShownStack.Kind.ITEM,
                                "minecraft:iron_ingot", "铁锭", 1, 1.0))),
                List.of(), List.of(), definition);
    }

    @Test
    void 目录登记的就是合金炉那一格_角色是加工() {
        MachineCatalogEntry kind = AlloySmelterMachineCatalog.kinds().getFirst();
        assertEquals("enderio:alloy_smelter", kind.id());
        assertEquals(MachineRole.PROCESSING, kind.role());
        AlloySmelterMachineType machineType = type(ServerReads.NONE);
        assertEquals("enderio", machineType.modId());
        assertFalse(machineType.covers(Blocks.STONE.defaultBlockState()), "石头不该被合金炉认领");
    }

    @Test
    void 进出口六面进电_料口在界面里_输出只出不进() {
        BlockState any = Blocks.STONE.defaultBlockState();
        List<ExchangePoint> points = type(ServerReads.NONE).exchangePoints(any, AT);
        long energyFaces = points.stream().filter(p -> p.medium() == ExchangePoint.Medium.ENERGY).count();
        assertEquals(6, energyFaces, "六面默认都能进电");
        assertTrue(energyFaces >= 6 && points.stream()
                .filter(p -> p.medium() == ExchangePoint.Medium.ITEM)
                .anyMatch(p -> p.flow() == ExchangePoint.Flow.INPUT));
        assertTrue(points.stream()
                .filter(p -> p.medium() == ExchangePoint.Medium.ITEM && p.flow() == ExchangePoint.Flow.OUTPUT)
                .allMatch(p -> p.note().contains("只出不进")));
    }

    @Test
    void 不在世界时如实说读不到() {
        MachineState state = type(ServerReads.NONE).state(AT);
        assertEquals(MachineState.Activity.UNKNOWN, state.activity());
        assertEquals(List.of(), type(ServerReads.NONE).output(AT));
        assertFalse(type(ServerReads.NONE).outputVisible(AT), "输出格在界面里，站外面读不到");
    }

    @Test
    void 投料计划_电容槽空时电容排在主料前() {
        AlloySmelterMachineType machineType = type(serving(EMPTY_CAPACITOR_REPLY));
        // 服务端读数第一问只把请求发出去，答回后下一问才见读数。
        machineType.plan(AT, recipe(false), 2, Permissions.DEFAULT);
        FeedPlan plan = machineType.plan(AT, recipe(false), 2, Permissions.DEFAULT);
        assertEquals(CapacitorPlan.BASIC_CAPACITOR, plan.entries().get(0).item(), "电容排第一笔");
        assertEquals(1, plan.entries().get(0).count());
        assertTrue(plan.notes().stream().anyMatch(note -> note.contains("电容")));
        assertEquals("minecraft:iron_ingot", plan.entries().get(1).item(), "主料跟在电容后");
        assertEquals(2, plan.entries().get(1).count(), "主料按配方用量乘批数");
    }

    @Test
    void 投料计划_读不到电容读数或装了电容时不排电容() {
        FeedPlan unreadable = type(ServerReads.NONE).plan(AT, recipe(false), 1, Permissions.DEFAULT);
        assertTrue(unreadable.entries().stream().noneMatch(entry -> entry.item().equals(CapacitorPlan.BASIC_CAPACITOR)),
                "读不到电容读数也不开界面时不瞎排");
        JsonObject capacitorInstalled = reply(EnderIOReplyFields.ACTIVITY.name(), "IDLE",
                EnderIOReplyFields.SLOTS_CAPACITOR.name(), array("enderio:basic_capacitor ×1"));
        AlloySmelterMachineType installedType = type(serving(capacitorInstalled));
        installedType.plan(AT, recipe(false), 1, Permissions.DEFAULT);
        FeedPlan installed = installedType.plan(AT, recipe(false), 1, Permissions.DEFAULT);
        assertTrue(installed.entries().stream().noneMatch(entry -> entry.item().equals(CapacitorPlan.BASIC_CAPACITOR)),
                "装了电容不用再排");
    }

    private static JsonArray array(String... entries) {
        JsonArray array = new JsonArray();
        for (String entry : entries) array.add(entry);
        return array;
    }

    @Test
    void 投料与收产物都给点开界面的动作() {
        AlloySmelterMachineType machineType = type(ServerReads.NONE);
        assertTrue(machineType.feed(AT, new FeedPlan.Entry("minecraft:iron_ingot", 3, false),
                Permissions.DEFAULT).orElseThrow() instanceof MenuFeed, "投料走点开界面放槽");
        assertTrue(machineType.take(AT, "enderio:conductive_alloy_ingot", 3,
                Permissions.DEFAULT).orElseThrow() instanceof MachineSlotTake, "按格点名取是点开界面左键拿进背包");
    }

    @Test
    void 设置项只有熔炼模式_三档可选_切档给界面动作() {
        AlloySmelterMachineType machineType = type(ServerReads.NONE);
        List<MachineSetting> settings = machineType.settings(AT);
        assertEquals(1, settings.size());
        assertEquals("mode", settings.get(0).key());
        assertEquals(List.of("furnace", "all", "alloys"), settings.get(0).choices());
        assertEquals(Optional.empty(), machineType.change(AT, "not_mode", "all", Permissions.DEFAULT),
                "只有 mode 这一项设置");
        assertEquals(Optional.empty(), machineType.change(AT, "mode", "bogus", Permissions.DEFAULT),
                "不是三档之一的值不给动作");
        assertInstanceOf(MenuModAction.class,
                machineType.change(AT, "mode", "alloys", Permissions.DEFAULT).orElseThrow(),
                "切模式是点开界面发模式控件的界面动作");
    }

    @Test
    void 界面五格布局_输出只出不进按机器槽核对() {
        MenuLayout.Layout layout = new AlloySmelterLayout().classify(slots(5), range(5, 40), List.of(0, 1, 2, 3, 4));
        MenuLayout.Supported supported = assertInstanceOf(MenuLayout.Supported.class, layout);
        assertEquals(List.of(0, 1, 2, 3, 4), supported.containerSlots(), "机器侧五格：0 电容、1～3 输入、4 输出");
        assertEquals(Set.of(1, 2, 3, 4), supported.machineSlots(), "输入三格与输出按机器槽核对");
        assertEquals(36, supported.playerSlots().size(), "序号 5 起是 36 格玩家背包");
        MenuLayout.Unsupported wrong = assertInstanceOf(MenuLayout.Unsupported.class,
                new AlloySmelterLayout().classify(slots(4), range(4, 39), List.of(0, 1, 2, 3)),
                "机器侧不是五格证明不了布局");
        assertTrue(wrong.reason().contains("只出不进"), "布局说明写明输出格只出不进");
    }

    /** 前机器格后背包格的界面替身（合金炉界面是前五格机器侧、后三十六格背包）。 */
    private static MenuSlots slots(int machineCount) {
        int total = machineCount + 36;
        return new MenuSlots() {
            @Override public String menuTypeId() { return AlloySmelterLayout.ALLOY_SMELTER_MENU; }
            @Override public int slotCount() { return total; }
            @Override public boolean playerBacked(int slot) { return slot >= machineCount; }
            @Override public int playerInventoryIndex(int slot) { return slot - machineCount; }
        };
    }

    private static List<Integer> range(int from, int toInclusive) {
        ArrayList<Integer> values = new ArrayList<>();
        for (int i = from; i <= toInclusive; i++) values.add(i);
        return List.copyOf(values);
    }
}
