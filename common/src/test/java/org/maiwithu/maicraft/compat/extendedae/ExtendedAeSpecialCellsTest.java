// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.extendedae;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import org.maiwithu.maicraft.behavior.interaction.Interactions;
import org.maiwithu.maicraft.behavior.inventory.hands.GearChanges;
import org.maiwithu.maicraft.behavior.menu.layout.MenuLayout;
import org.maiwithu.maicraft.behavior.menu.layout.MenuLayouts;
import org.maiwithu.maicraft.behavior.menu.MenuSlots;
import org.maiwithu.maicraft.behavior.menu.MenuContent;
import org.maiwithu.maicraft.behavior.menu.MenuOpening;
import org.maiwithu.maicraft.behavior.menu.OpenedMenu;
import org.maiwithu.maicraft.behavior.menu.SlotSnapshot;
import org.maiwithu.maicraft.behavior.menu.spi.MenuLayoutProof;
import org.maiwithu.maicraft.behavior.permission.Protection;
import org.maiwithu.maicraft.ability.machine.spi.MachineSetting;
import org.maiwithu.maicraft.behavior.spi.PlayerServices;
import org.maiwithu.maicraft.compat.CompatRegistry;
import org.maiwithu.maicraft.compat.SupportedMod;
import org.maiwithu.maicraft.compat.VerifiedVersions;
import org.maiwithu.maicraft.game.interaction.DigToolRule;
import org.maiwithu.maicraft.game.loader.LoaderEnvironment;
import org.maiwithu.maicraft.game.player.BackpackStack;
import org.maiwithu.maicraft.game.player.BackpackView;
import org.maiwithu.maicraft.game.player.GearSlotName;
import org.maiwithu.maicraft.game.serverlink.ServerReads;
import org.maiwithu.maicraft.game.world.BlockScanService;
import org.maiwithu.maicraft.game.world.FurnaceFuels;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.knowledge.KnowledgeDocument;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * ExtendedAE 三件特殊存储元件：虚空元件物品读数与销毁模式配置（glodium 动作包 set + 读回核对）、
 * 虚空元件配置小窗的纯配置布局证明、无限元件只读读数、不进随身背包与物品来源的不登记测试、知识页条目。
 */
class ExtendedAeSpecialCellsTest {

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void voidCellSettingsExposeReadingsAndModeChangeSendsSetPacket() {
        String[] menuMode = {"trash"};
        List<String> sent = new ArrayList<>();
        ExtendedAeReads reads = new ExtendedAeReads() {
            @Override public Optional<VoidCellItemView> voidCellItem(ItemStack stack) {
                return Optional.of(new VoidCellItemView("trash", 128, List.of("ae2:matter_ball ×3"),
                        "未分区（不销毁任何东西）", 1.0));
            }
            @Override public Optional<VoidCellMenuView> openVoidCellMenu() {
                return Optional.of(new VoidCellMenuView(VoidCellItemSettings.MODES.indexOf(menuMode[0]), menuMode[0]));
            }
            @Override public boolean sendGenericAction(String action, Object... args) {
                if ("set".equals(action)) {
                    int ordinal = (Integer) args[0];
                    sent.add("set:" + ordinal);
                    menuMode[0] = VoidCellItemSettings.MODES.get(ordinal);
                    return true;
                }
                return false;
            }
        };
        ExtendedAeCompat compat = new ExtendedAeCompat(reads);
        // 离线测试没有模组物品与客户端：替身只认桶这一件，替身开窗。
        VoidCellItemSettings settings = new VoidCellItemSettings(compat, offlineServices(),
                stack -> stack.getItem() == Items.BUCKET ? "extendedae:void_cell" : "minecraft:paper",
                () -> instantOpening(new StubVoidCellMenu()));
        ItemStack cell = new ItemStack(Items.BUCKET);

        // 读数：模式、已攒销毁量、存着的产物、清单概要与待机耗电，mode 带三档选项。
        var machineSettings = settings.settings(cell);
        assertEquals("trash", valueOf(machineSettings, "mode"));
        assertEquals(List.of("trash", "matter_balls", "singularity"), choicesOf(machineSettings, "mode"));
        assertEquals("128", valueOf(machineSettings, "void_energy"));
        assertEquals("ae2:matter_ball ×3", valueOf(machineSettings, "stored"));
        assertEquals("未分区（不销毁任何东西）", valueOf(machineSettings, "filter_summary"));
        assertEquals("1", valueOf(machineSettings, "idle_drain"));

        // 切 matter_balls：开配置界面 → 动作包 set 序号 1 → 菜单读回一致才收场。
        Action change = settings.change(0, Map.of("mode", "matter_balls"), Permissions.DEFAULT).orElseThrow();
        assertInstanceOf(ActionStatus.Done.class, runUntilDone(change, 200));
        assertEquals(List.of("set:1"), sent);
        assertEquals("matter_balls", menuMode[0]);

        // 认不出的模式与设置项不给动作。
        assertTrue(settings.change(0, Map.of("mode", "poof"), Permissions.DEFAULT).isEmpty());
        assertTrue(settings.change(0, Map.of("filter.0", "minecraft:dirt"), Permissions.DEFAULT).isEmpty());
        // 虚空元件归这份设置管，别的物品不归。
        assertTrue(settings.covers(cell));
        assertFalse(settings.covers(new ItemStack(Items.PAPER)));
    }

    @Test
    void modeChangeFailsWhenMenuNeverSwitches() {
        List<String> sent = new ArrayList<>();
        ExtendedAeReads reads = new ExtendedAeReads() {
            @Override public Optional<VoidCellMenuView> openVoidCellMenu() {
                return Optional.of(new VoidCellMenuView(0, "trash"));
            }
            @Override public boolean sendGenericAction(String action, Object... args) {
                sent.add(action);
                return true;
            }
        };
        ExtendedAeCompat compat = new ExtendedAeCompat(reads);
        VoidCellItemSettings settings = new VoidCellItemSettings(compat, offlineServices(),
                stack -> "extendedae:void_cell", () -> instantOpening(new StubVoidCellMenu()));
        // 游戏没把模式切过去：发包后读回一直是 trash，按未生效收场，不冒充已切换。
        Action change = settings.change(0, Map.of("mode", "singularity"), Permissions.DEFAULT).orElseThrow();
        ActionStatus status = runUntilDone(change, 200);
        assertInstanceOf(ActionStatus.Failed.class, status);
        assertEquals(List.of("set"), sent);
        assertEquals("trash", reads.openVoidCellMenu().orElseThrow().modeName());
    }

    @Test
    void voidCellMenuLayoutProofIsConfigOnlyWindow() {
        ExtendedAeSemanticsLayout layout = new ExtendedAeSemanticsLayout(new ExtendedAeReads() {
            @Override public List<Integer> enabledSlotsOf(Player player, String semanticId) { return List.of(); }
            @Override public List<Integer> allSlotsOf(Player player, String semanticId) { return List.of(); }
        });
        MenuLayoutProof proof = layout;
        assertTrue(proof.menuTypes().contains("extendedae:void_cell"), "虚空元件配置窗要在登记的菜单类型里");
        List<Integer> playerSlots = new ArrayList<>();
        for (int i = 0; i < 36; i++) playerSlots.add(i);
        MenuSlots slots = voidCellMenuSlots();
        MenuLayout.Supported supported = assertInstanceOf(MenuLayout.Supported.class,
                layout.classify(slots, playerSlots, List.of()), "虚空元件配置窗应证明为纯配置界面");
        assertTrue(supported.containerSlots().isEmpty(), "配置窗容器侧是空集合");
        assertEquals(36, supported.playerSlots().size());
        // 不是 36 格角色背包的菜单拒绝证明。
        assertInstanceOf(MenuLayout.Unsupported.class, layout.classify(slots, playerSlots.subList(0, 27), List.of()));
    }

    @Test
    void infinityCellSettingsExposeRecordAndDrainAsReadOnly() {
        ExtendedAeReads reads = new ExtendedAeReads() {
            @Override public Optional<UnlimitedCellView> unlimitedCellItem(ItemStack stack) {
                return Optional.of(new UnlimitedCellView("minecraft:water", 8.0));
            }
        };
        ExtendedAeCompat compat = new ExtendedAeCompat(reads);
        UnlimitedCellItemSettings settings = new UnlimitedCellItemSettings(compat,
                stack -> "extendedae:infinity_water_cell");
        var machineSettings = settings.settings(new ItemStack(Items.BUCKET));
        assertEquals(2, machineSettings.size());
        assertEquals("minecraft:water", machineSettings.get(0).value());
        assertEquals("8", machineSettings.get(1).value());
        // 两块无限元件都没有可配置项。
        assertTrue(settings.change(0, Map.of("record", "minecraft:lava"), Permissions.DEFAULT).isEmpty());
    }

    @Test
    void specialCellsAreNotRegisteredAsCarriedBackpackOrItemSource() {
        CompatRegistry registry = CompatRegistry.load(List.of(
                new SupportedMod<>(ExtendedAeCompat.MOD_ID, "AE2 扩展",
                        new VerifiedVersions("1.21-2.2.33", "1.21-2.3"), () -> new ExtendedAeCompat(ExtendedAeReads.NONE))),
                loaderWith(Map.of(ExtendedAeCompat.MOD_ID, "1.21-2.2.33")));
        PlayerServices services = offlineServices();
        assertEquals(2, registry.itemSettings(services).size(), "虚空元件与无限元件各一份物品设置");
        assertTrue(registry.carriedBackpacks(services).isEmpty(), "三件都不是便携元件，不进随身背包");
        assertTrue(registry.itemSources(services).isEmpty(), "没有随身可开的存储界面，不进物品来源");
    }

    @Test
    void knowledgeIndexDescribesSpecialCellsAndLinksThreeItems() {
        ExtendedAeKnowledge knowledge = new ExtendedAeKnowledge();
        KnowledgeDocument doc = knowledge.read(ExtendedAeKnowledge.INDEX);
        assertTrue(doc.text().contains("三件特殊存储元件"), "知识页要有专门一节");
        assertTrue(doc.text().contains("extendedae:void_cell"));
        assertTrue(doc.text().contains("extendedae:infinity_water_cell"));
        assertTrue(doc.text().contains("extendedae:infinity_cobblestone_cell"));
        assertTrue(doc.text().contains("空清单什么都不销毁"));
        assertTrue(doc.text().contains("化学品"), "装了应用机械时化学品不销毁要写清");
        assertTrue(doc.text().contains("不能进充能器"));
        for (String id : List.of("extendedae:void_cell", "extendedae:infinity_water_cell",
                "extendedae:infinity_cobblestone_cell")) {
            assertFalse(knowledge.entriesAbout(id).isEmpty(), id + " 要挂接知识页");
        }
    }

    private static MenuSlots voidCellMenuSlots() {
        return new MenuSlots() {
            @Override public String menuTypeId() { return "extendedae:void_cell"; }
            @Override public int slotCount() { return 36; }
            @Override public boolean playerBacked(int slot) { return true; }
            @Override public int playerInventoryIndex(int slot) { return slot; }
        };
    }

    /** 替身开窗：一 tick 就开好，给一个可关的界面。 */
    private static MenuOpening instantOpening(OpenedMenu menu) {
        return new MenuOpening() {
            @Override public Optional<OpenedMenu> opened() { return Optional.of(menu); }
            @Override public ActionStatus tick(TickContext tick) { return ActionStatus.done(); }
            @Override public String describe() { return "替身开窗"; }
        };
    }

    /** 替身的虚空元件配置界面：无容器槽，可关。 */
    private static final class StubVoidCellMenu implements OpenedMenu {
        private boolean closed;

        @Override public Optional<MenuContent.Reading> reading() { return Optional.empty(); }
        @Override public boolean busy() { return false; }
        @Override public boolean cursorEmpty() { return true; }
        @Override public SlotSnapshot cursor() { return SlotSnapshot.empty(); }
        @Override public boolean quickMove(int slotId) { return true; }
        @Override public boolean click(int slotId, int button) { return true; }
        @Override public void noteCursorTakenFrom(int slotId) { }
        @Override public void abandon() { closed = true; }
        @Override public Action closing() {
            return new Action() {
                @Override public ActionStatus tick(TickContext tick) { closed = true; return ActionStatus.done(); }
                @Override public String describe() { return "关上虚空元件配置窗"; }
            };
        }
    }

    private static String valueOf(List<MachineSetting> settings, String key) {
        return settings.stream().filter(s -> s.key().equals(key)).findFirst().orElseThrow().value();
    }

    private static List<String> choicesOf(List<MachineSetting> settings, String key) {
        return settings.stream().filter(s -> s.key().equals(key)).findFirst().orElseThrow().choices();
    }

    private static ActionStatus runUntilDone(Action action, int maxTicks) {
        TickContext tick = TickContext.of(1L, null);
        for (int i = 0; i < maxTicks; i++) {
            ActionStatus status = action.tick(tick);
            if (!(status instanceof ActionStatus.Running)) return status;
        }
        return ActionStatus.running();
    }

    private static LoaderEnvironment loaderWith(Map<String, String> versions) {
        return new LoaderEnvironment() {
            @Override public String loaderName() { return "neoforge"; }
            @Override public boolean isModLoaded(String modId) { return versions.containsKey(modId); }
            @Override public Optional<String> modVersion(String modId) { return Optional.ofNullable(versions.get(modId)); }
            @Override public Path gameDirectory() { return Path.of("."); }
            @Override public Path configDirectory() { return Path.of("."); }
            @Override public boolean isDevelopment() { return true; }
            @Override public FurnaceFuels furnaceFuels() { return itemId -> 0; }
        };
    }

    private static PlayerServices offlineServices() {
        Protection protection = new Protection((dimension, x, y, z) -> Optional.empty(), List::of,
                name -> Optional.empty(), "self");
        GearChanges noGear = new GearChanges() {
            @Override public Optional<Action> wear(String itemId, GearSlotName slot) { return Optional.empty(); }
            @Override public Optional<Action> takeOff(GearSlotName slot) { return Optional.empty(); }
        };
        BackpackView emptyBackpack = new BackpackView() {
            @Override public List<BackpackStack> stacks() { return List.of(); }
            @Override public int usedSlots() { return 0; }
            @Override public int totalSlots() { return 36; }
        };
        return new PlayerServices(() -> null, (target, permissions) -> null, new Interactions(null),
                itemId -> Optional.empty(), noGear, inner -> inner, (request, permissions) -> null, protection,
                itemId -> Set.of(), MenuLayouts.VANILLA, new BlockScanService(), ServerReads.NONE, emptyBackpack,
                DigToolRule.HELD);
    }
}
