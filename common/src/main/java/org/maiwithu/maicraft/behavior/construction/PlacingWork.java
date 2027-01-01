// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.construction;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.maiwithu.maicraft.behavior.approach.BringsPlayerClose;
import org.maiwithu.maicraft.behavior.approach.PlacementSpots;
import org.maiwithu.maicraft.behavior.construction.spi.PlacementRules;
import org.maiwithu.maicraft.behavior.interaction.InteractionResult;
import org.maiwithu.maicraft.behavior.interaction.InteractionOutcome;
import org.maiwithu.maicraft.behavior.permission.PermissionCheck;
import org.maiwithu.maicraft.game.interaction.InteractionConfirmation;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.result.Change;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TaskRecords;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 砌筑：按施工顺序一格一格放。每格先看能从哪几面点，走到能点那一面的站位，用原版放置预测核对落下来是不是要的样子，
 * 把材料换到手上，点下去，按放置确认看结果。放不上的格先做别的，情况变了（旁边新放了方块、人换了一层站、
 * 挡着的生物过一会儿可能走开）再回头；什么都没变就想别的办法：只差站高一格就垫一级台阶站上去，没有能点的面就垫一条临时方块链；
 * 垫不了、垫了也放不上的，照各面试下来最常见的缘故（看不见要贴的那一面、走不到站位、放出来不是要的样子）记进结果。
 * 材料用完就停在材料尽头，缺的格如实记下。
 *
 * <p>像真人一样站一处把够得着的都放完再挪：同一层同一阶段里挑离人最近的那格先放，点哪一面先挑站着不动就够得着的。
 * 原先按蓝图顺序一格一格来，两排墙交替写的水槽就在两边来回跑，镜头跟着乱甩。
 */
final class PlacingWork extends ConstructionWork {

    private enum Step { APPROACH, HOLD, CLICK, TURN_HOLD, TURN_CLICK, RECLEAR }

    private static final Logger LOG = LoggerFactory.getLogger(PlacingWork.class);
    /** 同一面"到了却点不到"最多换几次站位。 */
    private static final int MAX_RESPOTS = 2;
    /** 正常单格放砖前发现被非目标实心方块重占（如上方黑沙塌落）时，同一格最多退回重清几次。 */
    private static final int MAX_RECLEAR_PER_CELL = 4;

    private final Permissions permissions;
    private final String purpose;
    private final Deque<PlannedCell> queue;
    /** 本次待砌集合是否为高度跨度 1 的单层连通铺面/窄路：为真时从远离出口的一端起手往回退着铺。 */
    private final boolean singleLayerStrip;
    /** 单层退着铺首次进层时锁定的远端起手锚点，避免随角色移动来回摆动。 */
    private BlockPos retreatTip;
    /** 当前这次走近站位的超时预算（刻）：近距避让缩至 80 刻，远距走近保持 400 刻。 */
    private long approachPatience = BringsPlayerClose.WALK_PATIENCE_TICKS;
    private final DeferredCells deferred = new DeferredCells();
    /** 走过去没走到之后人停在哪、要点的是哪一面：人没挪、附近也没新放方块之前，不再从同一处为同一面算路。 */
    private final Set<FailedApproach> failedApproaches = new HashSet<>();
    /** 现在第几刻：按时回头的格拿它算时候到没到。 */
    private long now;
    /** 已经为它垫过临时方块的格：同一格只垫一回。 */
    private final Set<BlockPos> scaffolded = new HashSet<>();
    /** 每一面都试过还没放成的格，最近一轮最常见的缘故：最后放弃这一格时照它交代。 */
    private final Map<BlockPos, PlacementAttempt.WhyNotPlaced> whyNot = new HashMap<>();
    /** 这次垫的临时方块：不在蓝图里，放好记进账本而不是工地。 */
    private final Set<BlockPos> temporaries = new HashSet<>();
    private PlacementAttempt attempt;
    /** 这一面站过、核对说够得着可实际点不到的站位：再靠近时不站这些格。 */
    private final Set<BlockPos> poorSpots = new HashSet<>();
    /** 判过是出口格（放完会把人围死）的格：先不砌，排到这一层最后，从外面砌。 */
    private final Set<BlockPos> wayOutCells = new HashSet<>();
    /** 这一面为"点不到"换过几次站位。 */
    private int respots;
    /** 放砖前发现被重占而退回重清的格及已重清次数：防止连续塌落死循环。 */
    private final Map<BlockPos, Integer> reclearCounts = new HashMap<>();
    private PlannedCell reclearing;
    private Step step;
    private ConstructionApi.Clicks.Click click;
    private int materialBefore;
    private int consumed;
    private final PlacementRecovery recovery;

    PlacingWork(ConstructionServices services, ConstructionSite site, TaskRecords records, Permissions permissions, String purpose,
                List<PlannedCell> cells) {
        super(services, site, records);
        this.permissions = permissions;
        this.purpose = purpose;
        this.queue = new ArrayDeque<>(cells);
        this.singleLayerStrip = PlacementOrder.isSingleLayerConnected(cells);
        this.recovery = new PlacementRecovery(services.attempts());
    }

    /** 一次没走到的走近：人停在哪一格，要去点哪一格的哪一面。 */
    record FailedApproach(BlockPos from, BlockPos clicked, Direction face) {}

    /** 补一轮队列的结果：补上了、这一阶段做完了、或者只剩按时回头的格要等一会儿。 */
    private enum Refill { REFILLED, DONE, WAIT }

    @Override protected void beforeAction(TickContext context) {
        // 靠近多刻后失败不会再进到达分支，走向这一面的每一刻都要在实际走动前认领。
        now = context.gameTick();
        recovery.advance(now);
    }

    @Override public void close() {
        super.close();
        recovery.cancel();
    }

    @Override protected ActionStatus advance(TickContext context) {
        now = context.gameTick();
        if (reclearing != null) return afterReclear();
        if (attempt != null) {
            return switch (step) {
                case APPROACH -> arrived();
                case HOLD -> clickNow();
                case CLICK -> settle();
                case TURN_HOLD -> startTurn();
                case TURN_CLICK -> settleTurn();
                case RECLEAR -> afterReclear();
            };
        }
        return nextCell();
    }

    // 挑下一格：已经对了的跳过（现场对上了就收下）；没材料的记缺；没有可点的面先放一放；受保护的不动。
    private ActionStatus nextCell() {
        recovery.failed(now); // 离开上一格时把没走完的试面按受阻结清
        while (true) {
            // 主队列空了就补一轮；补不出来（都放一放的格也处理完了）就是这一阶段做完。
            while (queue.isEmpty()) {
                switch (refill()) {
                    case DONE -> { return ActionStatus.done(); }
                    // 剩下的格都在等挡着的生物走开、别处又没活可干：站着等一会儿再回头。
                    case WAIT -> { return ActionStatus.running(); }
                    case REFILLED -> { }
                }
            }
            PlannedCell cell = pollNearest();
            boolean temporary = temporaries.contains(cell.pos());
            if (temporary ? TemporaryBlocks.solid(services.site(), cell.pos()) : !site.needsWork(cell.pos())) continue;
            // 先认这一格已经对上了再问别的：上一下其实放成了（确认说不清、被打断又回来），就不再缺料、问保护或再去点，
            // 免得自己刚装好的门被当成"玩家放的"记成受保护，还在旁边垫临时方块。
            if (!temporary && site.alreadyMatches(cell, services.site())) continue;
            String itemId = itemId(cell);
            if (!services.site().creative() && services.site().carried(itemId) <= 0) {
                if (!temporary) site.problem(Problem.Kind.NEED_ITEM, "缺 " + itemId, cell.pos());
                continue;
            }
            Optional<Problem> refused = services.guards().allows(PermissionCheck.WorldAction.PLACE_BLOCK, cell.pos(), null);
            if (refused.isPresent()) {
                if (!temporary) site.exclude(cell.pos(), CellEnding.PROTECTED, refused.get().kind(), refused.get().message());
                continue;
            }
            // 联动规则说要等别的格先放好（带漏斗等下面的带子）：等的格还没好就先放一放，做别的再回头。
            if (!site.waitingFor(cell).isEmpty()) {
                defer(cell, DeferredCells.Reason.WAITS_ON_OTHERS);
                continue;
            }
            // 垂向盖帽依赖门控：正下方 (x, y-1, z) 仍在未完成队列或延后表中时，禁止提前放置上方盖帽封死下层。
            if (!temporary && hasPendingCellBelow(cell)) {
                defer(cell, DeferredCells.Reason.WAITS_FOR_BELOW);
                continue;
            }
            // 对着哪一格放：多数就是它自己；规则说要对着别的格放而那一格被占着，怎么点都落不到这里。
            // 若是正常单格放砖前发现自己这一格被上方塌落重力方块（如黑沙、沙子）重新填实，直接退回重清该格，
            // 不进入贴面候选轮询、不把原格传进 guarded 禁止补救开路，也不无脑永久放弃。
            BlockPos placeAt = site.placements().placeAt(cell, services.site());
            if (!placeAt.equals(cell.pos()) && occupied(placeAt)) {
                site.exclude(cell.pos(), CellEnding.IMPOSSIBLE, Problem.Kind.NOT_POSSIBLE_HERE,
                        "要对着另一格放才落得到这里（动力辊这类会被下面的实心面抬高一格），那一格被占着");
                continue;
            }
            if (!temporary && reoccupied(cell, placeAt)) {
                return startReclear(cell);
            }
            List<PlacementAttempt.Candidate> candidates = PlacementOrder.reachableFirst(
                    PlacementAttempt.candidates(services.site(), cell, placeAt), services.site().feet());
            if (candidates.isEmpty()) {
                deferStuck(cell, PlacementAttempt.WhyNotPlaced.NO_FACE);
                continue;
            }
            attempt = new PlacementAttempt(cell, placeAt, temporary, candidates);
            return tryNextCandidate();
        }
    }

    // 同一层、同一阶段（清空、骨架、贴附件）里挑下一格：单层连通铺面/窄路从远端起手退着铺；
    // 常规建筑挑离人最近且顺手的一格，同时对与角色当前脚格/头格相交的格加罚降权。
    // 临时方块链要按链上的顺序垫，队头是临时方块时照原顺序。
    private PlannedCell pollNearest() {
        PlannedCell head = queue.peek();
        BlockPos feet = services.site().feet();
        if (head == null || feet == null || temporaries.contains(head.pos())) return queue.poll();
        Vec3 look = services.site().lookDirection();
        List<PlannedCell> tier = new ArrayList<>();
        for (PlannedCell cell : queue) {
            if (temporaries.contains(cell.pos()) || !PlacementOrder.sameTier(cell, head)) continue;
            tier.add(cell);
        }
        // 判过是出口格的不再挑：出口格先不砌，排到这一层其他格都砌完之后。
        tier.removeIf(cell -> wayOutCells.contains(cell.pos()));
        PlannedCell picked = null;
        while (!tier.isEmpty()) {
            if (singleLayerStrip) {
                if (retreatTip == null) retreatTip = PlacementOrder.retreatTip(tier, feet);
                picked = PlacementOrder.pickForSingleLayerRetreat(tier, retreatTip, feet, look);
            } else {
                tier.sort(Comparator.comparingDouble(
                        cell -> PlacementOrder.pickScore(cell, feet, look, PlacementOrder.WALK_TURN_TIEBREAKER)));
                picked = PlacementOrder.pickNearestReachable(tier,
                        cell -> PlacementOrder.reachableFromHere(services.site(), cell,
                                site.placements().placeAt(cell, services.site()), feet),
                        feet, look);
            }
            // 放完会把人围死的是出口格：记下来先不砌，等这一层其他格都完了再从外面砌。
            if (!marksWayOut(picked, feet)) break;
            wayOutCells.add(picked.pos().immutable());
            tier.remove(picked);
            picked = null;
        }
        // 这一层的格全是出口格，其他格都砌完了：轮到队头的出口格出列，从外面砌。
        if (picked == null) {
            queue.remove(head);
            return head;
        }
        queue.remove(picked);
        return picked;
    }

    // 这一格放完会不会把人围死（要放的格与还没砌的蓝图格一起当障碍，问出行层封死的坑）；人站得比蓝图最低层高时不问。
    private boolean marksWayOut(PlannedCell cell, BlockPos feet) {
        Set<BlockPos> pending = new HashSet<>();
        for (BlockPos pos : site.declared()) if (site.needsWork(pos)) pending.add(pos);
        if (!LeavesAWayOut.sealedAfterPlacing(services.sealedPocket(), cell.pos(), pending, site.lowestDeclaredY(), feet,
                LeavesAWayOut.MAX_DROP)) {
            return false;
        }
        LOG.info("[施工] 放 {}：放完会把人围在工地里，先砌别的格，最后从外面砌这一格", cell.pos().toShortString());
        return true;
    }

    // 主队列空了：情况变了的放一放的格排回来再试；什么都没变，就给最早放不上的那格想别的办法——
    // 只差站高一格就垫一级台阶站上去，没有能点的面就垫一条临时方块链；都不行如实记下放不成。
    private Refill refill() {
        if (deferred.isEmpty()) return Refill.DONE;
        List<PlannedCell> due = deferred.takeChanged(services.site().feet(), now, this::blockedByDependency);
        if (!due.isEmpty()) {
            queue.addAll(due);
            return Refill.REFILLED;
        }
        PlannedCell stuck = deferred.takeStuck(this::blockedByDependency).orElse(null);
        if (stuck == null) {
            if (deferred.waitingForTime()) return Refill.WAIT;
            // 先结算无法继续的格（如生物一直挡着或联动依赖没放成）：一旦下层格确认放弃，被盖帽门控压住的上层格下轮即解除拦截。
            for (DeferredCells.Left left : deferred.drainBlocked()) {
                BlockPos pos = left.cell().pos();
                if (wayOutCells.contains(pos)) { giveUpWayOut(pos); continue; }
                site.giveUp(pos, Problem.Kind.STUCK, left.reason() == DeferredCells.Reason.CREATURE_IN_THE_WAY
                        ? "被" + left.creature() + "挡着，前后等了 " + CREATURE_WAIT_SECONDS + " 秒没走开"
                        : "要等别的格先放好，那些格没放成");
            }
            return Refill.REFILLED;
        }
        // 垫过一回临时方块还是放不上：再垫也一样（实机放一张工作台垫了四块圆石、试了八千多次），如实记下这格为什么放不成。
        if (!scaffolded.add(stuck.pos().immutable())) {
            giveUp(stuck, null);
            return Refill.REFILLED;
        }
        // 这个工地不许垫（组装好的物理结构上，垫上去就成了船的一部分）：够不着就照实记够不着。
        if (!services.site().temporaryBlocksAllowed()) {
            giveUp(stuck, "够不着，在物理结构上不垫临时方块（会改船的重量和样子）");
            return Refill.REFILLED;
        }
        Optional<String> material = services.site().temporaryMaterial();
        boolean mayPlace = permissions.changeBlocks() != Permissions.BlockChanges.NONE;
        // 先看是不是只差站高一格：人站在地上眼睛够不过墙顶、看不见墙顶朝上那一面，就在墙边垫一块站上去。
        BlockPos placeAt = site.placements().placeAt(stuck, services.site());
        Optional<BlockPos> step = !mayPlace ? Optional.empty() : TemporaryBlocks.step(services.site(), stuck.pos(),
                PlacementAttempt.candidates(services.site(), stuck, placeAt), services.site().feet(), this::mayPlaceTemporary,
                new PlacementAttempt(stuck, placeAt, false, List.of()).occupied());
        List<BlockPos> blocks = step.map(List::of).orElseGet(() -> !mayPlace ? List.of()
                : TemporaryBlocks.chain(services.site(), stuck.pos(), this::mayPlaceTemporary, pos -> true));
        if (blocks.isEmpty() || material.isEmpty() || !services.site().creative() && services.site().carried(material.get()) < blocks.size()) {
            giveUp(stuck, blocks.isEmpty() ? "够不着，也找不到能垫临时方块接过去的路" : "够不着，身上的建材不够垫临时方块");
            return Refill.REFILLED;
        }
        BlockState state = BuiltInRegistries.BLOCK.get(ResourceLocation.parse(material.get())).defaultBlockState();
        for (BlockPos pos : blocks) {
            temporaries.add(pos.immutable());
            queue.add(PlannedCell.block(pos, state, Set.of()));
        }
        queue.add(stuck);
        records.attempt("为 " + stuck.pos().toShortString() + " 垫临时方块", step.isPresent()
                ? "站在地上点不到，在 " + step.get().toShortString() + " 垫一级台阶站上去"
                : "找到一条 " + blocks.size() + " 块的链");
        return Refill.REFILLED;
    }

    /** 生物挡着的格前后最多等多少秒：按时回头的次数乘每次隔的刻数。 */
    private static final long CREATURE_WAIT_SECONDS =
            DeferredCells.MAX_TIMED_RETRIES * DeferredCells.CREATURE_RETRY_TICKS / 20;

    // 放一放这一格：记下此刻人站在哪、已经放成了几块，情况变了再回头。
    private void defer(PlannedCell cell, DeferredCells.Reason reason) {
        deferred.defer(cell, reason, services.site().feet(), now);
    }

    // 这一下放不上的格先放一放，并记下为什么放不上：之后垫了临时方块还是不成、最后放弃它时照这句交代。
    private void deferStuck(PlannedCell cell, PlacementAttempt.WhyNotPlaced why) {
        whyNot.put(cell.pos().immutable(), why);
        defer(cell, DeferredCells.Reason.NO_FACE_WORKED);
    }

    // 每一面都试过还没放成：有生物挡着就等它走开再回头，不然按各面试下来最常见的缘故放一放。
    private void deferTried(PlacementAttempt tried) {
        if (tried.creatureInTheWay != null) {
            deferred.defer(tried.cell, DeferredCells.Reason.CREATURE_IN_THE_WAY, tried.creatureInTheWay,
                    services.site().feet(), now);
        } else {
            PlacementAttempt.WhyNotPlaced why = tried.mostly();
            deferStuck(tried.cell, why == null ? PlacementAttempt.WhyNotPlaced.NO_FACE : why);
        }
    }

    // 这一格这次放弃：照每一面试下来最常见的缘故记进现场问题，不只记在试过的办法里。
    // 站位、视线这类到不了的缘故，没垫成临时方块时说垫不成的那一句（最后卡在那里）；垫过还是放不上就说原来的缘故
    // （垫过的经过在试过的办法里）。点了不生效、放出来不对这类缘故照它自己说，不说成够不着。
    private void giveUp(PlannedCell cell, String notScaffolded) {
        if (wayOutCells.contains(cell.pos())) { giveUpWayOut(cell.pos()); return; }
        PlacementAttempt.WhyNotPlaced why = whyNot.getOrDefault(cell.pos(), PlacementAttempt.WhyNotPlaced.NO_FACE);
        boolean scaffoldSentence = notScaffolded != null && why.kind == Problem.Kind.UNREACHABLE;
        site.giveUp(cell.pos(), why.kind, scaffoldSentence ? notScaffolded : why.reason);
    }

    /** 出口格从外面砌不到（要贴的那一面朝里）：不硬砌也不为它垫，记下等下次从里面垫高再砌。 */
    private void giveUpWayOut(BlockPos pos) {
        site.giveUp(pos, Problem.Kind.UNREACHABLE, "从外面够不着要贴的那一面");
    }

    // 放成了一块：放一放的格拿它判断情况变没变；走不过去的记忆按影响清——只有旁边新放了方块才可能改变
    // "从这里走不到"的成立与否，远处的照旧留着；人挪了位置后记忆本来就不匹配，无需清理。
    private void blockPlaced(BlockPos pos) {
        deferred.changed(pos);
        failedApproaches.removeIf(failed -> invalidatedBy(pos, failed));
    }

    // 一条走不过去的记忆被这个新方块作废了吗：起点或点击面在新方块触及范围（交互距离 4.0 格加 1 格余量）内就算。
    static boolean invalidatedBy(BlockPos placed, FailedApproach failed) {
        double reach = PlacementOrder.REACH_FROM_HERE + 1;
        return (failed.from() != null && failed.from().distSqr(placed) <= reach * reach)
                || failed.clicked().distSqr(placed) <= reach * reach;
    }

    // 垂向盖帽依赖检查：正下方 (x, y-1, z) 仍在未完成队列或延后表中时，禁止提前放置正上方盖帽封死下层。
    private boolean hasPendingCellBelow(PlannedCell cell) {
        if (temporaries.contains(cell.pos())) return false;
        BlockPos below = cell.pos().below();
        if (deferred.contains(below)) return true;
        for (PlannedCell queued : queue) {
            if (!temporaries.contains(queued.pos()) && queued.pos().equals(below)) return true;
        }
        return false;
    }

    private boolean blockedByDependency(PlannedCell cell) {
        // 出口格不算等依赖的格：它不是够不着才放不上，是留给人出去的门，不交给垫台阶垫链那些办法。
        return !site.waitingFor(cell).isEmpty() || hasPendingCellBelow(cell) || wayOutCells.contains(cell.pos());
    }

    // 对着放的那一格被不可替换的东西占着（空气、水、草这类能直接放进去的不算）。
    private boolean occupied(BlockPos pos) {
        if (!services.site().loaded(pos)) return false;
        BlockState live = services.site().state(pos);
        return !live.isAir() && !live.canBeReplaced();
    }

    // 正常单格放砖前判断原格是不是又被非目标实心方块重占（例如清障后上方黑沙塌落填实）：
    // 双层半砖、雪层这类正在叠加完成的同种进度态不算重占。
    private boolean reoccupied(PlannedCell cell, BlockPos placeAt) {
        if (!placeAt.equals(cell.pos()) || !occupied(placeAt)) return false;
        return !PlacementPrediction.isProgress(cell, Blocks.AIR.defaultBlockState(), services.site().state(placeAt));
    }

    // 原格被塌落方块重占：先委托清障动作把该格清干净（不把原格放进 guarded 自锁），再排回队头继续砌筑。
    private ActionStatus startReclear(PlannedCell cell) {
        BlockPos pos = cell.pos().immutable();
        int tried = reclearCounts.getOrDefault(pos, 0);
        if (tried >= MAX_RECLEAR_PER_CELL) {
            site.giveUp(pos, Problem.Kind.STUCK, "清完后一再被塌落方块重占，放不上去");
            return nextCell();
        }
        if (services.digs() == null) {
            site.giveUp(pos, Problem.Kind.UNSUPPORTED, "那一格又被别的方块占住，且挖掘没接上，清不了");
            return nextCell();
        }
        reclearCounts.put(pos, tried + 1);
        reclearing = cell;
        step = Step.RECLEAR;
        LOG.info("[施工] 放 {}：原格又被 {} 占住，先退回重清再放", pos.toShortString(),
                BuiltInRegistries.BLOCK.getKey(services.site().state(pos).getBlock()));
        begin(new ClearingWork(services, site, records, permissions, List.of(cell), null),
                "重清被占住的 " + pos.toShortString());
        return ActionStatus.progressed();
    }

    // 重清收尾：清净了就放回队头立刻重砌，同时作废周边因被实心黑沙挡住而记下的坏走近；仍被占就再清直到上限。
    private ActionStatus afterReclear() {
        PlannedCell target = reclearing;
        reclearing = null;
        if (!site.needsWork(target.pos())) return nextCell();
        if (reoccupied(target, target.pos())) return startReclear(target);
        blockPlaced(target.pos());
        queue.addFirst(target);
        return nextCell();
    }

    // 临时方块只能垫在蓝图没声明的格上，而且许可与保护都放行。
    private boolean mayPlaceTemporary(BlockPos pos) {
        return !site.declared().contains(pos)
                && services.guards().allows(PermissionCheck.WorldAction.PLACE_BLOCK, pos, null).isEmpty();
    }

    // 走近站位这一趟也有限时：近距避让（目标距当前格 < 3 格）缩至 80 刻快速切候选面或延后，远距保持 400 刻。
    @Override protected long maxActionTicks(Action current) {
        return step == Step.APPROACH ? approachPatience : Long.MAX_VALUE;
    }

    private ActionStatus tryNextCandidate() {
        // 上一面没点成（出岔子、说没生效）再换一面之前先看现场：方块其实已经落成要的样子，就收下这一格，
        // 不再从别的面点一个已经占着的格，也不为它垫临时方块。是这一下点成的（耗材也扣了）就照放好记账，
        // 结果里写明放了，不让 LLM 看着"没有变化"再去猜门到底装上没有。
        if (!attempt.temporary && landedAnyway()) {
            recovery.placed(now); // 落点已经是要的样子，这一面试成了
            int used = materialBefore < 0 ? 0 : materialBefore - services.site().carried(itemId(attempt.cell));
            consumed += used;
            blockPlaced(attempt.cell.pos());
            records.change(new Change(Change.Kind.BLOCK_PLACED, itemId(attempt.cell), 1, attempt.cell.pos().toShortString()));
            return finish();
        }
        if (!attempt.temporary && site.alreadyMatches(attempt.cell, services.site())) {
            attempt = null;
            return nextCell();
        }
        recovery.failed(now); // 上一面没试成，先把那一面试的经过结清再挑下一面
        // 从这里去点这一面刚才走过去没走到：人没挪、附近也没新放方块，再算一次路还是一样，直接看下一面。
        while (attempt.hasNext() && failedApproaches.contains(approachKey(attempt.peek()))) {
            PlacementAttempt.Candidate skipped = attempt.next();
            attempt.missed(PlacementAttempt.WhyNotPlaced.NO_SPOT);
            LOG.info("[施工] 放 {}：刚才从 {} 走不到能点 {} 的 {} 面的位置，人没挪，不再算路", attempt.cell.pos().toShortString(),
                    services.site().feet().toShortString(), skipped.clicked().toShortString(), skipped.face());
        }
        if (!attempt.hasNext()) {
            // 每一面都试过了：先放一放，做别的格，情况变了（或挡着的生物过一会儿走开）再回头。
            deferTried(attempt);
            attempt = null;
            return nextCell();
        }
        // 已经从原地试过却走不到的面即便排在队尾也不参与优选，仍由原有逐面逻辑负责跳过。
        List<PlacementAttempt.Candidate> remaining = attempt.remaining().stream()
                .filter(face -> !failedApproaches.contains(approachKey(face))).toList();
        PlacementAttempt.Candidate preferred = recovery.choose(services, attempt.cell, remaining, itemId(attempt.cell));
        PlacementAttempt.Candidate candidate = preferred == null ? attempt.next() : attempt.nextChosen(preferred);
        recovery.begin(attempt.cell, candidate, itemId(attempt.cell), services, now);
        poorSpots.clear();
        respots = 0;
        step = Step.APPROACH;
        // 施工时走来走去难查：每次为一格换一面去点都记一行，人在哪、要去点哪一面，实机日志里看得出在折腾什么。
        LOG.info("[施工] 放 {}：去点 {} 的 {} 面（人在 {}）", attempt.cell.pos().toShortString(),
                candidate.clicked().toShortString(), candidate.face(),
                services.site().feet() == null ? "未知" : services.site().feet().toShortString());
        approach(candidate);
        return ActionStatus.progressed();
    }

    // 走到能点这一面的站位：避开放下后会占住的格，以及这一面已经站过却点不到的位置；
    // 带上蓝图声明范围：高处站位的脚下是自己这次要砌的墙和柱时，走不通一个不整批砍，挨个试到候选用尽再进补救；
    // 透传略短于外层限时的走步总预算（80 刻或 400 刻均提前 20 刻），让靠近在外层强杀前自主收场。
    private void approach(PlacementAttempt.Candidate candidate) {
        Set<BlockPos> avoid = Set.copyOf(poorSpots);
        approachPatience = PlacementOrder.approachPatienceTicks(services.site().feet(), attempt.cell.pos());
        long walkBudget = Math.max(1L, approachPatience - 20L);
        begin(services.close().toward(PlacementSpots.faceTarget(candidate.clicked(), candidate.face()), permissions,
                        PlacementSpots.avoiding(attempt.occupied(), avoid::contains),
                        site.declared()::contains, walkBudget),
                "走到能点 " + candidate.clicked().toShortString() + " " + candidate.face() + " 面的位置");
    }

    // 到了：用原版的放置规则试算这一下会放成什么；不是要的样子就换一面。
    // 走过来的途中上方重力方块又塌下来填实原格时，直接退回重清，不把贴面被封死当成"看不见"。
    private ActionStatus arrived() {
        logApproachPlaced();
        if (!attempt.temporary && reoccupied(attempt.cell, attempt.placeAt)) {
            PlannedCell blocked = attempt.cell;
            attempt = null;
            return startReclear(blocked);
        }
        PlacementAttempt.Candidate candidate = attempt.current();
        Optional<PlacementPrediction.Placement> predicted = services.placements().predict(attempt.cell, attempt.placeAt,
                candidate.clicked(), candidate.face());
        BlockState live = services.site().loaded(attempt.cell.pos()) ? services.site().state(attempt.cell.pos()) : null;
        boolean exact = predicted.isPresent() && predicted.get().predicted() != null && live != null
                && (PlacementPrediction.complete(attempt.cell, predicted.get().predicted())
                || PlacementPrediction.isProgress(attempt.cell, live, predicted.get().predicted()));
        // 站位核对说够得着、到了却点不到那一面（人没站在格子正中、视线擦边）：像玩家一样挪个地方再点，
        // 换两次还不行才换下一面。原先一次点不到就换面，换遍了就垫脚手架、又收掉，接线在半空一节都没放上。
        if (predicted.isEmpty() && respots < MAX_RESPOTS && services.site().feet() != null) {
            respots++;
            poorSpots.add(services.site().feet().immutable());
            LOG.info("[施工] 放 {}：在 {} 点不到 {} 的 {} 面，换个站位再点", attempt.cell.pos().toShortString(),
                    services.site().feet().toShortString(), candidate.clicked().toShortString(), candidate.face());
            step = Step.APPROACH;
            approach(candidate);
            return ActionStatus.progressed();
        }
        // 原版放出来朝向不对，但能拿扳手转到要的样子（机械动力的方向机器）：像玩家一样照放，放下后用扳手转到位。
        // 原先站着、蹲着都放不出朝下的机械手，换遍了面就记"每一面还是放不上"。
        boolean acceptable = exact || !attempt.temporary && predicted.isPresent() && predicted.get().predicted() != null
                && live != null && turnable(predicted.get().predicted());
        // 出口格最后从外面砌：站在这里点完这一面、这一块放好，人就被关进封死的那一片了，这一面不点，换下一面。
        // 换遍都没有从外面点得着的面时，按各面都没放成收场，最后照"从外面够不着要贴的那一面"交代（见 giveUp）。
        if (acceptable && wayOutCells.contains(attempt.cell.pos())
                && LeavesAWayOut.sealedAfterPlacing(services.sealedPocket(), attempt.cell.pos(), Set.of(),
                        site.lowestDeclaredY(), services.site().feet(), LeavesAWayOut.MAX_DROP)) {
            attempt.missed(PlacementAttempt.WhyNotPlaced.NO_SPOT);
            records.attempt("从 " + candidate.clicked().toShortString() + " 的 " + candidate.face() + " 面放 " + attempt.cell.pos().toShortString(),
                    "放完这一面人就出不了工地，这一面要站在工地外面点");
            return tryNextCandidate();
        }
        if (acceptable && !exact) {
            attempt.turnAfter = true;
            LOG.info("[施工] 放 {}：放出来会是 {}，放下后用扳手转到位", attempt.cell.pos().toShortString(),
                    predicted.get().predicted());
        }
        // 站位、朝向都对，原版却说这一下落不下来：看放下后会占住的格里是不是站着生物（门口的女仆、狐狸）。
        // 是就记下它，这格等它走开再回头；格里没有生物的（物品放不住、门上半格被占）照普通放不上处理。
        Optional<String> creatureHere = predicted.isPresent() && predicted.get().predicted() == null
                ? attempt.creatureIn(services.site()) : Optional.empty();
        creatureHere.ifPresent(creature -> attempt.creatureInTheWay = "站在这一格里的 " + creature);
        if (!acceptable) {
            String why = predicted.isEmpty() ? "点不到那一面"
                    : creatureHere.map(creature -> "这一格里站着 " + creature)
                            .orElse("会放成 " + predicted.get().predicted());
            LOG.info("[施工] 放 {}：从 {} 的 {} 面不行（{}）", attempt.cell.pos().toShortString(),
                    candidate.clicked().toShortString(), candidate.face(), why);
            // 站过几处都点不到这一面算看不见；原版说放出来不是要的样子算放不成那个样子。生物挡着的另有交代。
            if (predicted.isEmpty()) attempt.missed(PlacementAttempt.WhyNotPlaced.HIDDEN);
            else if (creatureHere.isEmpty()) attempt.missed(PlacementAttempt.WhyNotPlaced.WRONG_SHAPE);
            records.attempt("从 " + candidate.clicked().toShortString() + " 的 " + candidate.face() + " 面放 " + attempt.cell.pos().toShortString(),
                    predicted.isEmpty() ? "从这里点不到那一面"
                            : creatureHere.map(creature -> "这一格里站着 " + creature + "，原版不让放")
                                    .orElse("原版会放成 " + predicted.get().predicted() + "，不是要的样子"));
            return tryNextCandidate();
        }
        attempt.placement = predicted.get();
        return hold();
    }

    // 把材料换到手上：在手上就点；在身上就换；身上没有就是材料尽头。
    private ActionStatus hold() {
        String itemId = itemId(attempt.cell);
        return switch (services.hand().hold(itemId)) {
            case ConstructionApi.HoldPlan.Ready ready -> clickNow();
            case ConstructionApi.HoldPlan.Move move -> {
                step = Step.HOLD;
                begin(move.action(), "把 " + itemId + " 换到手上");
                yield ActionStatus.progressed();
            }
            case ConstructionApi.HoldPlan.NotCarried notCarried -> {
                if (!attempt.temporary) site.problem(Problem.Kind.NEED_ITEM, "缺 " + itemId, attempt.cell.pos());
                attempt = null;
                yield nextCell();
            }
            case ConstructionApi.HoldPlan.Cannot cannot -> {
                records.attempt("把 " + itemId + " 换到手上", cannot.problem().message());
                deferStuck(attempt.cell, PlacementAttempt.WhyNotPlaced.NOT_IN_HAND);
                attempt = null;
                yield nextCell();
            }
        };
    }

    // 出手前冻结现场：主格与另一半的状态、身上的件数；会开界面的方块潜行着点。
    private ActionStatus clickNow() {
        PlannedCell cell = attempt.cell;
        // 备料或走位后，门口可能多了通行需求，可替换的格子也可能已经不是草。
        if (site.changed(cell)) return ActionStatus.failed(SiteSurvey.changedAt(cell.pos()));
        Map<BlockPos, BlockState> before = new HashMap<>();
        before.put(cell.pos(), services.site().state(cell.pos()));
        for (var effect : PlacementPrediction.generatedBy(cell.pos(), attempt.placement.predicted())) before.put(effect.pos(), services.site().state(effect.pos()));
        materialBefore = services.site().creative() ? -1 : services.site().carried(itemId(cell));
        attempt.confirmation = new PlacementConfirmation(cell, before, attempt.placement.predicted(), materialBefore);
        // 点会开界面的方块要蹲着；试算时蹲着才放得出要的朝向的，也蹲着点。
        boolean sneak = attempt.placement.sneak() || services.placements().requiresSneak(attempt.placement.clicked());
        click = services.clicks().place(cell, attempt.placement, sneak, attempt.confirmation);
        step = Step.CLICK;
        begin(click.action(), "放 " + cell.pos().toShortString());
        return ActionStatus.progressed();
    }

    // 看结果：生效了记变化，没放满（双层半砖、雪层）再点；没生效换一面；说不清的记未确认，不再赌第二次。
    private ActionStatus settle() {
        InteractionResult result = click.result() == null ? null : click.result().get();
        PlannedCell cell = attempt.cell;
        String itemId = itemId(cell);
        if (result == null || result.outcome() == null) return unconfirmed(cell, itemId, "没有结论");
        return switch (result.outcome()) {
            case APPLIED -> {
                recordBlockPlaced(cell, itemId);
                BlockState live = services.site().state(cell.pos());
                // 放下来朝向不对、能拿扳手转到位（照放的，或预测说放得成却落成了别的朝向）：转到位再收下。
                if (!PlacementPrediction.complete(cell, live) && !attempt.temporary && (attempt.turnAfter || turnable(live))) {
                    yield startTurn();
                }
                if (PlacementPrediction.complete(cell, live) || attempt.uses >= PlacementPrediction.maximumUses(cell)) yield finish();
                yield arrived();
            }
            case NOT_APPLIED -> {
                records.attempt("放 " + cell.pos().toShortString(), "没生效：" + result.scene());
                attempt.missed(PlacementAttempt.WhyNotPlaced.NO_EFFECT);
                yield tryNextCandidate();
            }
            case UNEXPECTED -> settleDiverged(result.scene());
            case UNCONFIRMED -> unconfirmed(cell, itemId, result.scene());
        };
    }

    private void recordBlockPlaced(PlannedCell cell, String itemId) {
        recovery.placed(now); // 放下成功，这一面的尝试到此完成
        int used = materialBefore < 0 ? 0 : Math.max(0, materialBefore - services.site().carried(itemId));
        consumed += used;
        attempt.uses++;
        blockPlaced(cell.pos());
        records.change(new Change(Change.Kind.BLOCK_PLACED, itemId, 1, (attempt.temporary ? "临时方块 " : "") + cell.pos().toShortString()));
    }

    // 落点格已经发生变化但与预期不符（例如方向机器落地朝向不对）：
    // 能用扳手转正时先按已落地记账并转正；否则如实报出实际落地状态与落点格坐标，不当成没生效去换面重放。
    private ActionStatus settleDiverged(String scene) {
        PlannedCell cell = attempt.cell;
        String itemId = itemId(cell);
        BlockState live = services.site().loaded(cell.pos()) ? services.site().state(cell.pos()) : null;
        if (!attempt.temporary && live != null && turnable(live)) {
            recordBlockPlaced(cell, itemId);
            return startTurn();
        }
        records.attempt("放 " + cell.pos().toShortString(), "已落地但与预期不符：" + scene);
        site.problem(Problem.Kind.STUCK, "目标格 " + cell.pos().toShortString() + " 已落地但状态与预期不符：" + scene, cell.pos());
        return abandonCell();
    }

    // 这一格点过一下，现场已经是要的样子，身上的耗材也少了（创造模式不看耗材）：就是这一下放成的。
    private boolean landedAnyway() {
        PlannedCell cell = attempt.cell;
        if (attempt.confirmation == null || !services.site().loaded(cell.pos())
                || !PlacementPrediction.complete(cell, services.site().state(cell.pos()))) return false;
        return materialBefore < 0 || services.site().carried(itemId(cell)) < materialBefore;
    }

    // 这样放出来能不能拿扳手转到要的样子：规则说转得到、身上有那件工具才算。
    private boolean turnable(BlockState placed) {
        return services.placements().turnsTo(placed, state -> PlacementPrediction.complete(attempt.cell, state))
                .filter(turns -> services.site().creative() || services.site().carried(toolId(turns)) > 0)
                .isPresent();
    }

    // 扳手转到位：按此刻的样子重算要点哪几面，拿扳手点第一面，点完再看；转到了、转不到、没扳手、
    // 点满四下都照现在的样子收下，还不对的由整机比对交代。
    private ActionStatus startTurn() {
        PlannedCell cell = attempt.cell;
        BlockState live = services.site().state(cell.pos());
        if (PlacementPrediction.complete(cell, live)) return finish();
        Optional<PlacementRules.Turns> turns = attempt.turnsLeft <= 0 ? Optional.empty()
                : services.placements().turnsTo(live, state -> PlacementPrediction.complete(cell, state));
        if (turns.isEmpty() || turns.get().faces().isEmpty()) {
            records.attempt("用扳手把 " + cell.pos().toShortString() + " 转到要的样子", "转不到，现在是 " + live);
            return finish();
        }
        String tool = toolId(turns.get());
        return switch (services.hand().hold(tool)) {
            case ConstructionApi.HoldPlan.Ready ready -> clickTurn(turns.get().faces().getFirst(), live);
            case ConstructionApi.HoldPlan.Move move -> {
                step = Step.TURN_HOLD;
                begin(move.action(), "把 " + tool + " 换到手上");
                yield ActionStatus.progressed();
            }
            case ConstructionApi.HoldPlan.NotCarried notCarried -> {
                records.attempt("用扳手把 " + cell.pos().toShortString() + " 转到要的样子", "身上没有 " + tool);
                yield finish();
            }
            case ConstructionApi.HoldPlan.Cannot cannot -> {
                records.attempt("把 " + tool + " 换到手上", cannot.problem().message());
                yield finish();
            }
        };
    }

    // 点一面：不潜行（潜行右键是拆下来），那一格变了样才算转了一下。
    private ActionStatus clickTurn(Direction face, BlockState before) {
        attempt.turnsLeft--;
        BlockPos pos = attempt.cell.pos();
        click = services.clicks().turn(pos, face, InteractionConfirmation.blockChanged(pos, before));
        step = Step.TURN_CLICK;
        begin(click.action(), "用扳手点 " + pos.toShortString() + " 的 " + face.getName() + " 面");
        return ActionStatus.progressed();
    }

    // 转了一下：记一笔接着看还要不要转；没转动、说不清就照现在的样子收下。
    private ActionStatus settleTurn() {
        InteractionResult result = click.result() == null ? null : click.result().get();
        BlockPos pos = attempt.cell.pos();
        if (result != null && result.outcome() == InteractionOutcome.APPLIED) {
            BlockState now = services.site().state(pos);
            records.change(new Change(Change.Kind.BLOCK_CHANGED, BuiltInRegistries.BLOCK.getKey(now.getBlock()).toString(), 1,
                    "用扳手把 " + pos.toShortString() + " 转成 " + now));
            return startTurn();
        }
        records.attempt("用扳手转 " + pos.toShortString(), result == null ? "没有结论" : "没转动：" + result.scene());
        return finish();
    }

    private static String toolId(PlacementRules.Turns turns) { return BuiltInRegistries.ITEM.getKey(turns.tool()).toString(); }

    private ActionStatus unconfirmed(PlannedCell cell, String itemId, String scene) {
        records.unconfirmed(new Change(Change.Kind.BLOCK_PLACED, itemId, 1, cell.pos().toShortString() + "：" + scene));
        site.problem(Problem.Kind.STUCK, "放置结果没能确认，不敢再点", cell.pos());
        return abandonCell();
    }

    private ActionStatus finish() {
        PlannedCell cell = attempt.cell;
        if (attempt.temporary) services.ledger().temporaryPlaced(cell.pos(), BuiltInRegistries.BLOCK.getKey(cell.state().getBlock()).toString(), purpose);
        else site.placed(cell, consumed);
        return abandonCell();
    }

    private ActionStatus abandonCell() {
        attempt = null;
        consumed = 0;
        return nextCell();
    }

    @Override protected ActionStatus failed(TickContext context, ActionStatus.Failed failure) {
        LOG.info("[施工] {} 失败：{}", describe(), failure.problem().message());
        records.attempt(describe(), failure.problem().message());
        // 重清失败：清理动作内部已按真实原因记账或放弃，这里只清掉重清态后继续其余格子。
        if (reclearing != null) {
            if (failure.problem().kind() == Problem.Kind.NEED_APPROVAL) return failure;
            reclearing = null;
            return nextCell();
        }
        // 扳手转到一半出了岔子：方块已经放下了，照现在的样子收下，差异交给整机比对。
        if (step == Step.TURN_HOLD || step == Step.TURN_CLICK) return finish();
        if (step == Step.HOLD) {
            deferStuck(attempt.cell, PlacementAttempt.WhyNotPlaced.NOT_IN_HAND);
            attempt = null;
            return nextCell();
        }
        // 走不到那一面：记下人停在哪、要点哪一面，人没挪就不再为它算路；然后换一面再试。
        if (step == Step.APPROACH) {
            logApproachPlaced();
            attempt.missed(PlacementAttempt.WhyNotPlaced.NO_SPOT);
            if (services.site().feet() != null && attempt.current() != null) failedApproaches.add(approachKey(attempt.current()));
        }
        // 点下去没点到那一面：看眼睛和那一面之间是不是挡着生物（跟到跟前的女仆）。是就记下它，
        // 每一面都试过还没放成时，这格等它走开再回头，而不是当成站位不好去垫方块。
        // 点的那一下说视线被挡、够不着（射线先碰上了别的方块）算看不见那一面，别的出岔子算点了没生效。
        if (step == Step.CLICK && attempt.current() != null) {
            InteractionResult result = click == null || click.result() == null ? null : click.result().get();
            if (result != null && result.outcome() == InteractionOutcome.UNEXPECTED) return settleDiverged(result.scene());
            if (result != null && result.outcome() == InteractionOutcome.UNCONFIRMED) {
                return unconfirmed(attempt.cell, itemId(attempt.cell), result.scene());
            }
            attempt.missed(failure.problem().kind() == Problem.Kind.UNREACHABLE
                    ? PlacementAttempt.WhyNotPlaced.HIDDEN : PlacementAttempt.WhyNotPlaced.NO_EFFECT);
            services.site().creatureBetween(attempt.current().clicked(), attempt.current().face())
                    .ifPresent(creature -> attempt.creatureInTheWay = "挡在人和要点的那一面之间的 " + creature);
        }
        return tryNextCandidate();
    }

    // 从人现在站的地方去点这一面。
    private FailedApproach approachKey(PlacementAttempt.Candidate candidate) {
        BlockPos feet = services.site().feet();
        return new FailedApproach(feet == null ? null : feet.immutable(), candidate.clicked(), candidate.face());
    }

    private static String itemId(PlannedCell cell) {
        return BuiltInRegistries.ITEM.getKey(cell.item()).toString();
    }
}
