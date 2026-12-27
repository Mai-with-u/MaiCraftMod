// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.obtain;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import org.maiwithu.maicraft.behavior.acquire.WantedItemEntries;
import org.maiwithu.maicraft.behavior.acquire.cook.FurnacesLeftCooking;
import org.maiwithu.maicraft.behavior.acquire.cook.StationsLeftCooking;
import org.maiwithu.maicraft.behavior.acquire.mining.ChainMiningLedger;
import org.maiwithu.maicraft.behavior.acquire.mining.DugPits;
import org.maiwithu.maicraft.behavior.acquire.field.DropsFrom;
import org.maiwithu.maicraft.behavior.acquire.engine.ItemAcquisition;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.spi.StarvingFoodReport;
import org.maiwithu.maicraft.behavior.acquire.OffhandContents;
import org.maiwithu.maicraft.behavior.acquire.ReadsItemRegistry;
import org.maiwithu.maicraft.behavior.acquire.ReadsItemTags;
import org.maiwithu.maicraft.behavior.acquire.engine.StartsAcquisition;
import org.maiwithu.maicraft.behavior.acquire.spi.WantedItem;
import org.maiwithu.maicraft.game.player.BackpackView;
import org.maiwithu.maicraft.game.player.StackKey;
import org.maiwithu.maicraft.game.world.IdKind;
import org.maiwithu.maicraft.game.world.ReadsLocalizedNames;
import org.maiwithu.maicraft.game.world.ReadsRegisteredIds;
import org.maiwithu.maicraft.kernel.ability.AbilityDoc;
import org.maiwithu.maicraft.kernel.ability.AbilityModule;
import org.maiwithu.maicraft.kernel.ability.AbilitySpec;
import org.maiwithu.maicraft.kernel.ability.EstimationState;
import org.maiwithu.maicraft.kernel.ability.EstimatesGoal;
import org.maiwithu.maicraft.kernel.ability.ExecutionMode;
import org.maiwithu.maicraft.kernel.ability.GoalEstimate;
import org.maiwithu.maicraft.kernel.ability.Listing;
import org.maiwithu.maicraft.kernel.goal.Goal;
import org.maiwithu.maicraft.kernel.goal.StepContext;
import org.maiwithu.maicraft.kernel.goal.StepDecision;
import org.maiwithu.maicraft.kernel.param.ParamSpec;
import org.maiwithu.maicraft.kernel.param.ParamSpecs;
import org.maiwithu.maicraft.kernel.param.ParamType;
import org.maiwithu.maicraft.kernel.param.ParamValues;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.TaskFactories;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.behavior.acquire.spi.AcquireVia;

/**
 * 拿东西的能力：让背包里某样东西再多几件，或一次要几样。决定只做两件事——
 * 把参数在游戏里立得住与否一次查清（物品 ID 存在、标签下有注册物品、掉落线索里的方块与实体注册过，
 * 不进世界就能发现），以及把 via、radius、max_distance 换成引擎认的限定；真正问来源、挑路、动手、重新清点
 * 全在玩家行为层的拿到物品引擎里，这里不做第二份。
 */
public final class ObtainAbility implements AbilityModule, EstimatesGoal {

    /** 搜索半径的防误扫上限：再大就容易把半张地图扫进一次问询。 */
    private static final long MAX_RADIUS = 64;
    /** 一张要货单最多几项：再多就把整张单子的结果写成一大段，LLM 也记不住。 */
    private static final int MAX_ITEMS = 16;

    private final StartsAcquisition acquisition;
    private final List<AcquireVia> vias;
    private final ReadsItemRegistry registry;
    private final BackpackView backpack;
    private final OffhandContents offhand;
    private final ReadsItemTags tags;
    /** 方块与实体注册了哪些 ID：掉落线索按它分出方块与生物，写错的给相近的名字。 */
    private final ReadsRegisteredIds registeredIds;
    /** 装炉就走留下的那几台：obtain 收场时挑出这一场留下的，写进结果。 */
    private final FurnacesLeftCooking leftCooking;
    /** 箱式加工站投料离开留下的那几批：obtain 收场时按 PARTIAL 写进结果。 */
    private final StationsLeftCooking leftStations;
    /** 采掘在地面留下的深坑或台阶入口账本：obtain 收场时挑出这一场留下的写进 details.pits。 */
    private final DugPits dugPits;
    /** 挖掘方块的连锁统计账本：本次动过挖掘时汇总写进 details.chain_mining。 */
    private final ChainMiningLedger chainLedger;
    /** 当前游戏语言的名称读取接口：结果摘要末尾的物品名对照行按它解析。 */
    private final ReadsLocalizedNames names;

    /**
     * @param vias 登记的来源自报的途径，按来源顺序、去重：via 的可选值与说明从它生成，
     *               联动模组接入的途径装了才在里面
     */
    public ObtainAbility(StartsAcquisition acquisition, List<AcquireVia> vias, ReadsItemRegistry registry,
            BackpackView backpack, OffhandContents offhand, ReadsItemTags tags, ReadsRegisteredIds registeredIds) {
        this(acquisition, vias, registry, backpack, offhand, tags, registeredIds,
                new FurnacesLeftCooking(FurnacesLeftCooking.SetsTimers.NONE), new DugPits(), new ChainMiningLedger(),
                new StationsLeftCooking(FurnacesLeftCooking.SetsTimers.NONE));
    }

    /** 同上，再接上装炉就走留下的那几台：和烧炉子的动作、拿东西的引擎记的是同一份。 */
    public ObtainAbility(StartsAcquisition acquisition, List<AcquireVia> vias, ReadsItemRegistry registry,
            BackpackView backpack, OffhandContents offhand, ReadsItemTags tags, ReadsRegisteredIds registeredIds,
            FurnacesLeftCooking leftCooking) {
        this(acquisition, vias, registry, backpack, offhand, tags, registeredIds, leftCooking, new DugPits(),
                new ChainMiningLedger(), new StationsLeftCooking(FurnacesLeftCooking.SetsTimers.NONE));
    }

    /** 同上，再接上采掘在地面留下的坑位账本。 */
    public ObtainAbility(StartsAcquisition acquisition, List<AcquireVia> vias, ReadsItemRegistry registry,
            BackpackView backpack, OffhandContents offhand, ReadsItemTags tags, ReadsRegisteredIds registeredIds,
            FurnacesLeftCooking leftCooking, DugPits dugPits) {
        this(acquisition, vias, registry, backpack, offhand, tags, registeredIds, leftCooking, dugPits,
                new ChainMiningLedger(), new StationsLeftCooking(FurnacesLeftCooking.SetsTimers.NONE));
    }

    /** 同上，再接上世界级挖掘连锁统计账本。 */
    public ObtainAbility(StartsAcquisition acquisition, List<AcquireVia> vias, ReadsItemRegistry registry,
            BackpackView backpack, OffhandContents offhand, ReadsItemTags tags, ReadsRegisteredIds registeredIds,
            FurnacesLeftCooking leftCooking, DugPits dugPits, ChainMiningLedger chainLedger) {
        this(acquisition, vias, registry, backpack, offhand, tags, registeredIds, leftCooking, dugPits,
                chainLedger, new StationsLeftCooking(FurnacesLeftCooking.SetsTimers.NONE));
    }

    /** 同上，再接上箱式加工站投料离开留下的在跑账本。 */
    public ObtainAbility(StartsAcquisition acquisition, List<AcquireVia> vias, ReadsItemRegistry registry,
            BackpackView backpack, OffhandContents offhand, ReadsItemTags tags, ReadsRegisteredIds registeredIds,
            FurnacesLeftCooking leftCooking, DugPits dugPits, ChainMiningLedger chainLedger,
            StationsLeftCooking leftStations) {
        this(acquisition, vias, registry, backpack, offhand, tags, registeredIds, leftCooking, dugPits,
                chainLedger, leftStations, ReadsLocalizedNames.NONE);
    }

    /**
     * 同上，再接上当前游戏语言的名称读取接口：结果摘要末尾的物品名对照行按它解析。
     *
     * @param names 当前游戏语言的名称读取接口；离线测试传 {@link ReadsLocalizedNames#NONE}，摘要保持原样
     */
    public ObtainAbility(StartsAcquisition acquisition, List<AcquireVia> vias, ReadsItemRegistry registry,
            BackpackView backpack, OffhandContents offhand, ReadsItemTags tags, ReadsRegisteredIds registeredIds,
            FurnacesLeftCooking leftCooking, DugPits dugPits, ChainMiningLedger chainLedger,
            StationsLeftCooking leftStations, ReadsLocalizedNames names) {
        this.leftCooking = Objects.requireNonNull(leftCooking, "leftCooking");
        this.leftStations = Objects.requireNonNull(leftStations, "leftStations");
        this.dugPits = Objects.requireNonNull(dugPits, "dugPits");
        this.chainLedger = Objects.requireNonNull(chainLedger, "chainLedger");
        this.acquisition = acquisition;
        this.vias = List.copyOf(Objects.requireNonNull(vias, "vias"));
        if (this.vias.isEmpty()) throw new IllegalArgumentException("拿东西至少要有一条途径");
        this.registry = registry;
        this.backpack = backpack;
        this.offhand = offhand;
        this.tags = tags;
        this.registeredIds = Objects.requireNonNull(registeredIds, "registeredIds");
        this.names = names == null ? ReadsLocalizedNames.NONE : names;
    }

    @Override public AbilitySpec spec() {
        return new AbilitySpec("maicraft:obtain",
                "让背包里某样东西再多几件，或一次要几样；可用 via 指定途径",
                AbilityDoc.forAbility("obtain"),
                ParamSpecs.of(
                        ParamSpec.of("item", ParamType.ITEM_OR_TAG)
                                .doc("要多拿的物品 ID，或 # 开头的标签；#maicraft:foods/edible 是能吃的口粮一大类（含模组食物）。填了 items 时不填").build(),
                        ParamSpec.of("potion", ParamType.TEXT)
                                .doc("要哪种药水（药水种类 ID，例如 minecraft:fire_resistance、延长的 minecraft:long_fire_resistance）："
                                        + "配 item 写 minecraft:potion / minecraft:splash_potion / minecraft:lingering_potion，"
                                        + "不给 item 当普通药水瓶；items 里每项也能带 potion").build(),
                        ParamSpec.of("count", ParamType.INTEGER).range(1, Integer.MAX_VALUE)
                                .doc("再多拿几件（不是背包里的总数），不给算 1；填了 items 时不填，件数写在每一项里").build(),
                        ParamSpec.of("items", ParamType.JSON_ARRAY)
                                .doc("一次要几样：每项 {\"item\": 物品 ID 或 # 标签, \"count\": 再多拿几件, \"potion\": 药水种类（可不给）}，最多 "
                                        + MAX_ITEMS + " 项；同一样写两次合并成一项、件数相加；与 item、count、drops_from 互斥").build(),
                        ParamSpec.of("via", ParamType.CHOICE)
                                .choices(vias.stream().map(AcquireVia::name).toArray(String[]::new))
                                .doc("只走指定途径，不给就按总代价自己挑：" + describeVias()).build(),
                        ParamSpec.of("radius", ParamType.INTEGER).range(1, MAX_RADIUS)
                                .doc("容器与采掘的搜索范围（格）；给了就冻结在这个范围里").build(),
                        ParamSpec.of("max_distance", ParamType.INTEGER).range(1, Integer.MAX_VALUE)
                                .doc("愿意为此走多远（格）").build(),
                        ParamSpec.of("prefer", ParamType.ITEM_LIST)
                                .doc("倾向用的材料（物品 ID 或 # 标签的列表）：几种做法都行时用到它们、且它们还拿得到的排前面，"
                                        + "备料时沿配方链往下传；只影响先后，不禁用别的做法").build(),
                        ParamSpec.of("recipe", ParamType.TEXT)
                                .doc("点名按哪条配方做（配方注册 ID，以 lookup 查配方时候选清单里给的为准）："
                                        + "给了就只按这条做，缺料时明确说这条配方缺什么，不换别的做法；"
                                        + "只配 item 用，填了 items 时不填").build(),
                        ParamSpec.of("drops_from", ParamType.BLOCK_LIST)
                                .doc("要的东西从哪些方块挖得到、哪些生物打得到（方块 ID、# 方块标签或实体类型 ID 的列表），"
                                        + "模组矿、模组生物掉什么认不出时用，例如要 create:raw_zinc 写 [\"create:zinc_ore\"]；"
                                        + "采掘、收庄稼、狩猎照它去挖去打，拿到几件以实际进包为准；只管 item 这一样，备料不往下传").build()),
                Set.of(), ExecutionMode.CONTROLS_PLAYER, Set.of(), List.of(), Listing.LISTED);
    }

    @Override public StepDecision decide(StepContext step) {
        Goal goal = step.goal();
        Reading reading = read(goal);
        if (!reading.invalid().isEmpty()) {
            return invalidGoal(reading.invalid());
        }
        return new StepDecision.Run(new ObtainItems(reading.requests(), scope(goal.params()), goal.permissions(),
                purposeLabel(goal), describeText(reading.requests()), goal.digTool()));
    }

    // 估算：参数照下达时一样读、一样查；写错了的不进世界，估成"按这次的写法弄不到"并写清哪里不对。
    // 限定（途径、距离、半径）照这次的写法，只管最外层要的那几样。
    @Override public GoalEstimate estimate(Goal goal, TickContext tick) {
        return estimate(goal, tick, EstimationState.empty());
    }

    @Override public GoalEstimate estimate(Goal goal, TickContext tick, EstimationState before) {
        Reading reading = read(goal);
        if (!reading.invalid().isEmpty()) {
            return new GoalEstimate(GoalEstimate.Effort.BLOCKED, goal.ability(),
                    "参数有问题：" + String.join("；", reading.invalid()), null, null, List.of(), false);
        }
        return acquisition.estimate(reading.requests(), goal.permissions(), scope(goal.params()), before);
    }

    // 这一步按估算能拿到东西、估得出在哪以后，交给后面的步骤一笔推演：拿到的东西会留在身上。
    // 只记在本次估算的推演里，不写真实记忆或背包；弄不到、还要出去找、附近没看完的都不算已经拿到。
    @Override public EstimationState project(Goal goal, GoalEstimate estimate, EstimationState before) {
        Reading reading = read(goal);
        // 附近有箱子只说明能去看。货没数清、几处加起来仍不够或原料不确定时，后面不能凭空多出床。
        if (!reading.invalid().isEmpty() || estimate.stillLooking() || estimate.uncertainQuantity()) return before;
        if (estimate.effort() != GoalEstimate.Effort.READY && estimate.effort() != GoalEstimate.Effort.NEARBY) {
            return before;
        }
        if (!estimate.stockChanges().isEmpty() || !estimate.stations().isEmpty()) {
            return before.applyChanges(estimate, tags::sameKind);
        }
        // 简单来源没有交出物品变化或在途批次，才按这次明确能多拿的件数记。
        EstimationState after = before;
        for (ItemRequest request : reading.requests()) {
            after = after.plus(request.wanted().specifier(), request.count());
        }
        return after;
    }

    /** 读出来的要货单，与参数在游戏里立不住的地方（一处一句）。 */
    private record Reading(List<ItemRequest> requests, List<String> invalid) {}

    // 参数在游戏里立不立得住一次查清（物品 ID 存在、标签下有注册物品、掉落线索注册过），立得住的拼成要货单。
    private Reading read(Goal goal) {
        ParamValues params = goal.params();
        List<String> invalid = new ArrayList<>();
        // 只点名药水种类、不说瓶子也算要一样：当普通药水瓶。
        boolean single = params.has("item") || (params.has("potion") && !params.has("items"));
        boolean several = params.has("items");
        if (!single && !several) {
            return new Reading(List.of(), List.of("缺少要拿的东西：填 item 要一样，或填 items 一次要几样"));
        }
        if (single && several) {
            invalid.add("item 与 items 只能给一样：一次要几样就都写在 items 里");
        }
        if (several && params.has("count")) {
            invalid.add("给了 items 就不要给 count：件数写在每一项里");
        }
        if (several && params.has("potion")) {
            invalid.add("给了 items 就不要给 potion：药水种类写在 items 的每一项里");
        }
        if (several && params.has("drops_from")) {
            invalid.add("给了 items 就不要给 drops_from：掉落线索只认一样东西，要线索就一样一样下达");
        }
        if (several && params.has("recipe")) {
            invalid.add("给了 items 就不要给 recipe：配方指定只认一样东西，要点名配方就一样一样下达");
        }
        int count = count(params);
        String purpose = purposeLabel(goal);
        List<String> prefer = params.has("prefer")
                ? params.list("prefer").stream().map(id -> id.toLowerCase(Locale.ROOT)).toList() : List.of();
        // 点名的配方：接受的参数必须有消费的地方——它跟着要货单走进合成来源的硬选择；
        // ID 在不在游戏里由配方来源答（能力层读不到配方表），答不出就明确说点名走不成，不静默忽略。
        String recipe = params.has("recipe") ? params.text("recipe") : "";
        // 掉落线索里写错的方块、实体也不进世界：一项一句"…不存在；你是不是要 …"，和物品写错同一种说法。
        DropsFrom dropsFrom = DropsFrom.NONE;
        if (single && params.has("drops_from")) {
            DropsFrom.Sorted sorted = DropsFrom.sort(params.list("drops_from"), registeredIds);
            invalid.addAll(sorted.problems());
            dropsFrom = sorted.dropsFrom();
        }
        List<ItemRequest> requests = new ArrayList<>();
        if (single) {
            WantedItem wanted = params.has("potion")
                    ? potion(params.has("item") ? params.text("item") : null, params.text("potion"), "", invalid)
                    : wanted(params.text("item"), invalid);
            if (wanted != null) {
                requests.add(new ItemRequest(wanted, count, purpose, prefer, recipe, dropsFrom,
                        StarvingFoodReport.NONE));
            }
        } else if (several) {
            requests.addAll(readItems(params.json("items"), purpose, prefer, invalid));
        }
        return new Reading(requests, invalid);
    }

    // 一次要几样的正文：形状与预留、存东西共用一份读法（WantedItemEntries），这里只声明自己的形状——
    // 最多 16 项、重复项件数相加、物品 ID 要存在；药水键是拿东西特有的，读法在这里补上。
    private List<ItemRequest> readItems(JsonElement raw, String purpose, List<String> prefer, List<String> invalid) {
        List<WantedItemEntries.Entry> entries = WantedItemEntries.read(raw,
                new WantedItemEntries.Declaration(MAX_ITEMS, "count", WantedItemEntries.Duplicates.ADD,
                        registry, false, false, null, null),
                potionKeys(), invalid);
        List<ItemRequest> requests = new ArrayList<>();
        for (WantedItemEntries.Entry entry : entries) {
            // count 没写的那一项按老规矩算 1 件。
            requests.add(new ItemRequest(new WantedItem(entry.specifier()),
                    entry.valueGiven() ? entry.value() : 1, purpose, prefer));
        }
        return requests;
    }

    // 药水项的读法：potion 点名药水种类，item 可不给（当普通药水瓶），给了只能是三种药水瓶之一；
    // 药水种类没写成字符串、又没有 item 的项当场记一句、不进要货单。
    // 点了药水的项连瓶带种类一起验过（checked），共用读法不再过一遍物品注册表。
    private WantedItemEntries.ItemKeys potionKeys() {
        return (entry, at, problems) -> {
            JsonElement potion = entry.get("potion");
            boolean namesPotion = potion != null && potion.isJsonPrimitive() && potion.getAsJsonPrimitive().isString();
            if (potion != null && !namesPotion) {
                problems.add(at + "的 potion 必须是药水种类 ID 字符串");
                return null;
            }
            JsonElement item = entry.get("item");
            boolean namesItem = item != null && item.isJsonPrimitive() && item.getAsJsonPrimitive().isString();
            if (!namesItem && !namesPotion) {
                problems.add(at + "缺少 item（物品 ID 或 # 标签）");
                return null;
            }
            // 这一项点名了药水种类：瓶子不写当普通药水瓶，写了只能是三种药水瓶之一。
            if (namesPotion) {
                WantedItem wanted = potion(namesItem ? item.getAsString() : null, potion.getAsString(),
                        at + "的 ", problems);
                return wanted == null ? null : new WantedItemEntries.ItemKeys.Named(wanted.specifier(), true);
            }
            return new WantedItemEntries.ItemKeys.Named(item.getAsString(), false);
        };
    }

    // 物品或标签在游戏里立不立得住：写岔的不进世界，说成"…不存在；你是不是要 …"，LLM 照着改一次就对。
    private WantedItem wanted(String specifier, List<String> invalid) {
        WantedItem wanted;
        try {
            wanted = new WantedItem(specifier);
        } catch (IllegalArgumentException wrong) {
            invalid.add("要拿的东西写法不对：" + wrong.getMessage());
            return null;
        }
        boolean known = wanted.isTag() ? registry.tagHasItems(wanted.tagId()) : registry.itemExists(wanted.itemId());
        if (!known) invalid.add(registry.missing(wanted.specifier()));
        return wanted;
    }

    /**
     * 点名了药水种类的一样：瓶子只能是三种药水瓶之一，不写当普通药水瓶；药水种类要在本实例注册过，
     * 写错的说成"药水种类 … 不存在；你是不是要 …"。立不住时记一句、给 null。
     *
     * @param at 一次要几样时这一项的位置说法（"items 第 2 项的 "），只要一样时为空
     */
    private WantedItem potion(String item, String potion, String at, List<String> invalid) {
        String bottle = item == null ? StackKey.PLAIN_POTION : item.trim().toLowerCase(Locale.ROOT);
        String kind = potion.trim().toLowerCase(Locale.ROOT);
        boolean fine = true;
        if (!StackKey.POTION_BOTTLES.contains(bottle)) {
            invalid.add(at + "potion 只配药水瓶用（item 写 minecraft:potion、minecraft:splash_potion 或 "
                    + "minecraft:lingering_potion，不写当普通药水瓶），这里配的是 " + item);
            fine = false;
        }
        if (kind.isEmpty() || !registeredIds.ids(IdKind.POTION).contains(kind)) {
            invalid.add(at + registeredIds.missing(IdKind.POTION, potion));
            fine = false;
        }
        return fine ? WantedItem.ofPotion(bottle, kind) : null;
    }

    // 拿东西在哪做都一样：被自卫撤离带离原地后，从新地点重新看现场接着拿，不停在半路等 LLM。
    @Override public boolean resumesAnywhere() {
        return true;
    }

    @Override public void registerTasks(TaskFactories factories) {
        factories.register(ObtainItems.class, input -> new ObtainTask(input, acquisition, backpack, offhand, tags,
                new ObtainLedgers(leftCooking, leftStations, dugPits, chainLedger), names));
    }

    /** 每条途径一句说明，写进参数表：craft 工作台上做出来（含石切台）；smelt 熔炉里烧出来…… */
    private String describeVias() {
        return vias.stream().map(via -> via.name() + " " + via.description())
                .collect(Collectors.joining("；"));
    }

    /** 参数在游戏里立不住：一次报全，不进世界，不安排任何角色动作。 */
    private StepDecision invalidGoal(List<String> problems) {
        return new StepDecision.Finish(TaskResult.builder(TaskResult.Status.FAILED,
                        "没有开始拿：参数有问题——" + String.join("；", problems))
                .problem(Problem.of(Problem.Kind.INVALID_PARAMETER,
                        String.join("；", problems), "改一下参数再试")).build());
    }

    private int count(ParamValues params) {
        return params.has("count") ? (int) params.integer("count") : 1;
    }

    private String purposeLabel(Goal goal) {
        return goal.purpose() == null || goal.purpose().isBlank() ? "按需要拿取" : goal.purpose();
    }

    private String describeText(List<ItemRequest> requests) {
        if (requests.size() == 1) {
            ItemRequest only = requests.getFirst();
            return "再拿 " + only.count() + " 个 " + only.wanted().specifier();
        }
        return "再拿 " + requests.stream()
                .map(request -> request.count() + " 个 " + request.wanted().specifier())
                .collect(Collectors.joining("、"));
    }

    /**
     * 把 via、radius、max_distance 换成引擎认的限定；via 没给就是全部途径都参与。
     * obtain 这一场一炉要烧一分钟以上就装好炉先走、到点回来取，不在炉边守着。
     */
    private ItemAcquisition.Scope scope(ParamValues params) {
        Set<String> vias = params.has("via") ? Set.of(params.text("via")) : Set.of();
        Double maxDistance = params.has("max_distance") ? Double.valueOf(params.integer("max_distance")) : null;
        Integer radius = params.has("radius") ? Integer.valueOf((int) params.integer("radius")) : null;
        return new ItemAcquisition.Scope(vias, maxDistance, radius, true);
    }
}
