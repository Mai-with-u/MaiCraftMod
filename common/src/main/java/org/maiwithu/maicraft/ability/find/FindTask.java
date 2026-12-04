// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.find;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.maiwithu.maicraft.behavior.explore.endereye.EnderEyeSearch;
import org.maiwithu.maicraft.behavior.explore.endereye.FollowsEnderEyes;
import org.maiwithu.maicraft.behavior.navigation.TerrainPermit;
import org.maiwithu.maicraft.behavior.perception.DirectionWords;
import org.maiwithu.maicraft.behavior.perception.RemembersSightings;
import org.maiwithu.maicraft.behavior.perception.Scene;
import org.maiwithu.maicraft.behavior.perception.SceneSelf;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.progress.ProgressTracker;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.ResultDetails;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.Next;
import org.maiwithu.maicraft.kernel.task.PhasedTask;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 寻找任务：每刻问一轮扫描，收命中、发观察编号，找满即收工。
 *
 * <p>命中复核与视线闸在读取接口裁决过才到这里；任务这边守住计数纪律——
 * 同一次运行里每样只数一次，读取接口重复给出的不再收；扫完了还不足就按结算如实交账。
 * 视线验证过的方块命中顺路写进世界记忆（来源=亲眼看到），后续采集与出行不再被重复质疑。
 *
 * <p>扫描附近时角色站着等读取接口分刻推进，这一段像玩家一样原地环顾（转头只给观众看，扫到什么和镜头朝哪无关，
 * 环顾不算进展、也不拖时间：扫完了、找满了当场收场）；闲时看关着时站着不动。
 *
 * <p>找要塞时附近扫完也没有线索：要塞在地下，像真人一样扔末影之眼指路（玩家行为层的一趟扔眼），
 * 找到的位置照样领一个结构线索的编号；身上没眼按缺东西说。
 */
final class FindTask extends PhasedTask<FindTask.Phase> {

    /** 寻找的阶段：扫描附近（不动身体）；找要塞没有线索时扔末影之眼指路。 */
    enum Phase { SCAN, EYES }

    // 十秒没有新命中就该问问是不是扫完了；两分钟还扫不完按卡住收场，不无限等。
    private static final long STUCK_AFTER_TICKS = 200;
    private static final long MAX_TICKS = 20L * 120;
    /** 扔眼找要塞要一路走过去，远的在一两千格外：整件事放宽到半小时，有真实进展就不算卡住。 */
    private static final long EYES_MAX_TICKS = 20L * 60 * 30;

    private final FindInput input;
    private final Scene scene;
    private final FindsAround finder;
    private final RemembersSightings memory;
    private final FollowsEnderEyes eyes;
    /** 扫描时的环顾：每次进扫描阶段取一个；闲时看关着时给 null，站着扫。 */
    private final Supplier<Action> lookWhileScanning;
    /** 扔眼找要塞的那一趟；没走到这一步为 null。 */
    private EnderEyeSearch eyeSearch;

    /** 已经数过的命中，按观察编号收着，结算时由近到远给出。 */
    private final Map<String, FindDetails.Found> accepted = new LinkedHashMap<>();
    /** 去重的凭据：实体按游戏实体编号，方块与线索按位置。 */
    private final Set<String> counted = new HashSet<>();
    /** 最近一轮附近索引的视野账安静了没有：没安静时空的结论只是"还没看清"。 */
    private boolean scanQuiet = true;

    FindTask(FindInput input, Scene scene, FindsAround finder, RemembersSightings memory, FollowsEnderEyes eyes) {
        this(input, scene, finder, memory, eyes, () -> null);
    }

    FindTask(FindInput input, Scene scene, FindsAround finder, RemembersSightings memory, FollowsEnderEyes eyes,
            Supplier<Action> lookWhileScanning) {
        super("寻找", Phase.SCAN, new ProgressTracker(STUCK_AFTER_TICKS,
                input.followsEyes() ? EYES_MAX_TICKS : MAX_TICKS));
        this.input = input;
        this.scene = scene;
        this.finder = finder;
        this.memory = memory;
        this.eyes = eyes;
        this.lookWhileScanning = lookWhileScanning;
    }

    @Override
    protected Action enter(Phase phase) {
        // 扔眼那一趟按这次任务的许可走；扫描读取接口自己分刻推进，等的这一段原地环顾，闲时看关着时站着扫。
        if (phase == Phase.EYES) {
            eyeSearch = new EnderEyeSearch(eyes, memory, TerrainPermit.of(input.permissions()), records());
            return eyeSearch;
        }
        return lookWhileScanning.get();
    }

    @Override
    protected Next<Phase> tick(Phase phase, TickContext context) {
        if (phase == Phase.EYES) {
            return runActionThen(context, () -> foundByEyes(context));
        }
        // 环顾只是转头：先推它一刻，扫描照常往下走，扫完找满当场收场，环顾跟着阶段一起收尾。
        if (action() != null) runAction(context);
        FindsAround.Round round = finder.scan(input);
        if (round.worldChanged()) {
            // 扫描中换了世界：这一轮的命中作废，如实结束，不冒充任何找没找到的结论。
            return Next.done(TaskResult.cancelled("寻找：中途换到另一个世界，这次寻找作废"));
        }
        SceneSelf self = scene.self();
        if (self == null) {
            // 还没看清自己的位置，整理不出方位：等自身观察到了再收命中。
            return Next.stay();
        }
        accept(self, round.hits(), context.gameTick());
        List<FindDetails.Found> found = found();
        if (found.size() >= input.count()) {
            return Next.done(FindSettlement.done(input, found, countByType(found)));
        }
        // 这一轮排除了看不见的候选（水下、洞里、墙后）：扫描在往外走，算真实进展；排除有上限，不会一直走下去。
        if (round.ruledOut() > 0) recordProgress("复核排除了 " + round.ruledOut() + " 处看不见的，接着往外看");
        scanQuiet = round.scanQuiet();
        if (!scanQuiet) {
            // 视野的账还在往索引里补新方块（刚换世界、刚登记新目标、刚走到的冷索引）：
            // 这时"扫完且没有"其实是"还没看清"。把等待算成真实进展，掐停滞闸的刻数从安静那一刻起算。
            recordProgress("这一片还在看清：视野扫描还在补进新方块");
            return Next.stay();
        }
        if (round.complete()) {
            if (input.followsEyes() && found.isEmpty()) {
                // 附近查完没有要塞的线索：要塞在地下看不见，扔末影之眼指路；身上一只都没有就按缺东西说。
                return eyes.eyesCarried() > 0 ? Next.go(Phase.EYES, "附近没有要塞的线索，扔末影之眼指路")
                        : Next.fail(EnderEyeSearch.carriesNoEyes());
            }
            return Next.done(FindSettlement.insufficient(input, found, countByType(found), round.hiddenLead()));
        }
        return Next.stay();
    }

    // 扔眼那一趟找到了：要塞的大概位置领一个结构线索的编号，结论用那一趟的一句话。
    private Next<Phase> foundByEyes(TickContext context) {
        SceneSelf self = scene.self();
        if (self == null) {
            return Next.stay();
        }
        accept(self, List.of(FindsAround.Hit.place(FindInput.FindKind.STRUCTURE, EnderEyeSearch.STRONGHOLD,
                eyeSearch.conclusion().orElseThrow())), context.gameTick());
        List<FindDetails.Found> found = found();
        return Next.done(FindSettlement.byEyes(input, found, countByType(found), eyeSearch.summary()));
    }

    /** 收下这一轮没数过的命中：由近到远收，发观察编号，方块命中顺路写进世界记忆。 */
    private void accept(SceneSelf self, List<FindsAround.Hit> hits, long nowTick) {
        List<FindsAround.Hit> fresh = new ArrayList<>();
        for (FindsAround.Hit hit : hits) {
            if (!counted.contains(countKey(hit))) {
                fresh.add(hit);
            }
        }
        // 由近到远收：找满即停，不把更远的也数进来。
        fresh.sort((first, second) -> Double.compare(distance(self, first), distance(self, second)));
        for (FindsAround.Hit hit : fresh) {
            if (accepted.size() >= input.count()) {
                return;
            }
            counted.add(countKey(hit));
            String id = issueId(hit, self, nowTick);
            FindDetails.Found found = toFound(id, hit, self);
            accepted.put(id, found);
            recordProgress("找到 " + hit.typeId() + "（" + found.direction() + "，" + found.distance() + "格）");
            // 视线验证过的方块命中写进世界记忆：这里是"亲眼看到这里有"，不猜里面有什么。
            if (hit.kind() == FindInput.FindKind.BLOCK) {
                memory.siteSeen(hit.position(), List.of(hit.typeId()), Instant.now());
            }
        }
    }

    /** 发观察编号：方块 b#、实体 e#（同一只沿用旧编号）、结构线索 f#。 */
    private String issueId(FindsAround.Hit hit, SceneSelf self, long nowTick) {
        String direction = directionOf(hit.position(), self);
        return switch (hit.kind()) {
            case BLOCK -> scene.recordFoundBlock(hit.position(), hit.typeId(), direction, nowTick);
            case ENTITY -> scene.seen().entity(hit.gameEntityId(), hit.position(), direction, nowTick);
            case STRUCTURE -> scene.seen().feature(hit.position(), direction, nowTick);
        };
    }

    private FindDetails.Found toFound(String id, FindsAround.Hit hit, SceneSelf self) {
        int dx = hit.position().x() - (int) Math.floor(self.x());
        int dy = hit.position().y() - (int) Math.floor(self.y());
        int dz = hit.position().z() - (int) Math.floor(self.z());
        return new FindDetails.Found(id, hit.typeId(), hit.position(),
                (int) Math.round(Math.sqrt((double) dx * dx + (double) dy * dy + (double) dz * dz)),
                dy,
                DirectionWords.relative(dx, dz, self.facingYaw()),
                DirectionWords.compassOf(dx, dz),
                hit.creatureProtected(), hit.protectionReason(), hit.traits());
    }

    private String directionOf(WorldPosition position, SceneSelf self) {
        return DirectionWords.relative(position.x() - (int) Math.floor(self.x()),
                position.z() - (int) Math.floor(self.z()), self.facingYaw());
    }

    // 由近到远收时用的水平距离：找 nearest 用三维没有意义，高度差单列在结果里。
    private double distance(SceneSelf self, FindsAround.Hit hit) {
        double dx = hit.position().x() - self.x();
        double dz = hit.position().z() - self.z();
        return dx * dx + dz * dz;
    }

    private String countKey(FindsAround.Hit hit) {
        return hit.gameEntityId() >= 0
                ? "e" + hit.gameEntityId()
                : "p" + hit.position().x() + "," + hit.position().y() + "," + hit.position().z();
    }

    private List<FindDetails.Found> found() {
        List<FindDetails.Found> entries = new ArrayList<>(accepted.values());
        entries.sort((first, second) -> Integer.compare(first.distance(), second.distance()));
        return entries;
    }

    private Map<String, Integer> countByType(List<FindDetails.Found> found) {
        Map<String, Integer> counts = new HashMap<>();
        for (FindDetails.Found entry : found) {
            counts.merge(entry.type(), 1, Integer::sum);
        }
        return counts;
    }

    /** 等满时限时现场还没看完：如实说没看完、为什么，不写成原地打转。 */
    @Override
    protected Problem noProgressProblem(ProgressTracker.Status status) {
        if (!scanQuiet) {
            return Problem.of(Problem.Kind.STUCK,
                    "半径 " + input.radius() + " 格的现场还没看完：视野扫描一直在补进新方块，已等 "
                            + activeTicks() + " 刻");
        }
        return super.noProgressProblem(status);
    }

    @Override
    protected ResultDetails details() {
        List<FindDetails.Found> found = found();
        return new FindDetails(found, input.radius(), true, countByType(found));
    }

    @Override
    protected String describePhase(Phase value) {
        return value == Phase.EYES ? "扔末影之眼找要塞" : input.describe();
    }
}
