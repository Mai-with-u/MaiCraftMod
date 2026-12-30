// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.mekanism;

import org.maiwithu.maicraft.behavior.inventory.containers.StoresInContainer;
import org.maiwithu.maicraft.behavior.menu.client.ClientMenuOpening;
import org.maiwithu.maicraft.game.world.FluidBuckets;
import org.maiwithu.maicraft.behavior.inventory.containers.BucketInput;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;

import org.maiwithu.maicraft.ability.machine.spi.ExchangePoint;
import org.maiwithu.maicraft.ability.machine.spi.FeedPlan;
import org.maiwithu.maicraft.ability.machine.spi.FuelUse;
import org.maiwithu.maicraft.ability.machine.spi.IngredientFeed;
import org.maiwithu.maicraft.ability.machine.spi.MachineRole;
import org.maiwithu.maicraft.ability.machine.spi.MachineSetting;
import org.maiwithu.maicraft.ability.machine.spi.MachineState;
import org.maiwithu.maicraft.ability.machine.spi.MachineFeeding;
import org.maiwithu.maicraft.ability.machine.spi.MachineSettings;
import org.maiwithu.maicraft.ability.machine.spi.MachineType;
import org.maiwithu.maicraft.behavior.inventory.containers.MenuFeed;
import org.maiwithu.maicraft.behavior.menu.take.MachineSlotTake;
import org.maiwithu.maicraft.behavior.recipe.ShownIngredient;
import org.maiwithu.maicraft.behavior.recipe.ShownStack;
import org.maiwithu.maicraft.behavior.spi.PlayerServices;
import org.maiwithu.maicraft.compat.MachineKind;
import org.maiwithu.maicraft.compat.MachineStateComposer;
import org.maiwithu.maicraft.game.player.BackpackStack;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.task.Action;

/**
 * 通用机械的一种机器或管道：机器按侧面配置给进出口与设置项（side.方向.介质），用配置器一下一下改；
 * 发电机不能配侧面，按模组写死的那几面给进出口（正面出电）；
 * 管道（线缆、管道、导管）按连着的面给进出口，连着别的管道、机器的面是通的，空着的面能再接。
 * 运行状态：每一面的侧面配置（化学品、热也列出来，只读）客户端随时读得到；
 * 在不在干活、加工进度、电量与格内容经服务端只读操作 mekanism.machine 问（界面开着时的格内容直接读界面），
 * 读不到的如实说明原因，不拿"要打开界面看"搪塞。
 */
final class MekanismMachineType implements MachineType, MachineFeeding, MachineSettings {

    /** F 游戏事实，通用机械发电机按燃料格、电池格的顺序登记物品格。 */
    private static final int FUEL_SLOT = 0;

    private final MekanismMachineCatalog.Kind kind;
    private final MekanismCompat compat;
    private final PlayerServices services;
    /** 登记时就定下的公共信息：编号、名字、模组、角色、认领哪些方块；认方块与取世界由它回答。 */
    private final MachineKind machineKind;
    private final ConfiguratorClicks configurator;
    /** 向服务端要这台机器的运行读数（在不在干活、进度、电量、格内容）：问、收、没答上重问与数据时刻都在里面。 */
    private final MekanismMachineRuntime runtime;
    /** 每台分拣器上次打开界面时看见的规则与开关：规则只在开着界面时同步。 */
    private final Map<BlockPos, MekanismReads.SorterState> sorterSeen = new HashMap<>();
    /** 每台机器最近一次同步到的各介质自动弹出开关（服务端直接可读，客户端只在追踪同步过后可读）。 */
    private final Map<BlockPos, Map<String, Boolean>> ejectSeen = new HashMap<>();
    /** 这次 machine_run 定下要往附加格投的换料：投的时候按它扣掉机器储罐里已有的，投完就去掉。 */
    private final Map<ConversionAt, ChemicalConversions.Plan> conversionFeeds = new HashMap<>();

    /** 哪台机器、投哪样换料。 */
    private record ConversionAt(BlockPos at, String itemId) {
    }

    /** 按方块注册 ID 名单认领的目录机器。 */
    MekanismMachineType(MekanismMachineCatalog.Kind kind, MekanismCompat compat, PlayerServices services,
            List<String> blockIds) {
        this.kind = Objects.requireNonNull(kind, "kind");
        this.compat = Objects.requireNonNull(compat, "compat");
        this.services = Objects.requireNonNull(services, "services");
        this.machineKind = new MachineKind(kind.id(), kind.name(), MekanismCompat.MOD_ID,
                kind.role(), blockIds, services);
        this.configurator = new ConfiguratorClicks(compat, services);
        this.runtime = new MekanismMachineRuntime(services.serverReads());
    }

    /** 按方块性质认领的兜底机器（别的能配侧面的 Mekanism 机器）：给一句它自己怎么认的办法，不写方块名单。 */
    MekanismMachineType(MekanismMachineCatalog.Kind kind, MekanismCompat compat, PlayerServices services,
            Predicate<BlockState> covers) {
        this.kind = Objects.requireNonNull(kind, "kind");
        this.compat = Objects.requireNonNull(compat, "compat");
        this.services = Objects.requireNonNull(services, "services");
        this.machineKind = new MachineKind(kind.id(), kind.name(), MekanismCompat.MOD_ID,
                kind.role(), covers, services);
        this.configurator = new ConfiguratorClicks(compat, services);
        this.runtime = new MekanismMachineRuntime(services.serverReads());
    }

    @Override public String id() { return machineKind.id(); }

    @Override public String name() { return machineKind.name(); }

    @Override public String modId() { return machineKind.modId(); }

    @Override public MachineRole role() { return machineKind.role(); }

    @Override public boolean covers(BlockState state) {
        return machineKind.covers(state);
    }

    @Override public List<ExchangePoint> exchangePoints(BlockState state, BlockPos at) {
        Level level = machineKind.level();
        if (level == null) return List.of();
        Optional<MekanismReads.Transmitter> pipe = compat.transmitter(level, at);
        if (pipe.isPresent()) return pipePoints(pipe.get(), at);
        Optional<MekanismReads.SideConfig> config = compat.sideConfig(level, at);
        if (config.isPresent()) return SideSettings.points(config.get(), at);
        if (fixedFluid()) {
            // 泵向外送水，储罐可进可出。只报实际挂有流体罐的面。
            return compat.fixedSides(level, at).stream()
                    .flatMap(fixed -> fixed.sides().getOrDefault("fluid", Set.of()).stream())
                    .map(side -> new ExchangePoint(at, side, ExchangePoint.Medium.FLUID,
                            kind.id().equals(MekanismMachineLayout.PUMP) ? ExchangePoint.Flow.OUTPUT : ExchangePoint.Flow.BOTH,
                            "流体口（固定）")).toList();
        }
        // 发电机不能配侧面：出电、收燃料的面是模组按朝向写死的。
        if (kind.role() == MachineRole.POWER_SOURCE) {
            return compat.fixedSides(level, at).map(fixed -> SideSettings.generatorPoints(fixed, at)).orElse(List.of());
        }
        return List.of();
    }

    // 管道每一面都能接：连着的面写清连着什么，空着的面能再接一段。导热管传的是热，不当能量线接。
    private static List<ExchangePoint> pipePoints(MekanismReads.Transmitter pipe, BlockPos at) {
        List<ExchangePoint> points = new ArrayList<>();
        for (String medium : pipe.media()) {
            if (medium.equals("heat")) continue;
            for (Direction side : Direction.values()) {
                String note = pipe.pipes().contains(side) ? "这一面连着别的管道"
                        : pipe.machines().contains(side) ? "这一面连着机器" : "这一面能再接";
                points.add(new ExchangePoint(at, side, SideSettings.mediumOf(medium), ExchangePoint.Flow.BOTH, note));
            }
        }
        return points;
    }

    private boolean fixedFluid() {
        return kind.id().equals("mekanism:basic_fluid_tank") || kind.id().equals(MekanismMachineLayout.PUMP);
    }

    @Override public boolean statePending(BlockPos at) {
        if (!fixedFluid() && !kind.id().equals(MekanismMachineLayout.SEPARATOR)) return false;
        // 与 state 读取共用同一问，尚未答复时只收取，不重复提交。
        Level level = machineKind.level();
        if (level == null || !level.isLoaded(at)) return false;
        runtime.latest(at, level.getBlockEntity(at));
        return runtime.pending(at);
    }

    @Override public MachineState state(BlockPos at) {
        Level level = machineKind.level();
        if (level == null) return MachineState.unknown("角色现在不在世界里，读不到机器");
        Optional<MekanismReads.Transmitter> pipe = compat.transmitter(level, at);
        if (pipe.isPresent()) {
            Map<String, Object> readings = new LinkedHashMap<>();
            readings.put("pipes", (long) pipe.get().pipes().size());
            readings.put("machines", (long) pipe.get().machines().size());
            return new MachineState(MachineState.Activity.UNKNOWN, null, null, List.of(), readings,
                    "这一格只看得出连着几面；存量是整张网的，看它所在那张网的读数");
        }
        Optional<MekanismReads.SideConfig> config = compat.sideConfig(level, at);
        if (config.isEmpty() && fixedFluid()) {
            // 储罐与泵没有侧面配置，照样可读机器本身的水量。
            if (compat.fixedSides(level, at).isEmpty()) return MachineState.unknown("读不到储罐或电动泵");
            var answer = runtime.latest(at, level.getBlockEntity(at));
            return composeState(Map.of(), answer, menuGroups(at), false, false, answer.staleness(), true);
        }
        if (config.isEmpty() && kind.role() == MachineRole.POWER_SOURCE) return generatorState(level, at);
        if (config.isEmpty()) return MachineState.unknown("这一格读不到 Mekanism 机器（没加载，或已经不是它）");
        Map<String, Object> readings = new LinkedHashMap<>();
        readings.put("facing", config.get().facing().getName());
        config.get().sides().forEach((medium, sides) -> {
            List<String> line = new ArrayList<>();
            sides.forEach((side, mode) -> {
                if (!mode.equals("none")) line.add(side.getName() + "=" + mode);
            });
            readings.put("side_" + medium, line.isEmpty() ? "none" : String.join("，", line));
        });
        // 同步并列出支持自动弹出的介质当前开关：未打开过界面同步的客户端如实写明未知。
        Map<String, Boolean> ejects = knownEject(at, config.get());
        for (String medium : SideSettings.EJECTABLE) {
            if (!config.get().ejectable().contains(medium) && !ejects.containsKey(medium)) continue;
            readings.put("eject_" + medium, ejects.containsKey(medium)
                    ? (ejects.get(medium) ? "on" : "off")
                    : "unknown（未开界面看过）");
        }
        MekanismMachineRuntime.Answer server = runtime.latest(at, level.getBlockEntity(at));
        return composeState(readings, server, menuGroups(at), false, false, server.staleness());
    }

    // 此刻打开着的这台机器界面里各格的内容；没开着或不是这台机器的界面给空表。
    private Map<String, List<MekanismReads.SlotContent>> menuGroups(BlockPos at) {
        return compat.openMachineSlotContents(player(), at).orElse(Map.of());
    }

    // 组装一格机器或发电机的运行状态（纯函数，离线测试覆盖）：侧面配置打底；服务端答上的运行读数
    // （在不在干活、进度、电量、格内容）盖上去，在不在干活进 activity、进度进 progress；
    // 服务端还没答上时界面开着读到的格内容顶上，并写明这份是开界面读的；读不到的一概不编，如实说明原因。
    static MachineState composeState(Map<String, Object> baseReadings, MekanismMachineRuntime.Answer server,
            Map<String, List<MekanismReads.SlotContent>> menuGroups, boolean powerSource, boolean fuelBurner,
            String staleness) {
        return composeState(baseReadings, server, menuGroups, powerSource, fuelBurner, staleness, false);
    }

    // 缺少侧面配置也可能是普通机器刚开界面，只有已认出的流体设备才按储罐和泵说明。
    private static MachineState composeState(Map<String, Object> baseReadings, MekanismMachineRuntime.Answer server,
            Map<String, List<MekanismReads.SlotContent>> menuGroups, boolean powerSource, boolean fuelBurner,
            String staleness, boolean fixedFluid) {
        Map<String, Object> readings = new LinkedHashMap<>(baseReadings);
        MachineState.Activity activity = MachineState.Activity.UNKNOWN;
        Double progress = null;
        String note;
        if (server.reply().isPresent()) {
            MekanismMachineRuntime.Fold fold = MekanismMachineRuntime.fold(server.reply().get(), fuelBurner);
            // 通用机械读不出有没有供电，判据只有干活与停着两态，按有电进判据。
            activity = MachineStateComposer.activity(true, fold.working());
            progress = fold.progress().orElse(null);
            readings.putAll(fold.readings());
            note = powerSource
                    ? "出电的面看得见；在不在发电、电量与燃料格里有什么是服务端读数；燃料还剩多少读不出"
                    : "侧面配置看得见；自动弹出（eject_*）开界面后同步；在不在干活、进度、电量与格内容是服务端读数";
        } else {
            readings.putAll(MekanismMachineRuntime.slotReadings(menuGroups, fuelBurner));
            String runtimeNote = !server.available()
                    ? (powerSource
                            ? "在不在发电、电量、燃料格内容读不到：服务器没装 MaiCraft 的通用机械读数（或所有者关了），"
                                    + "打开机器界面能看到；燃料还剩多少读不出"
                            : "在不在干活、进度、电量、格内容读不到：服务器没装 MaiCraft 的通用机械读数（或所有者关了），"
                                    + "打开机器界面能看到")
                    : (powerSource
                            ? "在不在发电、电量与燃料格内容正在向服务端要，稍后再看；燃料还剩多少读不出"
                            : "在不在干活、进度、电量与格内容正在向服务端要，稍后再看");
            note = (powerSource ? "出电的面看得见；" : "侧面配置看得见；自动弹出（eject_*）开界面后同步；")
                    + runtimeNote
                    + (menuGroups.isEmpty() ? "" : "；格内容是开着界面读的");
        }
        // 侧面固定的设备不要求配侧面。旧服务端没有相应字段时保留其他读数并标明缺项。
        if (fixedFluid) {
            note = readings.containsKey("tank_fluid") ? "机内流体存量与容量按毫桶计"
                    : "未读到机内流体存量，" + (server.available() ? "本次未收到储量数据" : "服务端未提供机器读数");
            if (server.reply().isEmpty() && !menuGroups.isEmpty()) note += "；格内容是开着界面读的";
        } else if (readings.containsKey("chemical_left")) {
            note = "流体按毫桶计，左、右罐对应第一、第二输出，净变化包含生产与消耗，不能证明送达";
        }
        return MachineStateComposer.compose(activity, progress, List.of(), readings, note, staleness);
    }

    // 发电机看得见的只有朝向与出电的那几面；在不在发电、电量与燃料格内容经服务端读数或开界面补上，
    // 燃料还剩多少（还能烧多久）在发电机附属的私有接口里，读不出，说明里如实写。
    private MachineState generatorState(Level level, BlockPos at) {
        Optional<MekanismReads.FixedSides> fixed = compat.fixedSides(level, at);
        if (fixed.isEmpty()) return MachineState.unknown("这一格读不到 Mekanism 发电机（没加载，或已经不是它）");
        Map<String, Object> readings = new LinkedHashMap<>();
        readings.put("facing", fixed.get().facing().getName());
        List<String> out = fixed.get().sides().getOrDefault("energy", Set.of()).stream()
                .map(Direction::getName).sorted().toList();
        readings.put("energy_out", out.isEmpty() ? "none" : String.join("，", out));
        MekanismMachineRuntime.Answer server = runtime.latest(at, level.getBlockEntity(at));
        return composeState(readings, server, menuGroups(at), true,
                kind.fuel().kind() == FuelUse.Kind.FUEL, server.staleness());
    }

    // 侧面配置随同步包下发，随时读得到；自动弹出与分拣器规则只在开着界面时同步，读的是当前同步或上次打开看见的。
    @Override public List<MachineSetting> settings(BlockPos at) {
        Level level = machineKind.level();
        if (level == null) return List.of();
        List<MachineSetting> settings = new ArrayList<>(compat.sideConfig(level, at)
                .map(config -> SideSettings.of(config, knownEject(at, config)))
                .orElse(List.of()));
        if (sorter()) {
            compat.openSorter(player(), at).ifPresent(state -> sorterSeen.put(at.immutable(), state));
            settings.addAll(SorterSettings.of(Optional.ofNullable(sorterSeen.get(at))));
        }
        return settings;
    }

    // 改一项：自动弹出开机器界面同步后切开关；分拣器开界面改；侧面配置用配置器点一下，读回与循环由 machine_configure 做。
    @Override public Optional<Action> change(BlockPos at, String key, String value, Permissions permissions) {
        Optional<String> ejectMedium = SideSettings.parseEject(key);
        if (ejectMedium.isPresent()) {
            return Optional.of(new AutoEjectChange(compat, services, at, ejectMedium.get(), value,
                    permissions, ejectSeen));
        }
        if (sorter() && (key.equals(SorterSettings.ITEM) || key.equals(SorterSettings.AUTO_EJECT))) {
            return Optional.of(new SorterChange(compat, services, at, key, value, permissions, sorterSeen));
        }
        return SideSettings.parse(key).map(parsed -> configurator.once(at, parsed, permissions));
    }

    // 合并此前打开界面记住的值、本次侧面配置可读到的权威值，以及当前开着界面同步到的最新值。
    private Map<String, Boolean> knownEject(BlockPos at, MekanismReads.SideConfig config) {
        Map<String, Boolean> merged = new LinkedHashMap<>();
        Map<String, Boolean> remembered = ejectSeen.get(at);
        if (remembered != null) merged.putAll(remembered);
        merged.putAll(config.ejecting());
        compat.openSideConfigEject(player(), at).ifPresent(opened -> {
            merged.putAll(opened);
            ejectSeen.put(at.immutable(), Map.copyOf(merged));
        });
        return merged;
    }

    // Mekanism 的机器收料、有侧面配置这些设置项；安装段与部件它都没有，不答那些问题。
    @Override public Optional<MachineFeeding> feeding() { return Optional.of(this); }

    @Override public Optional<MachineSettings> settings() { return Optional.of(this); }

    private boolean sorter() {
        return kind.id().equals(MekanismMachineCatalog.MOD_ID + ":logistical_sorter");
    }

    // 只有登记过流体输入格的机器才接桶装投料。其他机器仍按自己的投料方法走。
    @Override public Optional<BucketInput> bucketInput() {
        // 满桶直接右键可能把水倒在旁边。先走近、腾出空手、打开界面，再按这台机器的格子转移。
        StoresInContainer.OpensContainer opens = (cell, allowed) ->
                new ClientMenuOpening(cell, null, allowed, services.menuLayouts(), services.approach(),
                        services.interactions(), services.toMainhand(), services.context()).withEmptyHand();
        return switch (kind.id()) {
            case MekanismMachineLayout.SEPARATOR ->
                    Optional.of(new BucketInput(kind.id(), at -> compat.fluidInputSlot(player(), at), opens));
            case "mekanism:basic_fluid_tank" -> Optional.of(new BucketInput(MekanismMachineLayout.TANK,
                    at -> compat.fluidInputSlot(player(), at), at -> compat.bucketOutputSlot(player(), at), opens));
            default -> Optional.empty();
        };
    }

    // 投料：走过去点开机器的界面，把料从背包搬进去，机器自己把它放进收它的格；发电机的燃料也这样投进燃料格。
    // 能量立方、管道、太阳能这类不加工也不烧燃料的不收料。
    @Override public Optional<Action> feed(BlockPos at, FeedPlan.Entry item, Permissions permissions) {
        // 逐桶投到已证明的流体输入格，不能整堆快速移动到别的机器格。
        var input = bucketInput();
        if (input.isPresent() && FluidBuckets.fluidIn(item.item()).isPresent()) {
            return Optional.of(input.get().feed(at, Map.of(item.item(), item.count()), permissions));
        }
        Level level = machineKind.level();
        boolean takesFeed = kind.role() == MachineRole.PROCESSING || kind.fuel().kind() == FuelUse.Kind.FUEL;
        if (level == null || !takesFeed) return Optional.empty();
        String blockId = BuiltInRegistries.BLOCK.getKey(level.getBlockState(at).getBlock()).toString();
        // 投的是这次定下的换料：界面打开后先读机器储罐，已有的够几件就少投几件。
        ChemicalConversions.Plan conversion = conversionFeeds.remove(new ConversionAt(at.immutable(), item.item()));
        MenuFeed.TopUp topUp = conversion == null ? null : (asked, notes) -> {
            ChemicalConversions.Deduction deduction = ChemicalConversions.deduct(conversion.chemicalId(),
                    conversion.perItem(), asked, compat.openMachineChemicals(player(), at));
            if (!deduction.note().isEmpty()) notes.add(deduction.note());
            return deduction.skip();
        };
        MenuFeed feed = new MenuFeed(services, kind.name(), at, blockId, item.item(), item.count(), permissions, topUp);
        // 燃料桶用完会留在原格，补给时只取回空桶，其他机器和电池格不动。
        if ("mekanismgenerators:heat_generator".equals(kind.id())) {
            feed.takeFirst(kind.id(), FUEL_SLOT, "minecraft:bucket");
        }
        return Optional.of(feed);
    }

    // 配方要的化学品（灌注物这类）背包带不进去：加工机器从附加格吃物品再换成它。按化学品转化配方挑一样能换的，
    // 身上带够的先用；记下这一样，投的时候扣掉机器里已有的。查看器把化学品列成"别的东西"，挨个试能不能换。
    @Override public Optional<IngredientFeed> ingredientFeed(BlockPos at, ShownIngredient ingredient, long amount) {
        // 查看器按毫桶给流体量。原生满桶不能拆开，只备覆盖本批所需量的最少整桶。
        if (amount > 0 && bucketInput().isPresent()) {
            for (ShownStack option : ingredient.options()) {
                if (option.kind() != ShownStack.Kind.FLUID) continue;
                Optional<String> bucket = FluidBuckets.bucketFor(option.id());
                if (bucket.isEmpty()) continue;
                int count = (int) Math.min(Integer.MAX_VALUE, 1 + (amount - 1) / 1000);
                return Optional.of(new IngredientFeed(bucket.get(), count, "配方需 " + amount + " mB "
                        + option.id() + "，备 " + count + " 桶 " + bucket.get()));
            }
        }
        if (kind.role() != MachineRole.PROCESSING) return Optional.empty();
        Level level = machineKind.level();
        Map<String, Integer> carried = new HashMap<>();
        for (BackpackStack stack : services.backpack().stacks()) carried.merge(stack.itemId(), stack.count(), Integer::sum);
        for (ShownStack option : ingredient.options()) {
            if (option.kind() != ShownStack.Kind.OTHER) continue;
            List<MekanismReads.Conversion> conversions = level == null
                    ? compat.conversionsTo(option.id()) : compat.conversionsTo(level, option.id());
            Optional<ChemicalConversions.Plan> plan = ChemicalConversions.plan(option.id(),
                    conversions, carried, amount);
            if (plan.isEmpty()) continue;
            conversionFeeds.put(new ConversionAt(at.immutable(), plan.get().itemId()), plan.get());
            return Optional.of(new IngredientFeed(plan.get().itemId(), plan.get().count(),
                    ChemicalConversions.describe(plan.get(), amount)));
        }
        return Optional.empty();
    }

    // 发电机烧燃料或不吃料，别的机器按配方投料；见目录里每种的说明。
    @Override public FuelUse fuelUse(BlockPos at) {
        return kind.fuel();
    }

    // 机器的格子在界面里，站在外面看不见：做没做好要打开界面看。
    @Override public boolean outputVisible(BlockPos at) {
        return false;
    }

    @Override public List<MachineState.Shown> output(BlockPos at) {
        return List.of();
    }

    // 机器槽里的东西要点名取出来（燃料格里的空桶、输出格压着的旧货）：点开机器的界面拿进背包，
    // 管道与分拣器没有能存取的物品格给空。取法必须左键拿起、放进背包——收东西的格上整堆快速移动会把东西塞回机器。
    @Override public Optional<Action> take(BlockPos at, String itemId, int count, Permissions permissions) {
        if (kind.role() == MachineRole.CABLE || kind.role() == MachineRole.LOGISTICS) return Optional.empty();
        return Optional.of(new MachineSlotTake(services, kind.name(), at, itemId, count, permissions));
    }

    private Player player() {
        PlayerContext current = services.context().get();
        return current == null ? null : current.player();
    }
}
