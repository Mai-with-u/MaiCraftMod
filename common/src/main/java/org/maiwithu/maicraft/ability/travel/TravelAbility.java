// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.travel;

import org.maiwithu.maicraft.behavior.experience.ActionCosts;
import org.maiwithu.maicraft.behavior.acquire.mining.DigsStairsDown;
import org.maiwithu.maicraft.behavior.acquire.mining.DigsStairsUp;
import org.maiwithu.maicraft.behavior.navigation.TerrainPermit;
import org.maiwithu.maicraft.behavior.navigation.WalkTo;
import org.maiwithu.maicraft.behavior.permission.ReadsCreatureSituation;
import org.maiwithu.maicraft.behavior.travel.planning.DestinationResolver;
import org.maiwithu.maicraft.behavior.travel.modes.DimensionTravelServices;
import org.maiwithu.maicraft.behavior.travel.modes.DimensionTravelTask;
import org.maiwithu.maicraft.behavior.travel.planning.JourneyTask;
import org.maiwithu.maicraft.behavior.travel.settle.OpenSkySpots;
import org.maiwithu.maicraft.behavior.travel.settle.ReachOpenSkyTask;
import org.maiwithu.maicraft.behavior.explore.cave.CaveEntrances;
import org.maiwithu.maicraft.behavior.travel.settle.ReadsPlacedBlocks;
import org.maiwithu.maicraft.behavior.travel.planning.SameDimensionTravel;
import org.maiwithu.maicraft.behavior.travel.planning.StandableWidening;
import org.maiwithu.maicraft.behavior.travel.planning.TravelDestination;
import org.maiwithu.maicraft.behavior.travel.settle.TravelProgressListener;
import org.maiwithu.maicraft.behavior.travel.settle.TravelTask;
import org.maiwithu.maicraft.behavior.travel.planning.TravelWorldView;
import org.maiwithu.maicraft.behavior.travel.spi.TravelMode;
import org.maiwithu.maicraft.behavior.travel.spi.TravelVia;
import org.maiwithu.maicraft.kernel.ability.AbilityDoc;
import org.maiwithu.maicraft.kernel.ability.AbilityModule;
import org.maiwithu.maicraft.kernel.ability.AbilitySpec;
import org.maiwithu.maicraft.kernel.ability.ExecutionMode;
import org.maiwithu.maicraft.kernel.ability.Listing;

import org.maiwithu.maicraft.kernel.goal.Goal;
import org.maiwithu.maicraft.kernel.goal.Permissions;

import org.maiwithu.maicraft.kernel.goal.StepContext;
import org.maiwithu.maicraft.kernel.goal.StepDecision;
import org.maiwithu.maicraft.kernel.goal.Target;
import org.maiwithu.maicraft.kernel.goal.TargetKind;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.param.ParamSpec;
import org.maiwithu.maicraft.kernel.param.ParamSpecs;
import org.maiwithu.maicraft.kernel.param.ParamType;
import org.maiwithu.maicraft.kernel.param.ParamValues;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.Task;
import org.maiwithu.maicraft.kernel.task.TaskFactories;

import com.google.gson.JsonElement;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;


/**
 * 出行能力：走到一个地方，包括去别的维度。能力只做薄皮——做决定时用玩家行为层的目的地解析器
 * 把目标对象落成目的地（说不清就向 LLM 提问，已经站在那里就直接结束）：同维度的目的地交给
 * 出行任务步行；落在别的维度或"就是去那个维度"交给跨维度任务（找活门、走进门、没门按许可建门、
 * 末地去要塞激活，到了带坐标的目的地接着步行）。装了联动的出行方式（电梯、喷气背包、火车）时，同维度的
 * 出行交给行程任务：近处走路，远处或走不通比各方式的报价，可用 via 指定方式。末地里还有原版自带的折跃门：
 * 主岛与外岛隔着虚空时只能过门，也交给行程任务；别的维度里没有用得上的方式，照原样直接步行。跨维度那一程前后在同一个
 * 维度里的那段（到了接着去坐标、外岛先过折跃门回主岛）也按这个取舍建，主世界一趟去外岛的坐标中途自己过门。目标写 here 而人在
 * 地下、屋里时交给回露天任务：旁边见天先走出去，许可动土时挖楼梯上去。需要的走到、解析、扫描、交互、
 * 施工这些现场部件都从构造函数传入；本能力不认任何具体的服务实现。
 */
public final class TravelAbility implements AbilityModule {

    /** 最多走多久没有给时的缺省：不设时限，交给进度跟踪按"有没有在前进"判断。 */
    private static final int NO_TIME_LIMIT = 0;
    /** 找活门范围的缺省（格）：查了这么远的已加载区没有门才轮到建门。 */
    private static final int DEFAULT_SEARCH_DISTANCE = 128;

    private final WalkTo walks;
    private final DestinationResolver resolver;
    private final ReadsPlacedBlocks placedBlocks;
    private final TravelProgressListener progressListener;
    private final DimensionTravelServices dimensionServices;
    private final TravelWorldView world;
    private final List<TravelMode> modes;
    /** 往上挖楼梯回地面；没接上为 null，回露天只走路。 */
    private final DigsStairsUp stairsUp;
    /** 往下挖台阶下探；没接上为 null，长下掘起步不了时拆不了下掘段。 */
    private final DigsStairsDown stairsDown;
    /** 钻洞进过的洞口：回露天离得近就走回去，远了排在最后。 */
    private final CaveEntrances caveEntrances;
    /** 跨维度那一程前后在同一个维度里的那段怎么建：和下达同维度出行同一个取舍。 */
    private final SameDimensionTravel sameDimension = new SameDimensionTrips();
    private final ActionCosts costs;
    /** 生物处境读取：起步扫"我牵着谁"、逐刻追拴绳连接；没接上为 null，牵行这层不启用。 */
    private final ReadsCreatureSituation leashFacts;

    /** 只走路：没有联动的出行方式，参数表里没有 via。 */
    public TravelAbility(WalkTo walks, DestinationResolver resolver,
            ReadsPlacedBlocks placedBlocks, TravelProgressListener progressListener,
            DimensionTravelServices dimensionServices) {
        this(walks, resolver, placedBlocks, progressListener, dimensionServices, null, List.of());
    }

    /**
     * @param world 行程任务读角色此刻在哪；没有出行方式时用不到，可以为 null
     * @param modes 联动登记的出行方式（包过一层）；为空时只走路，参数表里没有 via
     */
    public TravelAbility(WalkTo walks, DestinationResolver resolver,
            ReadsPlacedBlocks placedBlocks, TravelProgressListener progressListener,
            DimensionTravelServices dimensionServices, TravelWorldView world, List<TravelMode> modes) {
        this(walks, resolver, placedBlocks, progressListener, dimensionServices, world, modes, null);
    }

    /** @param stairsUp 往上挖楼梯回地面；为 null 时回露天只走路 */
    public TravelAbility(WalkTo walks, DestinationResolver resolver,
            ReadsPlacedBlocks placedBlocks, TravelProgressListener progressListener,
            DimensionTravelServices dimensionServices, TravelWorldView world, List<TravelMode> modes,
            DigsStairsUp stairsUp) {
        this(walks, resolver, placedBlocks, progressListener, dimensionServices, world, modes, stairsUp, null);
    }

    /**
     * @param stairsUp   往上挖楼梯回地面；为 null 时回露天只走路
     * @param stairsDown 往下挖台阶下探；为 null 时长下掘起步不了就照旧按走不通收场
     */
    public TravelAbility(WalkTo walks, DestinationResolver resolver,
            ReadsPlacedBlocks placedBlocks, TravelProgressListener progressListener,
            DimensionTravelServices dimensionServices, TravelWorldView world, List<TravelMode> modes,
            DigsStairsUp stairsUp, DigsStairsDown stairsDown) {
        this(walks, resolver, placedBlocks, progressListener, dimensionServices, world, modes, stairsUp, stairsDown,
                CaveEntrances.NONE);
    }

    /** @param caveEntrances 钻洞进过的洞口：回露天离得近就寻路走回去，远了排在挖楼梯、找远处露天之后 */
    public TravelAbility(WalkTo walks, DestinationResolver resolver,
            ReadsPlacedBlocks placedBlocks, TravelProgressListener progressListener,
            DimensionTravelServices dimensionServices, TravelWorldView world, List<TravelMode> modes,
            DigsStairsUp stairsUp, DigsStairsDown stairsDown, CaveEntrances caveEntrances) {
        this(walks, resolver, placedBlocks, progressListener, dimensionServices, world, modes, stairsUp, stairsDown,
                caveEntrances, null);
    }

    /**
     * 仅供测试：动作经验不带世界时钟（时刻一直是 -1），不接经验学习，出行方式间的估时只按原始估算。
     *
     * @param caveEntrances 钻洞进过的洞口：回露天离得近就寻路走回去，远了排在挖楼梯、找远处露天之后
     * @param leashFacts    生物处境读取：手里拴绳牵着动物时出行照它的脚步走；没接上为 null，这层不启用
     */
    public TravelAbility(WalkTo walks, DestinationResolver resolver,
            ReadsPlacedBlocks placedBlocks, TravelProgressListener progressListener,
            DimensionTravelServices dimensionServices, TravelWorldView world, List<TravelMode> modes,
            DigsStairsUp stairsUp, DigsStairsDown stairsDown, CaveEntrances caveEntrances,
            ReadsCreatureSituation leashFacts) {
        this(walks, resolver, placedBlocks, progressListener, dimensionServices, world, modes, stairsUp, stairsDown,
                caveEntrances, leashFacts, new ActionCosts());
    }

    /** 走路和换交通方式都参考本角色以前在附近走过的路。 */
    public TravelAbility(WalkTo walks, DestinationResolver resolver,
            ReadsPlacedBlocks placedBlocks, TravelProgressListener progressListener,
            DimensionTravelServices dimensionServices, TravelWorldView world, List<TravelMode> modes,
            DigsStairsUp stairsUp, DigsStairsDown stairsDown, CaveEntrances caveEntrances,
            ReadsCreatureSituation leashFacts, ActionCosts costs) {
        this.costs = costs;
        this.caveEntrances = caveEntrances;
        this.stairsUp = stairsUp;
        this.stairsDown = stairsDown;
        this.walks = walks;
        this.resolver = resolver;
        this.placedBlocks = placedBlocks;
        this.progressListener = progressListener;
        this.dimensionServices = dimensionServices;
        this.modes = List.copyOf(modes);
        if (!this.modes.isEmpty() && world == null) throw new IllegalArgumentException("有出行方式时要能读角色在哪");
        this.world = world;
        this.leashFacts = leashFacts;
    }

    @Override
    public AbilitySpec spec() {
        return new AbilitySpec(
                "maicraft:travel",
                "走到一个地方：给坐标、地点名、看得见的东西或往某方向走多远；给维度就是去那个维度",
                AbilityDoc.forAbility("travel"),
                params(),
                Set.of(TargetKind.HERE, TargetKind.SEEN, TargetKind.LANDMARK,
                        TargetKind.POSITION, TargetKind.DIMENSION, TargetKind.DIRECTION),
                ExecutionMode.CONTROLS_PLAYER,
                Set.of(),
                List.of(),
                Listing.LISTED);
    }

    // 参数表：装了联动的出行方式才有 via，可选值与说明由各方式自报，walk 打头。
    private ParamSpecs params() {
        List<ParamSpec> specs = new ArrayList<>(List.of(
                ParamSpec.of("radius", ParamType.NUMBER)
                        .range(0, 2048)
                        .doc("到达容差，单位格；不给时默认 2，目的地是门、台阶、门口时默认 1（站到那一格上或紧挨着）；"
                                + "给 0 表示必须站进那一格").build(),
                ParamSpec.of("strict_arrival", ParamType.BOOLEAN)
                        .defaultValue(false)
                        .doc("要不要严格到达：true 时目标落在水里等站不住的地方就如实失败，"
                                + "并给最近能站的岸格当建议落点，不自动挪；不给或 false 时自动挪到能站的岸格算到达，"
                                + "结果写明偏差").build(),
                ParamSpec.of("max_distance", ParamType.NUMBER)
                        .defaultValue(128.0).range(16, 2048)
                        .doc("找传送门的范围，单位格，默认 128；查遍已加载区没有门才建门").build(),
                ParamSpec.of("max_seconds", ParamType.INTEGER)
                        .doc("最多走多久（秒）；超时以卡住结束，写明停在哪、离目标多远").build()));
        if (!modes.isEmpty()) {
            List<TravelVia> vias = vias();
            specs.add(ParamSpec.of("via", ParamType.CHOICE)
                    .choices(vias.stream().map(TravelVia::name).toArray(String[]::new))
                    .doc("只用这种方式去（首尾免不了的步行除外），用不了会说明原因，不悄悄改走路；不给就近处走、远处挑最快的："
                            + vias.stream().map(via -> via.name() + " " + via.description())
                                    .collect(Collectors.joining("；"))).build());
            // 各方式自己的参数（电梯的 floor……）跟在 via 后面，同名的只留第一个。
            for (TravelMode mode : modes) {
                for (ParamSpec option : mode.options()) {
                    if (specs.stream().noneMatch(spec -> spec.name().equals(option.name()))) specs.add(option);
                }
            }
        }
        return ParamSpecs.of(specs.toArray(ParamSpec[]::new));
    }

    /** 可选的方式：走路打头，再按登记顺序列各方式，同名的只留第一个。 */
    private List<TravelVia> vias() {
        List<TravelVia> vias = new ArrayList<>(List.of(TravelVia.WALK));
        for (TravelMode mode : modes) {
            if (vias.stream().noneMatch(via -> via.name().equals(mode.via().name()))) vias.add(mode.via());
        }
        return vias;
    }

    @Override
    public StepDecision decide(StepContext step) {
        Goal goal = step.goal();
        // 给方式的话（floor、vehicle）就是用那种方式：没给 via 时按它算，via 给了别的就是参数自相矛盾。
        Choice choice = choose(goal.params());
        if (choice.problem() != null) return new StepDecision.Finish(TaskResult.failed("出行：参数对不上", choice.problem()));
        if (goal.target() == null) {
            if (choice.via() != null && (!choice.options().isEmpty() || goesAlone(choice.via()))) {
                // 只用那种方式、不往别处去：只坐电梯换楼层（via=elevator 加 floor），或过最近的一扇折跃门（via=end_gateway），不给 target。
                return new StepDecision.Run(new JourneyInput(new JourneyTask.Journey(null, choice.via(), choice.options(),
                        goal.permissions(), maxSeconds(goal)), TerrainPermit.of(goal.permissions())));
            }
            // 去哪必须用目标对象说明：没有目标对象就没有目的地，开局就结束，不猜脚边。
            return new StepDecision.Finish(TaskResult.failed("出行的目标没有说去哪",
                    Problem.of(Problem.Kind.UNSUPPORTED,
                            "出行的目标对象没有给：要用坐标、地点名、观察编号、维度或方向说明去哪")));
        }
        // 目标写 here：出行里"没给 y 就是地面上"，here 不带高度，就是脚下这一带头顶见天的地面。
        if (goal.target() instanceof Target.Here && world != null) return backToOpenSky(goal, choice.via());
        // 目的地现在就解析：坐标没给 y 走那一柱列，地标没记过就问，观察编号失效就如实结束；
        // 落在别的维度按维度路由认门，认不出的维度对在这里就以走不了结束。
        // strict_arrival 要严格到达：目标柱整列是水也不自动挪去岸格，如实失败并给建议落点。
        var resolution = resolver.resolve(goal.target(), radius(goal), goal.params().bool("strict_arrival"));
        if (resolution instanceof DestinationResolver.Resolution.Ready ready) {
            // 同维度：指定只走路，或没指定方式而这个维度没有用得上的方式（主世界里的折跃门），就是出行任务；
            // 否则交给行程，近处走、远处比报价、隔着虚空只能过折跃门、给了 via 只用它。
            String via = choice.via();
            TerrainPermit permit = TerrainPermit.of(goal.permissions());
            TravelDestination destination = roomy(snug(goal, ready.destination()));
            if (walksOnly(via)) {
                return new StepDecision.Run(new TravelInput(destination, maxSeconds(goal), permit, goal.permissions()));
            }
            return new StepDecision.Run(new JourneyInput(new JourneyTask.Journey(destination, via,
                    choice.options(), goal.permissions(), maxSeconds(goal)), permit));
        }
        if (resolution instanceof DestinationResolver.Resolution.CrossDimension cross) {
            return new StepDecision.Run(new DimensionTravelInput(cross.targetDimension(), cross.destination(),
                    searchDistance(goal), maxSeconds(goal), goal.permissions()));
        }
        if (resolution instanceof DestinationResolver.Resolution.AlreadyThere) {
            return new StepDecision.Finish(TaskResult.done("出行：开始时已经站在目的地"));
        }
        if (resolution instanceof DestinationResolver.Resolution.Unclear unclear) {
            // 问过一次就不再问同一个问题：LLM 选了"这次不去"就取消，其余按说不清目的地结束，让它换个说法重新下达。
            if (step.answers().isEmpty()) {
                return new StepDecision.Ask(unclear.question());
            }
            if (step.answers().contains("give_up")) {
                return new StepDecision.Finish(TaskResult.cancelled("出行：这次不去了"));
            }
            return new StepDecision.Finish(TaskResult.failed("出行：目的地说不清",
                    Problem.of(Problem.Kind.NOT_FOUND, unclear.question().text(),
                            "改用坐标或观察编号重新下达出行")));
        }
        return new StepDecision.Finish(TaskResult.failed("出行：去不了",
                ((DestinationResolver.Resolution.DeadEnd) resolution).problem()));
    }

    // 同一个维度里只走路：指定了 walk，或没指定方式而此刻所在维度没有用得上的方式（主世界里的折跃门）。
    // 下达同维度出行、跨维度那一程前后的那段都按这一条分出行任务还是行程。
    private boolean walksOnly(String via) {
        return TravelVia.WALK.name().equals(via) || via == null && !anyModeWorksHere();
    }

    // 这个维度有没有用得上的出行方式：联动的哪儿都算，末地折跃门只在末地算；读不到角色在哪按读到的维度为空问。
    private boolean anyModeWorksHere() {
        WorldPosition spot = world == null ? null : world.currentSpot();
        String dimension = spot == null ? null : spot.dimension();
        return modes.stream().anyMatch(mode -> mode.worksIn(dimension));
    }

    // 只给 via 不给 target 也知道送到哪的方式（过最近的一扇折跃门）。
    private boolean goesAlone(String via) {
        return modes.stream().anyMatch(mode -> mode.via().name().equals(via) && mode.goesWithoutDestination());
    }

    // 回露天：已经站在露天的地上就是到了；不然交给回露天任务。它只走路和挖楼梯，给了别的方式是参数自相矛盾。
    private StepDecision backToOpenSky(Goal goal, String via) {
        if (OpenSkySpots.standingUnderOpenSky(world)) {
            return new StepDecision.Finish(TaskResult.done("出行：开始时已经站在露天的地上"));
        }
        if (via != null && !TravelVia.WALK.name().equals(via)) {
            return new StepDecision.Finish(TaskResult.failed("出行：参数对不上", Problem.of(Problem.Kind.INVALID_PARAMETER,
                    "回露天地面（target=here）只走路和挖楼梯，用不上 via=" + via, "去掉 via")));
        }
        return new StepDecision.Run(new OpenSkyInput(maxSeconds(goal), goal.permissions()));
    }

    /** 用什么方式、给它的话；参数自相矛盾时带问题。 */
    private record Choice(String via, Map<String, String> options, Problem problem) {}

    /** 不给 radius 时的到达容差。 */
    static final double DEFAULT_RADIUS = 2.0;
    /** 目的地是门、台阶、门口时不给 radius 的到达容差：站到那一格上或紧挨着。 */
    static final double SNUG_RADIUS = 1.0;

    private static double radius(Goal goal) {
        return goal.params().has("radius") ? goal.params().number("radius") : DEFAULT_RADIUS;
    }

    // 去门、台阶、门口又没给 radius：容差收到 1 格，站到那一格上或紧挨着，不停在两格外的门前台阶下面就算到了。
    // 给了 radius 照给的；别的目的地照旧 2 格。
    private TravelDestination snug(Goal goal, TravelDestination destination) {
        if (world == null || goal.params().has("radius") || !destination.heightConfirmed()
                || destination.radius() <= SNUG_RADIUS || !world.doorwayOrStep(destination.center())) {
            return destination;
        }
        return new TravelDestination(destination.position(), true, SNUG_RADIUS, destination.arrivalNote());
    }

    // 目的地附近 radius 格里一格能站的都没有（床、桌子、墙、实心方块里）：放宽到最近有能站的那一圈。
    // 不然走路找不到终点，换喷气背包在屋顶上来回绕（实机 10-13 去床边 1 格，床四周不是墙就是床本身）。
    // 读不到现场（没加载、没给高度）照原样；判断收在容差放宽一份里，收场时重判同一份。
    private TravelDestination roomy(TravelDestination destination) {
        if (world == null || !destination.heightConfirmed()) return destination;
        return StandableWidening.widen(destination, (x, y, z) -> world.standable(x, y, z));
    }

    // via 与各方式自己的参数凑一起：给了哪种方式的参数就是那种方式，via 给了别的就说清对不上。
    private Choice choose(ParamValues params) {
        String via = params.has("via") ? params.text("via") : null;
        Map<String, String> options = new LinkedHashMap<>();
        String owner = null;
        for (TravelMode mode : modes) {
            for (ParamSpec option : mode.options()) {
                if (!params.has(option.name()) || options.containsKey(option.name())) continue;
                JsonElement value = params.toJson().get(option.name());
                options.put(option.name(), value.isJsonPrimitive() ? value.getAsString() : value.toString());
                owner = owner == null ? mode.via().name() : owner;
            }
        }
        if (owner != null && via != null && !via.equals(owner)) {
            return new Choice(via, options, Problem.of(Problem.Kind.INVALID_PARAMETER,
                    String.join("、", options.keySet()) + " 只配 via=" + owner + "，这次给的是 via=" + via,
                    "去掉 via，或改成 via=" + owner));
        }
        return new Choice(via != null ? via : owner, options, null);
    }

    // 出行本来就在挪地方：被自卫撤离带离原地后，从新地点接着往目的地走；两件事之间（看现场决定下一件做什么）也一样。
    @Override
    public boolean resumesAnywhere() {
        return true;
    }

    @Override
    public void registerTasks(TaskFactories factories) {
        // 每次运行新建出行任务；走到与垫方块记录通过闭包交给任务，不经全局单例。
        factories.register(TravelInput.class,
                input -> travelTask(input.destination(), input.maxSeconds(), input.permit(), input.permissions(), costs));
        factories.register(JourneyInput.class, input -> journeyTask(input.journey(), input.permit()));
        factories.register(OpenSkyInput.class, input -> {
            // 回露天：旁边见天先走出去，进来的洞口近就走回去，许可动土时挖楼梯上去，再不行找路走到远处的露天落脚处。
            return new ReachOpenSkyTask(input.maxSeconds(), input.permissions(), world, walks, stairsUp, placedBlocks,
                    caveEntrances);
        });
        factories.register(DimensionTravelInput.class, input -> {
            // 跨维度行程：找门、进门、建门与末地门房间都从这个任务里按阶段走；到了接着去坐标、
            // 外岛先过折跃门回主岛，交给和下达同维度出行同一个取舍的那一份。
            return new DimensionTravelTask(new DimensionTravelTask.Journey(input.targetDimension(),
                    input.destination(), input.searchDistance(), input.maxSeconds(), input.permissions()),
                    dimensionServices, sameDimension, costs.attempts());
        });
    }

    // 只走路的一趟：挖垫、泅渡、落地救援、脱困照出行任务的那一套；许可原件带上，长爬升拆爬升段挖楼梯、
    // 长下掘拆下掘段挖台阶时用。
    private Task travelTask(TravelDestination destination, int maxSeconds, TerrainPermit permit,
            Permissions permissions, ActionCosts walkingCosts) {
        // 手里拴绳牵着动物时出行照它的脚步走：拴绳连接读当刻的生物处境，双端同一份读法。
        return new TravelTask(destination, maxSeconds, permit, walks, placedBlocks, progressListener,
                world, stairsUp, stairsDown, permissions, leashFacts, walkingCosts);
    }

    // 换交通的行程：走路的几段每段新建一个出行任务，挖垫、泅渡、落地救援照只走路的那一套。
    private Task journeyTask(JourneyTask.Journey journey, TerrainPermit permit) {
        return new JourneyTask(journey, world, modes,
                destination -> travelTask(destination, journey.maxSeconds(), permit, journey.permissions(), null), costs);
    }

    /** 跨维度那一程前后在同一个维度里的那段怎么建；离线测试从这里拿来直接看它建出什么任务。 */
    SameDimensionTravel sameDimensionTravel() {
        return sameDimension;
    }

    /**
     * 跨维度那一程前后在同一个维度里的那段：和下达同维度出行同一个取舍。到了目标维度那一刻，那个维度有用得上的方式
     * （末地的折跃门）就交给行程，隔着虚空先过门；没有就只走路。只用一种方式送一段要它登记过，没登记就建不出来。
     */
    private final class SameDimensionTrips implements SameDimensionTravel {
        @Override public Task toward(TravelDestination destination, Permissions permissions, int maxSeconds) {
            TerrainPermit permit = TerrainPermit.of(permissions);
            if (walksOnly(null)) {
                return travelTask(destination, maxSeconds, permit, permissions, costs);
            }
            return journeyTask(new JourneyTask.Journey(destination, null, Map.of(), permissions, maxSeconds), permit);
        }

        @Override public Optional<Task> only(TravelVia via, Permissions permissions, int maxSeconds) {
            if (modes.stream().noneMatch(mode -> mode.via().name().equals(via.name()))) {
                return Optional.empty();
            }
            return Optional.of(journeyTask(new JourneyTask.Journey(null, via.name(), Map.of(), permissions, maxSeconds),
                    TerrainPermit.of(permissions)));
        }
    }

    /** 秒换内部用的整数时限；没给就不设时限。 */
    private int maxSeconds(Goal goal) {
        if (!goal.params().has("max_seconds")) {
            return NO_TIME_LIMIT;
        }
        long seconds = goal.params().integer("max_seconds");
        if (seconds <= 0 || seconds > Integer.MAX_VALUE / 20) {
            // 不给正数与给得过大同义：都不设时限，交给进度跟踪判断。
            return NO_TIME_LIMIT;
        }
        return (int) seconds;
    }

    /** 找门范围（格）；没给按缺省，给得不合理也按缺省。 */
    private int searchDistance(Goal goal) {
        if (!goal.params().has("max_distance")) {
            return DEFAULT_SEARCH_DISTANCE;
        }
        double given = goal.params().number("max_distance");
        return given <= 0 ? DEFAULT_SEARCH_DISTANCE : (int) Math.min(given, Integer.MAX_VALUE / 2);
    }
}
