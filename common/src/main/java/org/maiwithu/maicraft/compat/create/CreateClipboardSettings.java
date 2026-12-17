// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.create;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;

import org.maiwithu.maicraft.ability.machine.spi.ItemSettings;
import org.maiwithu.maicraft.ability.machine.spi.MachineSetting;
import org.maiwithu.maicraft.behavior.inventory.hands.ClientMovesToMainhand;
import org.maiwithu.maicraft.behavior.spi.PlayerServices;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.Interruptibility;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 机械动力剪贴板的读与写（归 machine_configure / machine_inspect 对手上物品设置）。
 * 读：客户端直读物品数据组件，每页每条目的勾选、文字、图标与数量、只读标记、上次翻到的页都如实给。
 * 写：整份替换（entries）、逐条勾选（entry.N）、清除已勾（clear_checked）、清空（clear），
 * 都折成一份完整内容经 Create 自己的编辑包发回，发完读回核对一致才算写成；
 * 只读清单（蓝图加农炮打印的材料清单）拒写——界面上就改不动，照单备料或换一只空白剪贴板。
 * 类别：C 玩家常识（打印出来的清单不涂改）。
 */
final class CreateClipboardSettings implements ItemSettings {

    static final String CLIPBOARD = CreateMachineCatalog.MOD_ID + ":clipboard";
    static final String ENTRIES = "entries";
    static final String READ_ONLY = "read_only";
    static final String PAGE = "page";
    static final String PAGES = "pages";
    static final String OPERATION = "operation";
    static final String ENTRY_PREFIX = "entry.";
    static final String CHECKED = "checked";
    static final String UNCHECKED = "unchecked";
    static final String CLEAR = "clear";
    static final String CLEAR_CHECKED = "clear_checked";
    /** Create 界面一页放得下的条目数：写多了自动开新页。类别：游戏事实（ClipboardScreen）。 */
    static final int PER_PAGE = 12;

    private final CreateClipboards clipboard;
    private final PlayerServices services;

    CreateClipboardSettings(CreateClipboards clipboard, PlayerServices services) {
        this.clipboard = Objects.requireNonNull(clipboard, "clipboard");
        this.services = Objects.requireNonNull(services, "services");
    }

    @Override public boolean covers(ItemStack stack) {
        return idOf(stack).equals(CLIPBOARD);
    }

    @Override public List<MachineSetting> settings(ItemStack stack) {
        CreateClipboards.Content content = clipboard.content(stack).orElseGet(CreateClipboardSettings::emptyContent);
        List<MachineSetting> out = new ArrayList<>();
        out.add(setting(ENTRIES, entriesJson(flattened(content)),
                "整份条目（JSON 数组）：每项 text 必填，checked、amount、icon 可选；写它就是整份替换"));
        out.add(setting(READ_ONLY, String.valueOf(content.readOnly()),
                content.readOnly() ? "只读清单（多半是蓝图加农炮打印的材料清单），拒写：照单备料或换一只空白剪贴板" : "false 可写"));
        out.add(setting(PAGES, String.valueOf(content.pages().size()), "自动分页：每页 " + PER_PAGE + " 条"));
        out.add(setting(PAGE, String.valueOf(openedPage(content)), "上次翻到第几页（从 1 起）"));
        for (int i = 1; i <= content.totalCount(); i++) {
            CreateClipboards.Entry entry = content.entry(i).get();
            out.add(setting(ENTRY_PREFIX + i, entry.checked() ? CHECKED : UNCHECKED,
                    "第 " + i + " 条的勾选位：写 checked 勾上、unchecked 取消"));
        }
        out.add(setting(OPERATION, "", "清理操作：写 clear 清空整份回到空白，写 clear_checked 删掉所有已勾条目（没勾的留着）"));
        return out;
    }

    // entries 写法与读法同形，但要按结构比：每条的文字、勾选、图标、数量都对得上才算写成，不比字符串原样。
    @Override public boolean holds(ItemStack stack, String key, String wanted) {
        CreateClipboards.Content content = clipboard.content(stack).orElseGet(CreateClipboardSettings::emptyContent);
        if (key.equals(ENTRIES)) {
            return entriesMatch(content, wanted);
        }
        if (isEntryKey(key)) {
            Optional<CreateClipboards.Entry> entry = content.entry(entryIndex(key));
            return entry.isPresent() && wanted.equals(entry.get().checked() ? CHECKED : UNCHECKED);
        }
        if (key.equals(OPERATION)) {
            // 清空写成了 = 一条都不剩；清除已勾写成了 = 没有勾着的条目了。
            if (wanted.equals(CLEAR)) return content.totalCount() == 0;
            if (wanted.equals(CLEAR_CHECKED)) return noneChecked(content);
            return false;
        }
        return ItemSettings.super.holds(stack, key, wanted);
    }

    @Override public Optional<Action> change(int inventorySlot, Map<String, String> wanted, Permissions permissions) {
        List<Write> writes = new ArrayList<>();
        for (Map.Entry<String, String> entry : wanted.entrySet()) {
            Optional<Write> parsed = write(entry.getKey(), entry.getValue());
            if (parsed.isEmpty()) return Optional.empty();
            writes.add(parsed.get());
        }
        return Optional.of(new Editing(inventorySlot, writes));
    }

    /** 一项写法折成对内容的一次改写；认不了的键或值给空。 */
    static Optional<Write> write(String key, String value) {
        if (key.equals(ENTRIES)) {
            List<CreateClipboards.Entry> entries;
            try {
                entries = parseEntries(value);
            } catch (IllegalArgumentException broken) {
                return Optional.empty();
            }
            return Optional.of(new Write("整份写 " + entries.size() + " 条", (content, held) ->
                    Optional.of(replaceAll(content, entries))));
        }
        if (key.equals(OPERATION)) {
            if (value.equals(CLEAR)) {
                return Optional.of(new Write("清空整份", (content, held) ->
                        Optional.of(new CreateClipboards.Content(List.of(), false, 0))));
            }
            if (value.equals(CLEAR_CHECKED)) {
                return Optional.of(new Write("清除已勾条目", (content, held) -> Optional.of(withoutChecked(content))));
            }
            return Optional.empty();
        }
        if (isEntryKey(key)) {
            int index = entryIndex(key);
            boolean checked = value.equals(CHECKED);
            if (!checked && !value.equals(UNCHECKED)) return Optional.empty();
            return Optional.of(new Write("第 " + index + " 条" + (checked ? "勾上" : "取消勾选"), (content, held) ->
                    toggled(content, index, checked)));
        }
        return Optional.empty();
    }

    /** 一项写法：看着现在的内容算出改后的一份；改不动的（条目编号越界）给一句原因。 */
    record Write(String what, ContentChange change) {

        /** 对现在内容的一次改写；改不动给空。 */
        interface ContentChange {
            Optional<CreateClipboards.Content> apply(CreateClipboards.Content content, ItemStack held);
        }
    }

    // ---------- 纯函数：条目的折算与核对，离线可测 ----------

    /** 空剪贴板的内容：没有内容组件的也按这份给。 */
    static CreateClipboards.Content emptyContent() {
        return new CreateClipboards.Content(List.of(), false, 0);
    }

    /**
     * 只读清单的拒写：界面上就改不动，是玩家常识（打印出来的材料清单不涂改），三种写法都拦在发出去之前。
     * 类别：C 玩家常识。
     */
    static Optional<Problem> readOnlyRefusal(CreateClipboards.Content content) {
        return content.readOnly() ? Optional.of(Problem.of(Problem.Kind.INVALID_PARAMETER,
                "只读清单（多半是蓝图加农炮打印的材料清单），改不了：照单备料，或换一只空白剪贴板"))
                : Optional.empty();
    }

    /** 整份替换成这份条目：重新分页，翻页记录收紧到还存在的页。 */
    static CreateClipboards.Content replaceAll(CreateClipboards.Content old, List<CreateClipboards.Entry> entries) {
        List<List<CreateClipboards.Entry>> pages = paginate(entries);
        int opened = pages.isEmpty() ? 0 : Math.min(old.previouslyOpenedPage(), pages.size() - 1);
        return new CreateClipboards.Content(pages, false, opened);
    }

    /** 全部条目按每页 PER_PAGE 条分页：超出的自动开新页，空清单没有页。 */
    static List<List<CreateClipboards.Entry>> paginate(List<CreateClipboards.Entry> entries) {
        List<List<CreateClipboards.Entry>> pages = new ArrayList<>();
        for (int i = 0; i < entries.size(); i += PER_PAGE) {
            pages.add(new ArrayList<>(entries.subList(i, Math.min(i + PER_PAGE, entries.size()))));
        }
        return pages;
    }

    /** 勾选或取消第 index 条（从 1 起）：只动那一条的勾选位，文字、图标、数量都不动；越界给空。 */
    static Optional<CreateClipboards.Content> toggled(CreateClipboards.Content content, int index, boolean checked) {
        if (index < 1 || index > content.totalCount()) return Optional.empty();
        List<List<CreateClipboards.Entry>> pages = new ArrayList<>();
        int seen = 0;
        for (List<CreateClipboards.Entry> page : content.pages()) {
            List<CreateClipboards.Entry> rewritten = new ArrayList<>();
            for (CreateClipboards.Entry entry : page) {
                seen++;
                rewritten.add(seen == index ? new CreateClipboards.Entry(checked, entry.text(),
                        entry.iconItem(), entry.itemAmount()) : entry);
            }
            pages.add(rewritten);
        }
        return Optional.of(new CreateClipboards.Content(pages, content.readOnly(), content.previouslyOpenedPage()));
    }

    /** 删掉所有已勾的条目，没勾的留着，页跟着收紧——界面右上角那把扫帚。 */
    static CreateClipboards.Content withoutChecked(CreateClipboards.Content content) {
        List<CreateClipboards.Entry> kept = new ArrayList<>();
        for (List<CreateClipboards.Entry> page : content.pages()) {
            for (CreateClipboards.Entry entry : page) {
                if (!entry.checked()) kept.add(entry);
            }
        }
        return replaceAll(content, kept);
    }

    /** 现在的内容与想写的条目清单（JSON 写法）是不是一致。 */
    static boolean entriesMatch(CreateClipboards.Content content, String wantedJson) {
        List<CreateClipboards.Entry> wanted;
        try {
            wanted = parseEntries(wantedJson);
        } catch (IllegalArgumentException broken) {
            return false;
        }
        return flattened(content).equals(wanted);
    }

    /** 现在的内容与这份条目是不是一致：每条的文字、勾选、图标、数量都对得上。 */
    static boolean entriesMatch(CreateClipboards.Content content, List<CreateClipboards.Entry> wanted) {
        return flattened(content).equals(wanted);
    }

    /** 有没有勾着的条目。 */
    static boolean noneChecked(CreateClipboards.Content content) {
        for (List<CreateClipboards.Entry> page : content.pages()) {
            for (CreateClipboards.Entry entry : page) {
                if (entry.checked()) return false;
            }
        }
        return true;
    }

    /** 读回给 LLM 的条目清单（JSON 数组）：checked 一直给，amount 与 icon 没记的不给。 */
    static String entriesJson(List<CreateClipboards.Entry> entries) {
        JsonArray array = new JsonArray();
        for (CreateClipboards.Entry entry : entries) {
            JsonObject item = new JsonObject();
            item.addProperty("text", entry.text());
            item.addProperty("checked", entry.checked());
            if (entry.itemAmount() > 0) item.addProperty("amount", entry.itemAmount());
            if (entry.iconItem() != null && !entry.iconItem().isEmpty()) item.addProperty("icon", entry.iconItem());
            array.add(item);
        }
        return array.toString();
    }

    /**
     * LLM 写的条目清单换成条目：每项 text 必填且不能空，checked 缺省 false、amount 缺省 0、icon 缺省没有；
     * 形状不对的给出能看懂的原因。
     */
    static List<CreateClipboards.Entry> parseEntries(String json) {
        if (json == null || json.isBlank()) return List.of();
        JsonElement parsed = JsonParser.parseString(json.trim());
        if (!parsed.isJsonArray()) throw new IllegalArgumentException("entries 要是 JSON 数组");
        List<CreateClipboards.Entry> out = new ArrayList<>();
        for (JsonElement element : parsed.getAsJsonArray()) {
            if (!element.isJsonObject()) throw new IllegalArgumentException("entries 每项要是一个对象（带 text）");
            JsonObject item = element.getAsJsonObject();
            if (!item.has("text") || !item.get("text").isJsonPrimitive()
                    || item.get("text").getAsString().isBlank()) {
                throw new IllegalArgumentException("entries 每项要有非空的 text");
            }
            boolean checked = item.has("checked") && item.get("checked").getAsBoolean();
            int amount = item.has("amount") ? item.get("amount").getAsInt() : 0;
            String icon = item.has("icon") && !item.get("icon").getAsString().isBlank()
                    ? item.get("icon").getAsString() : null;
            out.add(new CreateClipboards.Entry(checked, item.get("text").getAsString(), icon, Math.max(0, amount)));
        }
        return out;
    }

    /** 上次翻到第几页（从 1 起，按还存在的页收紧）；空剪贴板是 0。 */
    static int openedPage(CreateClipboards.Content content) {
        return content.pages().isEmpty() ? 0
                : Math.min(content.previouslyOpenedPage(), content.pages().size() - 1) + 1;
    }

    /** 全部条目按页连着摊平。 */
    static List<CreateClipboards.Entry> flattened(CreateClipboards.Content content) {
        List<CreateClipboards.Entry> out = new ArrayList<>();
        for (List<CreateClipboards.Entry> page : content.pages()) out.addAll(page);
        return out;
    }

    private static boolean isEntryKey(String key) {
        return key.startsWith(ENTRY_PREFIX) && key.length() > ENTRY_PREFIX.length()
                && key.substring(ENTRY_PREFIX.length()).chars().allMatch(Character::isDigit);
    }

    private static int entryIndex(String key) {
        return Integer.parseInt(key.substring(ENTRY_PREFIX.length()));
    }

    private static MachineSetting setting(String key, String value, String doc) {
        return new MachineSetting(key, value, List.of(), doc);
    }

    private static String idOf(ItemStack stack) {
        return stack.isEmpty() ? "" : BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
    }

    /** 那只剪贴板的一次改写：把内容折成完整一份、经编辑包发回、读回核对一致才算写成。 */
    private final class Editing implements Action {
        private enum Stage { HAND, SEND, VERIFY, FINISHED }

        /** 发包后等服务端把改好的物品同步回来的期限（刻）：服务端核完才落进物品，同步要一两刻。 */
        private static final int READBACK_TICKS = 20;

        private final int inventorySlot;
        private final Deque<Write> pending;
        private Stage stage = Stage.HAND;
        private Action current;
        /** 这一步想写成的内容；页空了是清空（服务端移除内容组件）。 */
        private CreateClipboards.Content expected;
        private int verifyWaited;
        private Problem problem;

        Editing(int inventorySlot, List<Write> writes) {
            this.inventorySlot = inventorySlot;
            this.pending = new ArrayDeque<>(writes);
        }

        @Override public ActionStatus tick(TickContext context) {
            PlayerContext player = context.player();
            if (player == null || player.player() == null) return ActionStatus.running();
            return switch (stage) {
                case HAND -> run(context, () -> toHand(player.player()), Stage.SEND, "没能把剪贴板拿到主手");
                case SEND -> send(player);
                case VERIFY -> verify(player);
                case FINISHED -> problem == null ? ActionStatus.done() : ActionStatus.failed(problem);
            };
        }

        // 那只剪贴板拿到主手：已在主手不动；主背包的换到选中的快捷栏格；别处按物品找。
        private Action toHand(Player self) {
            int selected = self.getInventory().selected;
            if (inventorySlot == selected) return null;
            if (inventorySlot >= 9 && inventorySlot <= 35) {
                return new ClientMovesToMainhand(services.context())
                        .actionToHotbar(inventorySlot, selected, "把剪贴板拿到主手").orElse(null);
            }
            return services.toMainhand().moveToMainhand(idOf(self.getInventory().getItem(inventorySlot))).orElse(null);
        }

        private ActionStatus run(TickContext context, Supplier<Action> make, Stage next, String failed) {
            if (current == null) {
                current = make.get();
                if (current == null) {
                    stage = next;
                    return ActionStatus.progressed();
                }
            }
            ActionStatus status = current.tick(context);
            if (status instanceof ActionStatus.Running) return status;
            current.close();
            current = null;
            if (status instanceof ActionStatus.Failed broken) return finish(Problem.of(broken.problem().kind(),
                    failed + "：" + broken.problem().message()));
            stage = next;
            return ActionStatus.progressed();
        }

        // 一步写法：先看只读（C 类拒写），再把现在的内容折成改后的一份发回去；清空发 null 让服务端移除内容组件。
        private ActionStatus send(PlayerContext player) {
            if (problem != null) return finish(problem);
            Write write = pending.poll();
            if (write == null) {
                stage = Stage.FINISHED;
                return ActionStatus.done();
            }
            ItemStack held = player.player().getMainHandItem();
            if (!idOf(held).equals(CLIPBOARD)) {
                return finish(Problem.of(Problem.Kind.NEED_ITEM, "主手上不是剪贴板"));
            }
            CreateClipboards.Content now = clipboard.content(held).orElseGet(CreateClipboardSettings::emptyContent);
            // 只读清单拒写：界面上就改不动，写请求按玩家常识拒绝，不往服务端发。
            Optional<Problem> refusal = readOnlyRefusal(now);
            if (refusal.isPresent()) return finish(refusal.get());
            Optional<CreateClipboards.Content> changed = write.change().apply(now, held);
            if (changed.isEmpty()) {
                return finish(Problem.of(Problem.Kind.INVALID_PARAMETER, write.what() + "：条目编号超出了现有条目数"));
            }
            expected = changed.get();
            boolean clearing = expected.pages().isEmpty();
            clipboard.submitEdit(player.player(), player.player().getInventory().selected, clearing ? null : expected);
            stage = Stage.VERIFY;
            verifyWaited = 0;
            return ActionStatus.progressed();
        }

        // 读回核对：对上这一步才算写成；带点击事件的文字会被服务端整份丢弃（Create 的防骗结算），
        // 如实报没写成，不重写第二遍。
        private ActionStatus verify(PlayerContext player) {
            ItemStack held = player.player().getMainHandItem();
            CreateClipboards.Content now = clipboard.content(held).orElseGet(CreateClipboardSettings::emptyContent);
            boolean clearing = expected.pages().isEmpty();
            boolean matches = clearing ? now.totalCount() == 0 : entriesMatch(now, flattened(expected));
            if (!matches && ++verifyWaited < READBACK_TICKS) return ActionStatus.running();
            if (!matches) {
                return finish(Problem.of(Problem.Kind.NOT_POSSIBLE_HERE,
                        "剪贴板读回与想写的不一致，服务端没收（带点击事件的文字会被整份丢弃），没有重写"));
            }
            stage = Stage.SEND;
            return ActionStatus.progressed();
        }

        private ActionStatus finish(Problem reason) {
            problem = reason;
            stage = Stage.FINISHED;
            return ActionStatus.failed(reason);
        }

        @Override public void close() {
            if (current != null) current.close();
        }

        @Override public Interruptibility interruptibility() {
            return stage == Stage.SEND || stage == Stage.VERIFY ? Interruptibility.UNSAFE_TO_STOP : Interruptibility.WORKING;
        }

        @Override public String describe() {
            return switch (stage) {
                case HAND -> "把剪贴板拿到主手";
                case SEND -> pending.isEmpty() ? "写剪贴板" : pending.peek().what();
                case VERIFY -> "读回核对剪贴板内容";
                case FINISHED -> "剪贴板写完了";
            };
        }
    }
}
