// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.create;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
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
import org.maiwithu.maicraft.ability.machine.spi.MachineSetting;
import org.maiwithu.maicraft.behavior.interaction.Interactions;
import org.maiwithu.maicraft.behavior.inventory.hands.GearChanges;
import org.maiwithu.maicraft.behavior.menu.layout.MenuLayouts;
import org.maiwithu.maicraft.behavior.permission.Protection;
import org.maiwithu.maicraft.behavior.spi.PlayerServices;
import org.maiwithu.maicraft.compat.create.CreateClipboards.Content;
import org.maiwithu.maicraft.compat.create.CreateClipboards.Entry;
import org.maiwithu.maicraft.game.interaction.DigToolRule;
import org.maiwithu.maicraft.game.player.BackpackStack;
import org.maiwithu.maicraft.game.player.BackpackView;
import org.maiwithu.maicraft.game.player.GearSlotName;
import org.maiwithu.maicraft.game.serverlink.ServerReads;
import org.maiwithu.maicraft.game.world.BlockScanService;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 剪贴板读写的离线判断测试：读回字段表、条目清单的折算（整份替换分页、逐条勾选只动勾选位、清除已勾、清空）、
 * 写法核对与只读拒写。读写动作本身经替身接口挡在外面，这里只测判断。
 */
class CreateClipboardSettingsTest {

    @BeforeAll
    static void boot() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static final Entry BREAD = new Entry(false, "买面包", null, 0);
    private static final Entry TORCH = new Entry(false, "买火把", "minecraft:torch", 32);
    private static final Entry DONE = new Entry(true, "交货", null, 0);

    private static Content content(Entry... entries) {
        return CreateClipboardSettings.replaceAll(CreateClipboardSettings.emptyContent(), List.of(entries));
    }

    /** 内容一定的剪贴板替身：读什么都给这份。 */
    private static CreateClipboardSettings settingsWith(Content given) {
        return new CreateClipboardSettings(new CreateClipboards() {
            @Override public Optional<Content> content(ItemStack stack) { return Optional.of(given); }

            @Override public void submitEdit(Player player, int hotbarSlot, Content content) { }
        }, stubServices());
    }

    /** 不在世界里的玩家行为：动作替身哪里都到不了，只够建出设置判断。 */
    private static PlayerServices stubServices() {
        Protection nobodyOwns = new Protection((dimension, x, y, z) -> Optional.empty(), List::of,
                name -> Optional.empty(), "self");
        Action done = new Action() {
            @Override public ActionStatus tick(TickContext tick) { return ActionStatus.done(); }

            @Override public String describe() { return "替身动作"; }
        };
        return new PlayerServices(() -> null, (target, permissions) -> done, new Interactions(null),
                itemId -> Optional.of(done), new GearChanges() {
                    @Override public Optional<Action> wear(String itemId, GearSlotName slot) { return Optional.empty(); }

                    @Override public Optional<Action> takeOff(GearSlotName slot) { return Optional.empty(); }
                }, inner -> inner, (request, permissions) -> done, nobodyOwns, itemId -> Set.of(),
                MenuLayouts.VANILLA, new BlockScanService(), ServerReads.NONE,
                new BackpackView() {
                    @Override public List<BackpackStack> stacks() { return List.of(); }

                    @Override public int usedSlots() { return 0; }

                    @Override public int totalSlots() { return 36; }
                }, DigToolRule.HELD);
    }

    private static Map<String, String> valuesOf(CreateClipboardSettings settings) {
        Map<String, String> values = new LinkedHashMap<>();
        for (MachineSetting setting : settings.settings(new ItemStack(Items.STONE))) {
            values.put(setting.key(), setting.value());
        }
        return values;
    }

    // ---------- 读：字段表 ----------

    @Test
    void 读回给全字段表() {
        Map<String, String> values = valuesOf(settingsWith(content(BREAD, TORCH, DONE)));
        assertEquals("[{\"text\":\"买面包\",\"checked\":false},{\"text\":\"买火把\",\"checked\":false,"
                        + "\"amount\":32,\"icon\":\"minecraft:torch\"},{\"text\":\"交货\",\"checked\":true}]",
                values.get("entries"));
        assertEquals("false", values.get("read_only"));
        assertEquals("1", values.get("pages"));
        assertEquals("1", values.get("page"));
        assertEquals("unchecked", values.get("entry.1"));
        assertEquals("unchecked", values.get("entry.2"));
        assertEquals("checked", values.get("entry.3"));
        assertTrue(values.containsKey("operation"));
    }

    @Test
    void 空剪贴板按空给不报错() {
        Map<String, String> values = valuesOf(settingsWith(CreateClipboardSettings.emptyContent()));
        assertEquals("[]", values.get("entries"));
        assertEquals("false", values.get("read_only"));
        assertEquals("0", values.get("pages"));
        assertEquals("0", values.get("page"));
    }

    @Test
    void 只读标记如实给() {
        Content printed = new Content(List.of(List.of(DONE)), true, 0);
        CreateClipboardSettings settings = settingsWith(printed);
        Map<String, String> values = valuesOf(settings);
        assertEquals("true", values.get("read_only"));
        // 只读的说明里写明拒写原因，让调用方不用试一次才知道
        assertTrue(settings.settings(new ItemStack(Items.STONE)).stream()
                .filter(setting -> setting.key().equals("read_only")).findFirst().get().description().contains("拒写"));
    }

    // ---------- 写：折算 ----------

    @Test
    void 整份替换按每页十二条分页() {
        List<Entry> many = new ArrayList<>();
        for (int i = 1; i <= 25; i++) many.add(new Entry(false, "第" + i + "条", null, 0));
        Content rewritten = CreateClipboardSettings.replaceAll(CreateClipboardSettings.emptyContent(), many);
        assertEquals(3, rewritten.pages().size());
        assertEquals(12, rewritten.pages().get(0).size());
        assertEquals(12, rewritten.pages().get(1).size());
        assertEquals(1, rewritten.pages().get(2).size());
    }

    @Test
    void 整份替换翻开只读并把翻页收紧到还存在的页() {
        Content old = new Content(List.of(List.of(BREAD), List.of(TORCH)), true, 1);
        Content rewritten = CreateClipboardSettings.replaceAll(old, List.of(BREAD));
        assertFalse(rewritten.readOnly());
        assertEquals(1, rewritten.pages().size());
        // 原来翻到第 2 页（下标 1），只剩一页时收紧到最后一页（下标 0）
        assertEquals(0, rewritten.previouslyOpenedPage());
    }

    @Test
    void 勾选只动勾选位不动文字图标数量() {
        Content rewritten = CreateClipboardSettings.toggled(content(BREAD, TORCH), 2, true).get();
        assertTrue(rewritten.entry(2).get().checked());
        assertEquals("买火把", rewritten.entry(2).get().text());
        assertEquals("minecraft:torch", rewritten.entry(2).get().iconItem());
        assertEquals(32, rewritten.entry(2).get().itemAmount());
        assertFalse(rewritten.entry(1).get().checked());
        // 编号页与页连着数：第 3 条在第二页也能勾到
        Content acrossPages = CreateClipboardSettings.replaceAll(CreateClipboardSettings.emptyContent(),
                List.of(BREAD, TORCH, DONE));
        assertTrue(CreateClipboardSettings.toggled(acrossPages, 3, true).get().entry(3).get().checked());
        // 越界给空
        assertTrue(CreateClipboardSettings.toggled(content(BREAD), 2, true).isEmpty());
    }

    @Test
    void 清除已勾保留没勾的() {
        Content rewritten = CreateClipboardSettings.withoutChecked(content(DONE, BREAD, DONE, TORCH));
        assertEquals(List.of(BREAD, TORCH), CreateClipboardSettings.flattened(rewritten));
        assertEquals(1, rewritten.pages().size());
    }

    @Test
    void 清空回到一份不剩() {
        Content cleared = CreateClipboardSettings.replaceAll(content(BREAD), List.of());
        assertEquals(0, cleared.totalCount());
        assertTrue(cleared.pages().isEmpty());
    }

    // ---------- 写法核对：holds ----------

    @Test
    void entries按结构核对不比字符串原样() {
        CreateClipboardSettings settings = settingsWith(content(BREAD, TORCH));
        ItemStack any = new ItemStack(Items.STONE);
        // 键顺序不同、缺省字段补齐也算一致
        assertTrue(settings.holds(any, "entries", "[{\"checked\":false,\"text\":\"买面包\"},"
                + "{\"text\":\"买火把\",\"icon\":\"minecraft:torch\",\"amount\":32}]"));
        assertFalse(settings.holds(any, "entries", "[{\"text\":\"买面包\"}]"));
        assertFalse(settings.holds(any, "entries", "不是数组"));
    }

    @Test
    void 逐条勾选与清理操作按现状核对() {
        CreateClipboardSettings settings = settingsWith(content(BREAD, DONE));
        ItemStack any = new ItemStack(Items.STONE);
        assertTrue(settings.holds(any, "entry.1", "unchecked"));
        assertTrue(settings.holds(any, "entry.2", "checked"));
        assertFalse(settings.holds(any, "entry.3", "checked"));
        // 还有勾着的条目时清除已勾不算写成，清空也不算写成
        assertFalse(settings.holds(any, "operation", "clear_checked"));
        assertFalse(settings.holds(any, "operation", "clear"));
        // 一份不剩时两种清理都算已经达成
        CreateClipboardSettings allClear = settingsWith(content());
        ItemStack empty = new ItemStack(Items.STONE);
        assertTrue(allClear.holds(empty, "operation", "clear"));
        assertTrue(allClear.holds(empty, "operation", "clear_checked"));
    }

    // ---------- 写法折算：write ----------

    @Test
    void 写法折成对内容的改写() {
        Content given = content(BREAD, DONE);
        // 整份替换
        Content rewritten = CreateClipboardSettings.write("entries", "[{\"text\":\"新条目\"}]")
                .get().change().apply(given, ItemStack.EMPTY).get();
        assertEquals(List.of(new Entry(false, "新条目", null, 0)), CreateClipboardSettings.flattened(rewritten));
        // 逐条勾选
        Content toggled = CreateClipboardSettings.write("entry.1", "checked")
                .get().change().apply(given, ItemStack.EMPTY).get();
        assertTrue(toggled.entry(1).get().checked());
        // 认不了的键与值给空
        assertTrue(CreateClipboardSettings.write("entry.1", "是").isEmpty());
        assertTrue(CreateClipboardSettings.write("不认识", "checked").isEmpty());
        assertTrue(CreateClipboardSettings.write("operation", "别的").isEmpty());
        assertTrue(CreateClipboardSettings.write("entries", "[{\"text\":\"\"}]").isEmpty());
    }

    // ---------- 拒写与没写成 ----------

    @Test
    void 只读清单三种写法都拒并给玩家常识的原因() {
        Content printed = new Content(List.of(List.of(BREAD)), true, 0);
        Map<String, String> writes = Map.of(
                "entries", "[{\"text\":\"改它\"}]",
                "entry.1", "checked",
                "operation", "clear");
        for (Map.Entry<String, String> write : writes.entrySet()) {
            // 写法折算本身不拦；拦在发出去之前，拒写判断读内容给同一句原因
            assertTrue(CreateClipboardSettings.write(write.getKey(), write.getValue()).isPresent());
            Optional<Problem> refusal = CreateClipboardSettings.readOnlyRefusal(printed);
            assertTrue(refusal.isPresent());
            assertTrue(refusal.get().message().contains("只读清单"));
            assertTrue(refusal.get().message().contains("照单备料"));
        }
        assertTrue(CreateClipboardSettings.readOnlyRefusal(content(BREAD)).isEmpty());
    }

    @Test
    void 没写成的判断输入是读回与想写的条目清单() {
        Content written = content(BREAD);
        // 服务端没收时读回还是旧内容，与想写的对不上；写成了每条都对得上
        assertFalse(CreateClipboardSettings.entriesMatch(content(), List.of(BREAD)));
        assertTrue(CreateClipboardSettings.entriesMatch(written, List.of(BREAD)));
        // JSON 写法与结构写法走同一个判断
        assertTrue(CreateClipboardSettings.entriesMatch(written, "[{\"text\":\"买面包\",\"checked\":false}]"));
    }
}
