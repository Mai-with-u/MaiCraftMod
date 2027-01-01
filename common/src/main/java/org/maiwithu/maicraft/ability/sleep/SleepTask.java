// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.sleep;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

import net.minecraft.core.BlockPos;

import org.maiwithu.maicraft.behavior.survival.beds.BedCandidate;
import org.maiwithu.maicraft.behavior.survival.beds.BedChooser;
import org.maiwithu.maicraft.behavior.survival.beds.BedRefusal;
import org.maiwithu.maicraft.behavior.survival.beds.BedScanner;
import org.maiwithu.maicraft.behavior.survival.beds.PlacesBed;
import org.maiwithu.maicraft.behavior.survival.beds.SleepRules;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.spi.WantedItem;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemNeeds;
import org.maiwithu.maicraft.behavior.approach.ApproachTarget;
import org.maiwithu.maicraft.behavior.approach.BringsPlayerClose;
import org.maiwithu.maicraft.game.interaction.InteractionConfirmation;
import org.maiwithu.maicraft.game.interaction.OverlayMessages;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.world.WorldTime;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.result.Change;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.ResultDetails;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.Next;
import org.maiwithu.maicraft.kernel.task.PhasedTask;
import org.maiwithu.maicraft.kernel.progress.ProgressTracker;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 睡觉的任务：选床 → （没床就放自带的或现做一张）→ 走到床边 → 躺下。夜间自动休息沿用这份流程，
 * 躺下之后等醒、收床、回站位的收尾由子类接管；公开睡觉（公开能力）躺下即完成，不保证睡到天亮。
 *
 * <p>床的过滤与排序在选床的纯函数里；这里只把结论变成靠近与点击。可睡窗口关了（天亮、雷停）就不往床走了，
 * 按各自的善后语义收口；游戏的拒绝按提示语分流：被占用、床边有怪就换一张床；靠近走不通先退回换一次站位，
 * 再不行换床。睡不上的床记进排除名单，名单由调用方持有——夜休的需求会重插任务，名单要跨任务活着。
 * 躺下被拒的原因（被占用、床边有怪）跟着床一起记下，回灌进找床失败的分类话术：
 * 扫描时没看出来的拒绝不能在收场句里只剩一句"试过睡不上"。
 */
class SleepTask extends PhasedTask<SleepTask.Phase> {

    /** 任务的进度：选床 → 放床 → 拿床 → 走到床边 → 躺下 →（夜休接手：等醒 → 被新指令叫起 → 收床 → 回站位）。 */
    enum Phase { CHOOSE_BED, PLACE_BED, GET_BED, APPROACH, LIE_DOWN, WAIT_WAKE, GET_UP, COLLECT_BED, WALK_BACK }

    /** 可睡窗口的读缝：现在还是不是能睡的时间。生产实现读本地玩家的世界，测试给固定值。 */
    @FunctionalInterface
    interface ReadsSleepWindow {
        boolean open(TickContext context);
    }

    /** 换床次数上限：接连几张都不行说明这片床区整体不行，如实结束，不无限换。玩家常识。 */
    private static final int MAX_BED_TRIES = 3;
    /**
     * 三十秒没有真实进展算卡住，和出行一样：走去床边要算路、绕墙角，算一次路最多就要好几秒；
     * 原先十秒，实机走去三十多格外的床、睡醒走回原位都在半路以"没进展"收场，人留在半路。
     */
    private static final int STUCK_AFTER_TICKS = 600;
    /**
     * 附近的床最多等扫描扫一分钟：床区大、索引第一次建时要扫好几秒，等着时照样算有进展，
     * 不被"三十秒没进展"判卡住；一分钟还没扫完就如实说扫不完，不无限等。
     */
    private static final int MAX_SCAN_WAIT_TICKS = 20 * 60;
    /** 最多做一刻钟：选床扫描加绕路走近，再长就是路线或床本身有问题。 */
    private static final long MAX_TICKS = 20L * 60 * 15;

    final SleepInput input;
    final Permissions permissions;
    private final BedScanner scanner;
    private final PlacesBed placer;
    private final ItemNeeds obtain;
    protected final BringsPlayerClose approaches;
    private final UsesBeds usesBed;
    /**
     * 动作栏的读取接口：原版拒绝入睡时把为什么写在这里。读到的带着还要显示几刻，
     * 认得出是不是点床之后新冒出来的；没在显示时给 null。
     */
    private final Supplier<OverlayMessages.Shown> actionBar;
    /** 身上带着的床：决定"没床"时走放床还是先弄一张。 */
    private final Supplier<Optional<String>> carriedBed;
    /** 可睡窗口的读缝：去床途中每刻都要再看一眼，天亮了就不往床走了。 */
    private final ReadsSleepWindow sleepWindow;

    // 流程的现场状态：选中的床、床的来源、试过不行的床、躺下后的细节。
    BlockPos chosenBed;
    private SleepDetails.BedSource bedSource = SleepDetails.BedSource.WORLD;
    private final Set<BlockPos> excluded;
    /** 试过的床在躺下时被拒的原因：找床失败的分类话术按它把"床边有怪、被占用"各计各的。 */
    private final Map<BlockPos, BedRefusal> refusedWhy = new HashMap<>();
    private int bedTries;
    /** 这张床已经为"太远或被挡"换过一次站位：再被拒就换床。选中或放下新床时清掉。 */
    private boolean repositionedForBed;
    /** 点床之后动作栏新冒出来的拒绝原话：按它分流，比事后再读动作栏准（那时可能已经换成别的话）。 */
    private String refusalAfterClick;
    /** 要放下的那张床是什么床：放之前从身上读，放下后身上可能就没有了。 */
    private String bedToPlace;
    private PlacesBed.BedPlacement selectedPlacement;
    /** 自己放下的床（床头那一格）与它是什么床；没放过为 null。夜休据此交代床留在哪、收回了没有。 */
    private BlockPos placedBed;
    private String placedBedId;
    /**
     * 按原版规则已把重生点设到哪张床：躺下成功时，或被「不是晚上」「床边有怪」拒绝时
     * （原版在过这两道检查之前已经设了）。这是规则推断不是读数：只在真实重生点读不到时
     * 用来交代「按原版规则应已改绑」，不冒充读数。没设过为 null。
     */
    private BlockPos spawnSetAt;
    /** 选床时等方块扫描扫完已经等了几刻。 */
    private int scanWaitTicks;
    private boolean enteredSleep;
    private boolean nightSkippedBySleep;

    SleepTask(SleepInput input, BedScanner scanner, PlacesBed placer,
            ItemNeeds obtain, BringsPlayerClose approaches, UsesBeds usesBed,
            Supplier<OverlayMessages.Shown> actionBar, Supplier<Optional<String>> carriedBed,
            ReadsSleepWindow sleepWindow, Set<BlockPos> sharedExclusions) {
        super("睡觉", Phase.CHOOSE_BED, new ProgressTracker(STUCK_AFTER_TICKS, MAX_TICKS));
        this.input = input;
        // 选床和备床要服从同一份地标与取料许可，不能在任务创建时换成默认值。
        this.permissions = Objects.requireNonNull(input.permissions(), "permissions");
        this.scanner = scanner;
        this.placer = placer;
        this.obtain = obtain;
        this.approaches = approaches;
        this.usesBed = usesBed;
        this.actionBar = Objects.requireNonNull(actionBar, "actionBar");
        this.carriedBed = carriedBed;
        this.sleepWindow = Objects.requireNonNull(sleepWindow, "sleepWindow");
        // 排除名单由调用方持有：夜休的需求会重插任务，"试过的床"要跨任务活着；公开能力给一份自己的。
        this.excluded = Objects.requireNonNull(sharedExclusions, "sharedExclusions");
    }

    @Override
    protected Action enter(Phase phase) {
        return switch (phase) {
            // 走到同时满足服务端床距离、交互距离和视线的站位；被挡住时由靠近模型内部换站位。
            case APPROACH -> approaches.toward(ApproachTarget.ofBed(chosenBed), permissions);
            case LIE_DOWN -> usesBed.use(chosenBed, lyingDownConfirmation());
            // 拿一张床回来：合成（3 块同色羊毛加 3 块木板）也在拿到物品引擎的途径里；弄不到如实失败。
            case GET_BED -> obtain.actionFor(
                    new ItemRequest(WantedItem.ofTag("minecraft:beds"), 1, "睡觉"), permissions, records());
            // 身上放好床了再放：放床动作自己挑格、换手、点支撑面。先记下放的是什么床，放下后身上就没有了。
            case PLACE_BED -> {
                bedToPlace = carriedBed.get().orElse(null);
                // 选床时接得上的放床动作直接用；刚备到床则到此刻才生成动作。
                var selected = selectedPlacement;
                selectedPlacement = null;
                yield selected != null ? selected : placer.placeCarriedBed(permissions.protectedLandmarks()).orElse(null);
            }
            default -> null;
        };
    }

    @Override
    protected Next<Phase> tick(Phase phase, TickContext context) {
        return switch (phase) {
            case CHOOSE_BED -> chooseBed(context);
            case PLACE_BED -> runActionThen(context, this::bedPlaced);
            case GET_BED -> runActionThen(context, () -> {
                // 现做的床要再放下才能睡：来源记成 crafted。
                bedSource = SleepDetails.BedSource.CRAFTED;
                return Next.go(Phase.PLACE_BED, "拿到了床，放下再睡");
            });
            case APPROACH -> {
                // 可睡窗口关了（天亮、雷停）就不往床走了，按各自的善后语义收口。
                if (!sleepWindow.open(context)) {
                    yield onNoLongerSleepTime();
                }
                ActionStatus status = runAction(context);
                yield switch (status) {
                    case ActionStatus.Running running -> {
                        // 走在去床的路上就是进展：回家睡要走一两百格，不能走了半分钟就被当成卡住。
                        // 实机 10-14 夜里从河边回家睡，走到半路"推进了 600 刻都没有新进展"收场。
                        if (running.progressed()) recordProgress("在去床的路上");
                        yield Next.stay();
                    }
                    case ActionStatus.Done done -> Next.go(Phase.LIE_DOWN, "到床边了");
                    case ActionStatus.Failed failed -> onApproachRefused(failed.problem());
                };
            }
            case LIE_DOWN -> lieDown(context);
            case WAIT_WAKE -> tickWaitWake(context);
            case GET_UP -> tickGetUp(context);
            case COLLECT_BED -> tickCollectBed(context);
            case WALK_BACK -> tickWalkBack(context);
        };
    }

    // 选床：会爆炸的维度不试；扫描没扫完不能当成"没有"；选中的床排除试过的，按近到远拿第一张。
    /** 夜休已在这里试过放不下时，只重看已知床。 */
    protected boolean canPlaceCarried() { return true; }

    private Next<Phase> chooseBed(TickContext context) {
        if (context.player() != null && SleepRules.bedsExplodeHere(context.player().gameLevel())) {
            // 下界、末地的床一点就炸，无法事后补救：直接结束并说明，不提问。
            return Next.fail(Problem.of(Problem.Kind.NOT_POSSIBLE_HERE, "这个维度的床会爆炸，睡不了", null));
        }
        // 明确选了床区才把该处停用基地里的床交给选床判断。
        BedScanner.BedScan scan = input.bedArea() == null
                ? scanner.scan(context, excluded, permissions.protectedLandmarks())
                : scanner.inArea(context, excluded, permissions.protectedLandmarks());
        BedChooser.RoundTripChoice pick = pickBed(scan, excluded, context);
        // placeCarriedInstead 时 knownBed 带着的是输给随身床的那条备选：不去走，转放床的分流。
        // 有已知床可走时，就地放床的动作没接上也有退路。
        if (pick.placeCarriedInstead()) {
            selectedPlacement = placer.placeCarriedBed(permissions.protectedLandmarks()).orElse(null);
            if (selectedPlacement == null) pick = BedChooser.RoundTripChoice.forKnownBed(pick.knownBed());
        }
        if (pick.knownBed() != null && !pick.placeCarriedInstead()) {
            chosenBed = pick.knownBed().cell();
            bedTries++;
            repositionedForBed = false;
            bedSource = SleepDetails.BedSource.WORLD;
            recordProgress("选中了一张床");
            accountFilteredBeds(scan);
            // 随身床更快却没换（重生点冲突不折秒数）：把这笔账记进试过的办法，收场里读得到为什么没放床。
            if (pick.note() != null) {
                recordAttempt("就地放随身床", pick.note());
            }
            return Next.go(Phase.APPROACH, "选中了一张床，走过去");
        }
        if (!scan.complete()) {
            // 扫描还没扫完不能当成"没有床"：接着等，等的时候记进展；等太久才如实收场。
            if (++scanWaitTicks > MAX_SCAN_WAIT_TICKS) {
                return Next.fail(Problem.of(Problem.Kind.STUCK,
                        "附近的床扫了一分钟还没扫完，选不出床", "换个床少一点的地方，或用 target 指定一张床"));
            }
            recordProgress("还在扫附近的床");
            return Next.stay();
        }
        scanWaitTicks = 0;
        // 附近没有能用的床：先弄清是"没扫到床"还是"有床都开不出去"，带上分类说明——
        // 只说一句"没有床"，下游会拿去当"这一片根本没床"（实机 10-16 世界里有床，全因床边有怪被筛掉）。
        // 试过的床带着躺下被拒的原因进分类：怪是走到床边才出现的、占用是躺下那一刻才判的，
        // 扫描的候选标记都看不出，只有这里回灌收场话术才说得出"床边有怪几张"。
        String screening = BedChooser.screen(scan.candidates(), excluded, refusedWhy,
                input.bedArea(), bedWalkLimit()).describe();
        // 身上有就放自带的，没有就先去弄一张；弄不到时拿床那条路自己给原因。
        if (selectedPlacement == null && canPlaceCarried() && carriedBed.get().isPresent()) {
            selectedPlacement = placer.placeCarriedBed(permissions.protectedLandmarks()).orElse(null);
        }
        if (selectedPlacement != null) {
            return Next.go(Phase.PLACE_BED, pick.placeCarriedInstead() && pick.note() != null
                    ? pick.note() : "附近没有能用的床，放自带的");
        }
        return noBedNearby(screening);
    }

    /**
     * 从这次扫描里选床：默认世界里选得到床就去睡那张。
     * 夜休改写这一步：已知的床与随身床之间按「睡醒回到站位」的总耗时比较，随身床严格更快才换。
     */
    protected BedChooser.RoundTripChoice pickBed(BedScanner.BedScan scan, Set<BlockPos> excluded, TickContext context) {
        return BedChooser.RoundTripChoice.forKnownBed(
                BedChooser.choose(scan.candidates(), excluded, input.bedArea(), bedWalkLimit()).orElse(null));
    }

    /** 选床最远走多远（格，直线）：公开睡觉不另设限，床区半径与扫描范围自己有边；夜休只走近处的床。 */
    protected double bedWalkLimit() {
        return Double.MAX_VALUE;
    }

    // 选上了床也把被筛掉的账报出来：脚边的床为什么没被选上（床边有怪、被占用、试过点不上），
    // 只记"选中了一张床"的话，读结果的人不知道身边明明有床却被筛掉了，也没法判断该不该挪床打怪。
    private void accountFilteredBeds(BedScanner.BedScan scan) {
        BedChooser.Screening screening = BedChooser.screen(scan.candidates(), excluded, refusedWhy,
                input.bedArea(), bedWalkLimit());
        if (screening.scanned() > screening.usable()) {
            recordAttempt("选床时其它的床", screening.describe());
        }
    }

    /** 附近没有能用的床、身上也没有：公开睡觉先去弄一张；夜休改写成不在夜里去弄床。带选床筛选的分类说明。 */
    protected Next<Phase> noBedNearby(String screening) {
        return Next.go(Phase.GET_BED, "附近没有床、身上也没有，先弄一张");
    }

    // 床放下了：从放床动作读实际床头，按床的来路记账。
    private Next<Phase> bedPlaced() {
        BlockPos head = action() instanceof PlacesBed.BedPlacement placement ? placement.placedHead() : null;
        if (head == null) {
            return Next.fail(Problem.of(Problem.Kind.STUCK, "床放下了但读不到床头在哪一格", null));
        }
        if (bedSource != SleepDetails.BedSource.CRAFTED) {
            bedSource = SleepDetails.BedSource.CARRIED;
        }
        chosenBed = head;
        repositionedForBed = false;
        // 放床这条变化带上坐标：夜休结束后这条会交给主任务，LLM 照着它才知道床放在哪（实机 10-15 只记了一条
        // 没位置的"放了床"，LLM 以为床放在家里，回家找了两次）。
        placedBed = head.immutable();
        placedBedId = bedToPlace != null ? bedToPlace : carriedBed.get().orElse("床");
        recordChange(new Change(Change.Kind.BLOCK_PLACED, placedBedId, 1, "放在 " + head.toShortString()));
        return Next.go(Phase.APPROACH, "床放好了，走过去睡");
    }

    // 躺下：确认条件报告 APPLIED 就是躺下了（或一觉到天亮）；被拒按提示语分流。
    private Next<Phase> lieDown(TickContext context) {
        ActionStatus status = runAction(context);
        if (status instanceof ActionStatus.Running) {
            return Next.stay();
        }
        if (status instanceof ActionStatus.Done) {
            enteredSleep = true;
            // 躺进的是哪张床写进结果：试过的床各自带着拒绝记录躺在 attempts 里，
            // 成功的这一条不写，读结果的人会拿最后一条失败记录当成实际躺下的床
            // （实机结果只见"点床 63, 65, -44 被拒"，人却躺在 93, 64, -68 的床上）。
            recordAttempt("点床 " + chosenBed.toShortString(), "躺下了");
            // 原版躺下时把重生点设到这张床；改没改以真实重生点读数为准，读不到时按这条规则推断交代。
            spawnSetAt = chosenBed;
            // 躺下了：记住这张床，下次夜里离家不远就回这张床睡。
            if (scanner != null && chosenBed != null) scanner.sleptIn(chosenBed);
            return afterFellAsleep(context);
        }
        Problem refusal = ((ActionStatus.Failed) status).problem();
        if (refusal.kind() == Problem.Kind.REFUSED_BY_GAME) {
            return onGameRefusal(refusal);
        }
        if (refusal.kind() == Problem.Kind.TARGET_GONE) {
            // 床在途中被拆了：回选床重挑，不把消失的床再点一遍；"已经不在了"是游戏事实，按原因记账。
            refusedWhy.put(chosenBed, BedRefusal.GONE);
            excluded.add(chosenBed);
            return Next.go(Phase.CHOOSE_BED, "床没了，换一张");
        }
        if (refusal.kind() == Problem.Kind.UNREACHABLE) {
            return repositionOrGiveUp(refusal, "从现在的站位够不着这张床");
        }
        return onFail(refusal);
    }

    // 游戏明确拒绝了这次入睡：按提示语分流，认不出的如实带原文上报。
    // 提示语先用点床后确认时认出的那句；没认出时读动作栏此刻的话，都没有就用拒绝原文。
    private Next<Phase> onGameRefusal(Problem refusal) {
        OverlayMessages.Shown shown = actionBar.get();
        String text = refusalAfterClick != null ? refusalAfterClick
                : shown != null ? shown.text() : refusal.message();
        if (refusalAfterClick != null) {
            recordAttempt("点床 " + chosenBed.toShortString(), "游戏不让睡：" + refusalAfterClick);
        }
        SleepRefusal kind = SleepRefusal.of(text);
        // 原版先查够不够得着、床头有没有被挡，过了就先改重生点，再查是不是晚上、周围有没有怪：
        // 被这两样拒绝时重生点已经按原版规则设到这张床；真实读数读得到时以读数为准。
        if (kind == SleepRefusal.NOT_SLEEP_TIME || kind == SleepRefusal.MONSTERS_NEARBY) {
            spawnSetAt = chosenBed;
        }
        return switch (kind) {
            case OCCUPIED, MONSTERS_NEARBY -> {
                // 床被占用、床边有怪：这张床排除掉，换下一张；接连不行到上限就如实结束。
                // 被拒原因跟着床记下，回灌进找床失败的分类话术（"床边有怪 N 张"），不混进"试过睡不上"。
                refusedWhy.put(chosenBed, kind == SleepRefusal.OCCUPIED
                        ? BedRefusal.OCCUPIED : BedRefusal.MONSTERS_NEARBY);
                excluded.add(chosenBed);
                yield giveUpAfterTries(Next.go(Phase.CHOOSE_BED, "这张床睡不上，换一张"), text);
            }
            case NOT_SLEEP_TIME -> onNoLongerSleepTime();
            case TOO_FAR_OR_BLOCKED -> repositionOrGiveUp(refusal, "床太远或被挡住");
            case OTHER -> onFail(refusal);
        };
    }

    // 太远或被挡：先退回靠近换一次站位；这张床换过站位还不行就换床，换床次数到顶如实结束。
    // 每张床只换一次站位：靠近从原地核对，站位没问题时换了也还在原地，再点一样被拒，不在同一张床上来回点。
    private Next<Phase> repositionOrGiveUp(Problem refusal, String why) {
        if (!repositionedForBed) {
            repositionedForBed = true;
            return Next.go(Phase.APPROACH, why + "，换一次站位再点");
        }
        // 点不上的原因跟着床记下（被挡、太远、去床边的路走不通都算点不上），
        // 找床失败的分类话术按它说"几张点不上"，不混进"试过但说不上为什么"。
        refusedWhy.put(chosenBed, BedRefusal.BLOCKED);
        excluded.add(chosenBed);
        return giveUpAfterTries(Next.go(Phase.CHOOSE_BED, why + "，换一张床"), refusal.message());
    }

    // 次数到顶：把给定的走向换成一次带事实的结束，不无限换下去。
    private Next<Phase> giveUpAfterTries(Next<Phase> otherwise, String lastFact) {
        if (bedTries >= MAX_BED_TRIES) {
            String fact = "床区里的床接连睡不上，最近一次：" + lastFact;
            recordAttempt("换一张床", fact);
            return onFail(Problem.of(Problem.Kind.NOT_FOUND, fact, null));
        }
        return otherwise;
    }

    /**
     * 确认条件：角色正在睡就是躺下了；确认期间日期前进说明一觉睡到了天亮，同样算成功；
     * 点床之后动作栏新冒出一句认得出的拒绝（太远、有怪、被占、不是晚上、被挡），就是这一下没生效。
     */
    private InteractionConfirmation lyingDownConfirmation() {
        // 进躺下这一段时（瞄准、点床之前）先读一眼动作栏当基准：点之前就挂着的旧话不算这一下的回应。
        OverlayMessages.Shown beforeClick = actionBar.get();
        refusalAfterClick = null;
        // 点床那一刻还没睡：把那天的日期记下来，之后哪一刻日期变了，就是睡过了一夜。
        return new InteractionConfirmation() {
            private Long dayAtClick;
            private OverlayMessages.Shown lastSeen = beforeClick;

            @Override
            public Outcome observe(PlayerContext context) {
                if (context.player().isSleeping()) {
                    return Outcome.APPLIED;
                }
                // 原版不让睡时人不会躺下，只在动作栏说一句为什么：认出这句就判没生效，走换站位、换床的分流，
                // 不干等到超时变成"没能确认结果"。
                OverlayMessages.Shown now = actionBar.get();
                Optional<String> refused = SleepRefusal.newRefusal(lastSeen, now);
                if (refused.isPresent()) {
                    refusalAfterClick = refused.get();
                    return Outcome.NOT_APPLIED;
                }
                lastSeen = now;
                long day = WorldTime.dayIndexOf(context.gameLevel().getDayTime());
                if (dayAtClick == null) {
                    dayAtClick = day;
                } else if (day != dayAtClick) {
                    nightSkippedBySleep = true;
                    return Outcome.APPLIED;
                }
                return Outcome.PENDING;
            }
        };
    }

    /** 躺下成功后的走向：公开能力躺下即完成；夜休在这里接手等醒。 */
    protected Next<Phase> afterFellAsleep(TickContext context) {
        return Next.done(TaskResult.builder(TaskResult.Status.DONE,
                nightSkippedBySleep ? "躺下后一觉睡到了天亮" : "躺下了").build());
    }

    /** 不再在可睡窗口里（天亮了、雷停了）：以时间不对结束，入睡留给下一次。 */
    protected Next<Phase> onNoLongerSleepTime() {
        return Next.done(TaskResult.builder(TaskResult.Status.PARTIAL, "现在睡不了：已经不在可睡的时间")
                .problem(Problem.of(Problem.Kind.WRONG_TIME, "现在已经不是能睡的时间了", null))
                .remaining("入睡").build());
    }

    // 靠近失败与躺下被拒同一条分级路：够不着先换站位，换不动了换床，都有上限。
    private Next<Phase> onApproachRefused(Problem problem) {
        if (problem.kind() == Problem.Kind.UNREACHABLE) {
            return repositionOrGiveUp(problem, "去这张床的路上走不通");
        }
        return onFail(problem);
    }

    /** 流程走不下去时的收口：公开能力如实失败；夜休先回站位再交代。 */
    protected Next<Phase> onFail(Problem problem) {
        return Next.fail(problem);
    }

    // 以下四个阶段只有夜休走进来；公开能力躺下即完成，不会到达。
    protected Next<Phase> tickWaitWake(TickContext context) {
        return Next.done(TaskResult.done("躺下了"));
    }

    protected Next<Phase> tickGetUp(TickContext context) {
        return Next.done(TaskResult.done("躺下了"));
    }

    protected Next<Phase> tickCollectBed(TickContext context) {
        return Next.done(TaskResult.done("躺下了"));
    }

    protected Next<Phase> tickWalkBack(TickContext context) {
        return Next.done(TaskResult.done("躺下了"));
    }

    @Override
    protected ResultDetails details() {
        return new SleepDetails(enteredSleep, bedSource, null, nightSkippedBySleep, false);
    }

    /** 给子类读的"床试了几张"；回站位收尾的判断用。 */
    protected final int bedTries() {
        return bedTries;
    }

    /** 给子类读的床的来源：夜休判断醒后要不要收床。 */
    protected final SleepDetails.BedSource bedSource() {
        return bedSource;
    }

    /** 给子类读的"这次躺下过"：确认躺下了就为真，醒了也不变。 */
    protected final boolean enteredSleep() {
        return enteredSleep;
    }

    /** 给子类用的找床读取接口：夜休收回自己放的床时要把它从记忆里忘掉。 */
    protected final BedScanner scanner() {
        return scanner;
    }

    /** 给子类读的此刻还在不在可睡窗口里（夜里或雷暴）。 */
    protected final boolean sleepWindowOpen(TickContext context) {
        return sleepWindow.open(context);
    }

    /** 给子类读的自己放下的床（床头那一格）；没放过为 null。 */
    protected final BlockPos placedBed() {
        return placedBed;
    }

    /** 给子类读的自己放下的是什么床；没放过为 null。 */
    protected final String placedBedId() {
        return placedBedId;
    }

    /** 给子类读的身上此刻带着的床：夜休比较随身床路径、交代床的去向时读。 */
    protected final Optional<String> carriedBedNow() {
        return carriedBed.get();
    }

    /** 给子类读的按原版规则已设重生点的床；没设过为 null。夜休在重生点读不到时用它交代改绑推断。 */
    protected final BlockPos spawnSetAt() {
        return spawnSetAt;
    }

    /** 给子类读的"一觉睡到了天亮"：确认期间日期前进时为真。 */
    protected final boolean nightSkippedBySleep() {
        return nightSkippedBySleep;
    }
}
