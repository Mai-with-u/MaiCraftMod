// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.enderio;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import com.google.gson.JsonObject;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;

import org.maiwithu.maicraft.ability.machine.spi.ExchangePoint;
import org.maiwithu.maicraft.ability.machine.spi.FeedPlan;
import org.maiwithu.maicraft.ability.machine.spi.MachineFeeding;
import org.maiwithu.maicraft.ability.machine.spi.MachineRole;
import org.maiwithu.maicraft.ability.machine.spi.MachineSetting;
import org.maiwithu.maicraft.ability.machine.spi.MachineSettings;
import org.maiwithu.maicraft.ability.machine.spi.MachineState;
import org.maiwithu.maicraft.ability.machine.spi.MachineType;
import org.maiwithu.maicraft.behavior.acquire.spi.WantedItem;
import org.maiwithu.maicraft.behavior.recipe.ShownIngredient;
import org.maiwithu.maicraft.behavior.recipe.ShownRecipe;
import org.maiwithu.maicraft.behavior.inventory.containers.MenuFeed;
import org.maiwithu.maicraft.behavior.menu.ClientMenuOpening;
import org.maiwithu.maicraft.behavior.menu.MenuModAction;
import org.maiwithu.maicraft.behavior.menu.MenuOpening;
import org.maiwithu.maicraft.behavior.menu.MenuOutputLook;
import org.maiwithu.maicraft.behavior.spi.PlayerServices;
import org.maiwithu.maicraft.compat.MachineKind;
import org.maiwithu.maicraft.compat.MachineStateComposer;
import org.maiwithu.maicraft.compat.ServerDeviceReply;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.task.Action;

/**
 * EnderIO 合金炉：三种熔炼模式的加工机器，烧 FE 电，没电容一动不动。
 * 投料、收产物、切模式都点开它的界面；站外面只看得到方块 POWERED 与朝向，进度、储能、
 * 模式与格内容经服务端只读操作 enderio.machine 补。模式不对先切档，电容槽空了先把电容装进去。
 */
final class AlloySmelterMachineType implements MachineType, MachineFeeding, MachineSettings {

    /** 设置键：熔炼模式。值 furnace / all / alloys。 */
    static final String SETTING_MODE = "mode";

    private final AlloySmelterMachineCatalog.Kind kind;
    private final EnderIOCompat compat;
    private final EnderIODeviceReadings readings;
    private final PlayerServices services;
    /** 登记时就定下的公共信息：编号、名字、模组、角色、认领哪些方块；认方块与取世界由它回答。 */
    private final MachineKind machineKind;

    AlloySmelterMachineType(AlloySmelterMachineCatalog.Kind kind, EnderIOCompat compat,
            EnderIODeviceReadings readings, PlayerServices services) {
        this.kind = Objects.requireNonNull(kind, "kind");
        this.compat = Objects.requireNonNull(compat, "compat");
        this.readings = Objects.requireNonNull(readings, "readings");
        this.services = Objects.requireNonNull(services, "services");
        this.machineKind = new MachineKind(kind.id(), kind.name(), EnderIOCompat.MOD_ID,
                kind.role(), kind.blocks(), services);
    }

    @Override public String id() { return machineKind.id(); }

    @Override public String name() { return machineKind.name(); }

    @Override public String modId() { return machineKind.modId(); }

    @Override public MachineRole role() { return machineKind.role(); }

    @Override public boolean covers(BlockState state) {
        return machineKind.covers(state);
    }

    // 进出口：能量默认六面都能进（面模式 NONE）；料与产物都在界面里，站外面看不见。
    @Override public List<ExchangePoint> exchangePoints(BlockState state, BlockPos at) {
        List<ExchangePoint> points = new ArrayList<>();
        for (Direction side : Direction.values()) {
            points.add(new ExchangePoint(at, side, ExchangePoint.Medium.ENERGY, ExchangePoint.Flow.INPUT,
                    "默认这一面能进电（面配置没动过时六面都收）；面配置改动不在这期"));
        }
        points.add(new ExchangePoint(at, null, ExchangePoint.Medium.ITEM, ExchangePoint.Flow.INPUT,
                "输入三格在界面里：点开界面把料放进去，槽位顺序没有意义"));
        points.add(new ExchangePoint(at, null, ExchangePoint.Medium.ITEM, ExchangePoint.Flow.OUTPUT,
                "输出格在界面里且只出不进：点开界面把产物收走"));
        return List.copyOf(points);
    }

    @Override public MachineState state(BlockPos at) {
        Level level = machineKind.level();
        if (level == null) return MachineState.unknown("角色现在不在世界里，读不到合金炉");
        Optional<EnderIOReads.AlloySmelterView> found = compat.alloySmelterAt(level, at);
        if (found.isEmpty()) return MachineState.unknown("这一格读不到合金炉（没加载，或已经不是合金炉）");
        // 服务端读数不是当拍时写明数据时刻，不把几秒前的读数当现在的实况。
        EnderIODeviceReadings.Latest timed = readings.latest(at);
        return buildState(found.get(), timed.reply()).withTiming(timed.staleness());
    }

    /**
     * 纯函数：站外面看到的 POWERED 与朝向打底，服务端权威读数折进读数；没协商到服务端读数时
     * 写明进度、储能、模式与格内容读不到与原因，只给 POWERED 与朝向，不拿"要打开界面看"搪塞。
     */
    static MachineState buildState(EnderIOReads.AlloySmelterView view, Optional<JsonObject> serverReply) {
        Map<String, Object> readingsMap = new LinkedHashMap<>();
        readingsMap.put("facing", view.facing().getSerializedName());
        Optional<Boolean> capacitor = serverReply.flatMap(reply ->
                ServerDeviceReply.textList(reply, EnderIOReplyFields.SLOTS_CAPACITOR).map(list -> !list.isEmpty()));
        Optional<Long> energy = serverReply.flatMap(reply ->
                ServerDeviceReply.integer(reply, EnderIOReplyFields.ENERGY_STORED));
        // 有电容且有电才转：两样都读得到按读数判，读不到先按不缺电算，别把读不到说成停机。
        boolean powered = capacitor.isPresent() && energy.isPresent()
                ? capacitor.get() && energy.get() > 0 : true;
        boolean running = serverReply.flatMap(reply ->
                        ServerDeviceReply.text(reply, EnderIOReplyFields.ACTIVITY))
                .map("RUNNING"::equals).orElse(view.powered());
        serverReply.ifPresent(reply -> EnderIODeviceReadings.mergeReadings(reply, readingsMap));
        readingsMap.putIfAbsent("activity", running ? "RUNNING" : "IDLE");
        MachineState.Activity activity = MachineStateComposer.activity(powered, running);
        String note = "输出格只出不进，收产物点开界面搬；烧 FE 电，没电容不会干活";
        if (serverReply.isEmpty()) {
            note += "；进度、储能、模式与格内容读不到：服务器没装 MaiCraft 的 EnderIO 读数或没协商到，"
                    + "这里只有方块 POWERED 与朝向";
        }
        return new MachineState(activity, null,
                serverReply.flatMap(reply -> ServerDeviceReply.decimal(reply, EnderIOReplyFields.PROGRESS))
                        .orElse(null),
                List.of(), readingsMap, note);
    }

    // 出口在界面里，站外面读不到：产物清单以服务端读数的输出格为准。
    @Override public List<MachineState.Shown> output(BlockPos at) {
        Optional<JsonObject> reply = readings.latest(at).reply();
        if (reply.isEmpty()) return List.of();
        List<MachineState.Shown> shown = new ArrayList<>();
        for (EnderIODeviceReadings.MachineShown entry : EnderIODeviceReadings.outputsOf(reply.get())) {
            shown.add(new MachineState.Shown(entry.itemId(), entry.count()));
        }
        return List.copyOf(shown);
    }

    @Override public boolean outputVisible(BlockPos at) {
        return false;
    }

    @Override public Optional<MachineFeeding> feeding() {
        return Optional.of(this);
    }

    @Override public Optional<MachineSettings> settings() {
        return Optional.of(this);
    }

    @Override public FeedPlan plan(BlockPos at, ShownRecipe recipe,
            int batches, Permissions permissions) {
        List<FeedPlan.Entry> entries = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        // 电容检查排在主料前：读数或界面说电容槽空了，先让一只电容有着落再投料。
        Optional<Boolean> installed = capacitorInstalled(at);
        if (installed.isPresent() && !installed.get()) {
            // 拿不拿得到由备料那一步结算，这里按"能去拿"排；真拿不到时备料按缺东西收场。
            CapacitorPlan.Path path = CapacitorPlan.decide(false, carriedCapacitors() > 0, true)
                    .orElse(CapacitorPlan.Path.OBTAIN);
            notes.add(CapacitorPlan.noteOf(path));
            // 基础电容排第一笔：machine_run 备料会先把它弄到手，投料经界面放进电容槽。
            entries.add(new FeedPlan.Entry(CapacitorPlan.BASIC_CAPACITOR, 1, false));
        }
        // 槽位顺序没有意义：料按配方顺序列，哪个格收得下放哪个由界面结算。
        boolean smelting = AlloyModes.isSmeltingRecipe(recipe);
        for (ShownIngredient ingredient : recipe.inputs()) {
            Optional<WantedItem> wanted = MachineFeeding.wantedItemOf(ingredient);
            if (wanted.isEmpty()) continue;
            long count = (long) ingredient.amount() * batches;
            if (count > 0) {
                entries.add(new FeedPlan.Entry(wanted.get().specifier(),
                        (int) Math.min(Integer.MAX_VALUE, count), false));
            }
        }
        if (smelting) notes.add("熔炼条目：产出随投入件数放大，三格放同一种原料");
        return new FeedPlan(entries, notes, Optional.empty(), Optional.empty());
    }

    @Override public Optional<Action> feed(BlockPos at, FeedPlan.Entry item, Permissions permissions) {
        // 经界面投料：整堆快速移动，机器自己把它放进收它的格（电容进电容槽、料进输入格）。
        return Optional.of(new MenuFeed(services, kind.name(), at, kind.id(), item.item(),
                item.count(), permissions, null));
    }

    @Override public Optional<Action> take(BlockPos at, String itemId, int count, Permissions permissions) {
        // 收产物：点开界面把输出格新增的搬进背包；输出格只出不进，整堆搬走按背包前后清点。
        return Optional.of(new MenuOutputLook(itemId, true,
                new ClientMenuOpening(at, permissions, services.menuLayouts(), services.approach(),
                        services.interactions(), services.context()),
                services.context()));
    }

    @Override public List<MachineSetting> settings(BlockPos at) {
        Optional<JsonObject> reply = readings.latest(at).reply();
        String mode = reply.flatMap(r -> ServerDeviceReply.text(r, EnderIOReplyFields.MODE))
                .orElseGet(() -> compat.openAlloySmelterMenu().map(EnderIOReads.AlloySmelterMenuView::mode)
                        .orElse(null));
        return List.of(new MachineSetting(SETTING_MODE, mode,
                List.of(AlloyModes.FURNACE, AlloyModes.ALL, AlloyModes.ALLOYS),
                "熔炼模式：furnace 只熔炼、all 都做、alloys 只合金；在界面右上模式控件切换"));
    }

    @Override public Optional<Action> change(BlockPos at, String key, String value, Permissions permissions) {
        if (!SETTING_MODE.equals(key)) return Optional.empty();
        // 不是三档之一的值不给动作：切了也切不上。
        if (!List.of(AlloyModes.FURNACE, AlloyModes.ALL, AlloyModes.ALLOYS).contains(value)) {
            return Optional.empty();
        }
        MenuOpening opening = new ClientMenuOpening(at, permissions, services.menuLayouts(),
                services.approach(), services.interactions(), services.context());
        return Optional.of(new MenuModAction(opening,
                // 界面开着且是这台合金炉的界面才发：模式控件经菜单的同步通道回传。
                () -> compat.openAlloySmelterMenu().isPresent(),
                () -> compat.openAlloySmelterMenu()
                        .map(view -> view.mode().equals(value)).orElse(false),
                () -> compat.sendMode(value),
                () -> compat.openAlloySmelterMenu()
                        .map(view -> view.mode().equals(value)).orElse(false),
                () -> { },
                "切换熔炼模式到 " + value));
    }

    /** 身上有几只电容：基础、双层、八元三种都算，战利品电容等级不定不算进备料。 */
    private int carriedCapacitors() {
        int total = 0;
        for (String id : List.of("enderio:basic_capacitor", "enderio:double_layer_capacitor",
                "enderio:octadic_capacitor")) {
            total += services.carriedMatching(WantedItem.ofItem(id));
        }
        return total;
    }

    /** 电容槽里现在有没有电容：服务端读数的电容格优先，没协商到时看开着的界面；都没读的给空。 */
    private Optional<Boolean> capacitorInstalled(BlockPos at) {
        Optional<JsonObject> reply = readings.latest(at).reply();
        if (reply.isPresent()) {
            List<String> slots = ServerDeviceReply.textListOrEmpty(reply.get(), EnderIOReplyFields.SLOTS_CAPACITOR);
            return Optional.of(!slots.isEmpty());
        }
        return compat.openAlloySmelterMenu().map(EnderIOReads.AlloySmelterMenuView::capacitorInstalled);
    }
}
