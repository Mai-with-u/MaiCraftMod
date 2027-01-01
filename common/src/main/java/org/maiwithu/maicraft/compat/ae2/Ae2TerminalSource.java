// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.ae2;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.function.Supplier;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;

import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.spi.AcquireVia;
import org.maiwithu.maicraft.behavior.acquire.spi.AcquisitionCost;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemSource;
import org.maiwithu.maicraft.behavior.acquire.sources.SeenStockQuotes;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceContext;
import org.maiwithu.maicraft.behavior.acquire.spi.SourceQuote;
import org.maiwithu.maicraft.behavior.spi.PlayerServices;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.task.Action;

/**
 * ME 终端来源：从附近的 ME 终端取网络里已有的东西，途径 ae2。
 *
 * <p>报价时在角色周围已加载区块里找终端，问保护判断能不能取用（自己或自家人的才取用），
 * 按上次在终端里看到的网络存货挑一台：记得有货报明确数量；没有记得有货的就去看一眼，报不知道有多少，
 * 上次看不行（没连上网络、没有这样东西）的排在最后，旧记录只拿来排先后、不拿来拒绝。
 * 网络里的东西一直在变，记下的数只当线索，到了终端跟前以现场为准。
 * 动手前再核对终端还在、还能取用，然后交给从终端取货的动作。现货不够、网络里有样板时，取货动作在终端里下单补缺口，
 * 等成品进网络再取；所以记得有样板的终端按够数报价，不把缺口拆给手搓。
 *
 * <p>身上带着绑过访问点的无线终端时先用它：不用走路，拿到主手右键打开就是同一张网；
 * 超出访问点范围、没电时界面上写着原因，如实收场，引擎再去找附近装着的终端。
 */
public final class Ae2TerminalSource implements ItemSource {

    /** 这条途径：via 取 ae2 就只从 ME 终端取。 */
    public static final AcquireVia VIA = new AcquireVia("ae2",
            "从 ME 网络取：身上带着绑过的无线终端就直接拿出来开，不然去附近的 ME 终端；现货不够、有样板就在网络里下单合成补上，等做好再取（装了 AE2 才有）");

    /** 找终端的半径：与找箱子的一样，再远就不算顺手能拿。 */
    public static final int SEARCH_RADIUS_BLOCKS = 64;

    /** 走到终端前、点开、取、关上，大约几个动作：和开一只箱子差不多。 */
    private static final int ACTIONS_PER_VISIT = 4;

    private final PlayerServices services;
    private final TerminalTakes takes;
    private final SeenNetworkStock seen;
    private final Supplier<Instant> clock;
    /** 认终端：身上的无线终端、附近能用的装着的终端，和存东西共用一套认法。 */
    private final NearbyTerminals terminals;

    public Ae2TerminalSource(Ae2Compat compat, PlayerServices services, TerminalTakes takes, SeenNetworkStock seen,
            Supplier<Instant> clock) {
        this.services = Objects.requireNonNull(services, "services");
        this.takes = Objects.requireNonNull(takes, "takes");
        this.seen = Objects.requireNonNull(seen, "seen");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.terminals = new NearbyTerminals(compat, services, seen, clock);
    }

    @Override public String describe() {
        return "ME 终端";
    }

    @Override public AcquireVia via() {
        return VIA;
    }

    @Override public SourceQuote quote(ItemRequest request, SourceContext context) {
        PlayerContext player = services.context().get();
        if (player == null || player.gameLevel() == null) {
            return new SourceQuote.Unavailable(describe(), "角色不在世界里，找不了终端");
        }
        int radius = context.radiusBlocks() == null ? SEARCH_RADIUS_BLOCKS : context.radiusBlocks();
        WorldPosition here = context.characterAt();
        Instant now = clock.get();
        BlockPos feet = new BlockPos(here.x(), here.y(), here.z());
        // 身上的无线终端与附近装着的终端分开读，报价怎么选交给纯函数按处境决定；
        // 身上这台绑没绑上是一条游戏事实，无论走哪条路都写进报价说明，调用方看得出为什么这么走。
        Optional<String> bound = terminals.carriedWireless();
        Optional<String> unbound = bound.isEmpty() ? terminals.carriedUnboundWireless() : Optional.empty();
        // 没绑的才需要找访问点：绑好的不需要再去绑。
        Optional<Ae2Terminals.AccessPoint> point = unbound.isPresent()
                ? terminals.accessPointNear(feet, radius) : Optional.empty();
        Predicate<String> wanted = services.itemTags().matching(request.wanted());
        List<TerminalChooser.Candidate> candidates = terminals.around(feet, radius, context.permissions(), true);
        return quoteGiven(new CarriedWireless(bound, unbound, point),
                TerminalChooser.choose(candidates, wanted, request.wanted().describe(), radius),
                request, feet, seen.lastSeenWireless(now), wanted, radius, now);
    }

    /**
     * 报价时身上的无线终端是什么处境：绑好的直接拿出来开；还没绑的、附近有访问点就先绑定再取；
     * 还没绑而附近又没有访问点的，落到装着的终端上，说明里写明身上这台为什么这次用不上。
     * 纯函数，不读世界也不动手；身上的处境从联动入口的绑定读数来，只此一份判断。
     *
     * @param carried  身上的无线终端：绑好的物品 ID、还没绑的物品 ID、附近最近的无线访问点
     * @param placed   附近装着的终端里挑出的结论；身上没带绑好的终端时才用得上
     */
    static SourceQuote quoteGiven(CarriedWireless carried, TerminalChooser.Choice placed, ItemRequest request,
            BlockPos characterAt, Optional<SeenNetworkStock.Sighting> lastTimeWireless, Predicate<String> wanted,
            int radius, Instant now) {
        // 绑好的随身终端：不用走路就能开，比走去任何一台装着的终端都近，先报它。
        if (carried.bound().isPresent()) {
            return wirelessQuote(carried.bound().get(), request, lastTimeWireless, wanted);
        }
        if (carried.unbound().isPresent()) {
            // 附近有访问点：先走到它跟前把终端绑上，再打开看网络里有没有。
            if (carried.accessPoint().isPresent()) {
                return bindingQuote(carried.unbound().get(), carried.accessPoint().get(), characterAt);
            }
            // 附近没有访问点能绑：这次只能落到装着的终端上，但要把"身上这台为什么用不上"讲出来，
            // 免得调用方看着角色带着终端却跑回固定终端，不知道是没绑上还是没带上。
            return withNote(quoteFrom(placed, request, "ME 终端", now),
                    "身上的" + carried.unbound().get() + "还没绑定访问点，附近 " + radius
                            + " 格内也没有无线访问点能绑，这次不从它取");
        }
        return quoteFrom(placed, request, "ME 终端", now);
    }

    // 给报价补一句身上的无线终端的处境：报价照旧，说明变长，不改变给不给、给多少。
    private static SourceQuote withNote(SourceQuote quote, String note) {
        if (quote instanceof SourceQuote.Offer offer) {
            return new SourceQuote.Offer(offer.source(), offer.obtainableCount(), offer.cost(),
                    offer.risk() + "；" + note, offer.hint(), offer.searching(), offer.at(), offer.digging());
        }
        if (quote instanceof SourceQuote.Unavailable unavailable) {
            return new SourceQuote.Unavailable(unavailable.source(), unavailable.reason() + "；" + note);
        }
        return quote;
    }

    /** 报价时身上无线终端的处境：绑好的物品 ID、还没绑的物品 ID、附近最近的无线访问点。 */
    record CarriedWireless(Optional<String> bound, Optional<String> unbound,
            Optional<Ae2Terminals.AccessPoint> accessPoint) {
        CarriedWireless {
            bound = Objects.requireNonNull(bound, "bound");
            unbound = Objects.requireNonNull(unbound, "unbound");
            accessPoint = Objects.requireNonNull(accessPoint, "accessPoint");
        }
    }

    /**
     * 把挑终端的结论写成报价：记得有货报明确数量（不超过这次要的），记得网络里有样板按够数报（现货不够在终端里下单补上），
     * 没看过报不知道有多少，都用不上报给不了。报价线索记着是哪一格哪一面的终端，动手时原样带回来。
     * 现货不够要下单的，代价里算上站在终端前等网络做好缺口的时间：慢慢等 AE2 做几十件，未必比身上有料手搓快。
     */
    static SourceQuote quoteFrom(TerminalChooser.Choice choice, ItemRequest request, String source, Instant now) {
        return switch (choice) {
            case TerminalChooser.Known known -> new SourceQuote.Offer(source,
                    known.craftable() || known.unlimited()
                            ? request.count() : SeenStockQuotes.withinRequest(known.count(), request),
                    new AcquisitionCost(known.candidate().distance(), ACTIONS_PER_VISIT)
                            .withWait(orderWait(known.craftable(), known.count(), request)),
                    "记的是" + SeenStockQuotes.ago(known.candidate().seen().orElseThrow().seenAt(), now) + "在终端里看到的"
                            + (known.unlimited() ? "：网络里能无限供应这种东西"
                            : known.craftable() ? "：现货 " + known.count() + " 件，不够的在网络里下单合成" : "数")
                            + "，到了以终端里为准",
                    hint(known.candidate().terminal()));
            case TerminalChooser.Unknown unknown -> new SourceQuote.Offer(source, SourceQuote.Offer.UNKNOWN_COUNT,
                    new AcquisitionCost(unknown.candidate().distance(), ACTIONS_PER_VISIT),
                    unknown.lastTime().map(lastTime -> lastTime + "，不知道现在好了没有，去看一眼")
                            .orElse("这台终端这次还没开过，不知道网络里有什么"),
                    hint(unknown.candidate().terminal()));
            case TerminalChooser.None none -> new SourceQuote.Unavailable(source, none.reason());
        };
    }

    // 身上的无线终端这五分钟没开过、或上次存货没看全：打开看一眼，好让几种做法分出先后。
    @Override public Optional<Action> look(ItemRequest request, SourceContext context) {
        PlayerContext player = services.context().get();
        if (player == null || player.gameLevel() == null) return Optional.empty();
        Optional<String> wireless = terminals.carriedWireless();
        if (wireless.isEmpty()) return Optional.empty();
        Optional<SeenNetworkStock.Sighting> lastTime = seen.lastSeenWireless(clock.get());
        if (lastTime.isPresent() && lastTime.get().linked() && lastTime.get().complete()) return Optional.empty();
        return takes.lookWireless(wireless.get(), request);
    }

    @Override public Optional<Action> begin(ItemRequest request, SourceQuote.Offer offer, SourceContext context) {
        PlayerContext player = services.context().get();
        if (player == null || player.gameLevel() == null) return Optional.empty();
        // 报的是身上的无线终端：动手前再看一眼它还在身上，就拿出来打开。
        if (offer.hint().startsWith(WIRELESS_HINT)) {
            String itemId = offer.hint().substring(WIRELESS_HINT.length());
            return terminals.carriedWireless().filter(itemId::equals)
                    .flatMap(id -> takes.takeWireless(id, request, context.records()));
        }
        // 报的是"先绑定再取"：动手前核对终端还在身上没绑、访问点也还在，才走绑定加取货这一串。
        if (offer.hint().startsWith(BINDING_HINT)) {
            BindingAt at = BindingAt.parse(offer.hint());
            return terminals.carriedUnboundWireless().filter(at.itemId()::equals)
                    .flatMap(id -> terminals.accessPointAt(at.block())
                            .flatMap(point -> takes.pairAndTake(point, id, request,
                                    context.permissions(), context.records())));
        }
        String dimension = player.gameLevel().dimension().location().toString();
        TerminalAt at = TerminalAt.parse(offer.hint());
        // 到了动手时终端可能已经被拆、换了部件（忘掉它的记录），或刚问清是别人放的：交回空让引擎换路。
        return terminals.stillUsable(at.block(), at.side(), context.permissions())
                .flatMap(terminal -> takes.take(terminal, dimension, request, context.permissions(), context.records()));
    }

    /** 报价线索里标明"用身上的无线终端"的前缀，后面跟物品 ID。 */
    static final String WIRELESS_HINT = "wireless:";
    /** 报价线索里标明"先绑定再取"的前缀，后面跟物品 ID，再跟访问点的格子坐标。 */
    static final String BINDING_HINT = "bind:";
    /** 拿出无线终端、右键、取、关上，大约几个动作：不用走路。 */
    private static final int ACTIONS_WITH_WIRELESS = 3;
    /** 走到访问点、点开、放进、取回、关上，再拿出终端开，大约几个动作：绑定比直取多跑一趟。 */
    private static final int ACTIONS_THROUGH_BINDING = 7;

    /**
     * 身上无线终端还没绑定访问点时的报价：先走到访问点把它绑上，再打开看网络里有没有。
     * 有没有货要打开后才知道，按不知道有多少报；代价按走到访问点的路程算。
     */
    static SourceQuote bindingQuote(String itemId, Ae2Terminals.AccessPoint point, BlockPos characterAt) {
        double dx = point.block().getX() - characterAt.getX();
        double dy = point.block().getY() - characterAt.getY();
        double dz = point.block().getZ() - characterAt.getZ();
        int distance = (int) Math.sqrt(dx * dx + dy * dy + dz * dz);
        BlockPos block = point.block();
        String hint = BINDING_HINT + itemId + ":" + block.getX() + "," + block.getY() + "," + block.getZ();
        return new SourceQuote.Offer("ME 终端", SourceQuote.Offer.UNKNOWN_COUNT,
                new AcquisitionCost(distance, ACTIONS_THROUGH_BINDING),
                "身上的" + itemId + "还没绑定访问点：先走到 " + point.describe() + " 把它绑上，"
                        + "再打开看网络里有没有（绑定好了以后就不用再跑这一趟）",
                hint);
    }

    /** 从绑定报价的线索里解析：物品 ID 与访问点的格子。物品 ID 自己也带冒号，从最后一个冒号切开。 */
    record BindingAt(String itemId, BlockPos block) {
        static BindingAt parse(String hint) {
            String rest = hint.substring(BINDING_HINT.length());
            int split = rest.lastIndexOf(':');
            String itemId = rest.substring(0, split);
            String[] parts = rest.substring(split + 1).split(",");
            return new BindingAt(itemId, new BlockPos(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]),
                    Integer.parseInt(parts[2])));
        }
    }

    /**
     * 身上无线终端的报价。像玩家一样先看一眼 AE：这次还没打开过就按够数报（打开看一眼只要一两秒，
     * 没有的话引擎划掉它再换路，比先去手搓一整条链省事）；记得有现货报现货的数；记得有样板（不管现货够不够），
     * 按够数报、到了取完现货在网络里下单补上；上次没连上（超出范围、没电）照样报，写明上次的情况；
     * 五分钟内看过、网络里既没有也没样板，就不再去开。
     */
    static SourceQuote wirelessQuote(String itemId, ItemRequest request, Optional<SeenNetworkStock.Sighting> lastTime,
            Predicate<String> wanted) {
        AcquisitionCost cost = new AcquisitionCost(0, ACTIONS_WITH_WIRELESS);
        // 来源名与装着的终端用同一个：引擎按来源名划掉做砸了的来源。原先写成"身上的无线终端"，
        // 网络里没有这样东西时开了一趟一件没拿到，引擎划掉的名字对不上，又来问价又去开，实机转了五分多钟。
        String source = "ME 终端";
        String hint = WIRELESS_HINT + itemId;
        if (lastTime.isEmpty()) {
            return new SourceQuote.Offer(source, request.count(), cost,
                    "用身上的无线终端看一眼，这次还没打开过，有没有、有多少以界面里为准", hint);
        }
        SeenNetworkStock.Sighting seen = lastTime.get();
        if (!seen.linked()) {
            return new SourceQuote.Offer(source, SourceQuote.Offer.UNKNOWN_COUNT, cost,
                    "上次打开时没连上网络（超出范围或没电），不知道现在好了没有，打开看一眼", hint);
        }
        // 记得有样板、现货不够：缺口要在网络里下单等它做好，代价算上等的时间。
        AcquisitionCost ordering = cost.withWait(orderWait(seen.craftable(wanted), seen.count(wanted), request));
        if (seen.count(wanted) > 0 && seen.craftable(wanted)) {
            return new SourceQuote.Offer(source, request.count(), ordering,
                    "用身上的无线终端取，上次打开时现货 " + seen.count(wanted) + " 件，不够的在网络里下单合成", hint);
        }
        if (seen.count(wanted) > 0) {
            return new SourceQuote.Offer(source, SeenStockQuotes.withinRequest(seen.count(wanted), request), cost,
                    "用身上的无线终端取，记的是上次打开时看到的数，打开后以界面里为准", hint);
        }
        if (seen.craftable(wanted)) {
            return new SourceQuote.Offer(source, request.count(), ordering,
                    "网络里没现货但有样板，用身上的无线终端下单合成，等做好再取", hint);
        }
        // 创造存储元件这类无限来源：件数是哨兵值不进件数账，记得能无限供应就按够数报。
        if (seen.unlimited(wanted)) {
            return new SourceQuote.Offer(source, request.count(), cost,
                    "用身上的无线终端取，网络里能无限供应这种东西，有多少拿多少", hint);
        }
        // 上次只看到了第一包存货（取到想要的就关了，后面的包还没到）：没看见不等于没有，打开再看一眼。
        // 原先照着第一包说"没有"，AE 里明明有木头，拿木板、箱子五分钟内一律说网络里没有。
        if (!seen.complete()) {
            return new SourceQuote.Offer(source, SourceQuote.Offer.UNKNOWN_COUNT, cost,
                    "上次打开时存货还没同步齐，没看到这样东西，打开再看一眼", hint);
        }
        return new SourceQuote.Unavailable(source, "身上的无线终端连着的网络里，上次打开时既没有这样东西也没有样板");
    }

    // 现货不够、记得有样板时，要站在终端前等网络做好缺口的时长（刻）；现货够或没样板为 0。
    private static long orderWait(boolean craftable, long stock, ItemRequest request) {
        return craftable ? CraftWait.expectedTicks(request.count() - stock) : 0;
    }

    private SourceQuote wirelessQuote(String itemId, ItemRequest request, Instant now) {
        Predicate<String> wanted = services.itemTags().matching(request.wanted());
        return wirelessQuote(itemId, request, seen.lastSeenWireless(now), wanted);
    }

    // 报价线索的写法：引擎不解读，动手时原样带回来。
    private static String hint(Ae2Terminals.Terminal terminal) {
        BlockPos block = terminal.block();
        return block.getX() + "," + block.getY() + "," + block.getZ() + "," + terminal.side().getSerializedName();
    }

    /** 报价线索认的那一台终端：哪一格、哪一面。 */
    private record TerminalAt(BlockPos block, Direction side) {
        static TerminalAt parse(String hint) {
            String[] parts = hint.split(",");
            return new TerminalAt(new BlockPos(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]),
                    Integer.parseInt(parts[2])), Direction.byName(parts[3].toLowerCase(Locale.ROOT)));
        }
    }
}
