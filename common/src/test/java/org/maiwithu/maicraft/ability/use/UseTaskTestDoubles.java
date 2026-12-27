// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.use;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.function.IntPredicate;
import java.util.function.Predicate;
import java.nio.file.Path;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemNeeds;
import org.maiwithu.maicraft.behavior.approach.BringsPlayerClose;
import org.maiwithu.maicraft.behavior.menu.MenuContent;
import org.maiwithu.maicraft.behavior.inventory.InventorySpace;
import org.maiwithu.maicraft.behavior.approach.ProtectedCells;
import org.maiwithu.maicraft.behavior.approach.ApproachTarget;
import org.maiwithu.maicraft.behavior.interaction.ClientGameRefusals;
import org.maiwithu.maicraft.behavior.interaction.HoldsSneak;
import org.maiwithu.maicraft.behavior.interaction.InteractionResult;
import org.maiwithu.maicraft.behavior.interaction.InteractionOutcome;
import org.maiwithu.maicraft.behavior.interaction.ItemUseAim;
import org.maiwithu.maicraft.behavior.interaction.SignEditor;
import org.maiwithu.maicraft.behavior.inventory.drops.PicksUpDrops;
import org.maiwithu.maicraft.behavior.perception.FacilityKinds;
import org.maiwithu.maicraft.behavior.worldmemory.WorldMemory;
import org.maiwithu.maicraft.game.ReceivedChat;
import org.maiwithu.maicraft.game.interaction.OverlayMessages;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.game.world.ReadsBlockTags;
import org.maiwithu.maicraft.kernel.event.ChatEventLog;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.goal.Target;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.TickContext;
import org.maiwithu.maicraft.kernel.task.TickResult;

/** 用东西任务测试（UseTaskTest）的离线替身与搭台：世界、交互、靠近、备手、去拿、观察编号、提示语、捡东西、出行、看界面、告示牌都从这里拿，替身行为只在这一处定义。 */
final class UseTaskTestDoubles {

    /** 场景与替身共用的测试坐标：多数场景把目标摆在拉杆这一格。 */
    static final BlockPos LEVER = new BlockPos(1, 64, 1);
    static final String OVERWORLD = "minecraft:overworld";

    /** 一套离线替身：世界、交互、靠近、备手、去拿、观察编号、搜索、提示语、告示牌、捡东西、出行、看界面。 */
    static final class Rig {
        final FakeWorld world = new FakeWorld();
        final FakeInteractions interactions = new FakeInteractions();
        final FakeClose close = new FakeClose();
        final FakeHand hand = new FakeHand();
        /** 背包空间：替身背包总是有一格空着，腾一格立刻做完。 */
        InventorySpace space;
        final FakeNeeds needs = new FakeNeeds();
        final Map<String, ResolvesSeen.Resolved> seen = new HashMap<>();
        final FakeRefusal refusal = new FakeRefusal();
        final FakeDrops drops = new FakeDrops();
        final FakeTravel travel = new FakeTravel();
        final FakeMenus menus = new FakeMenus();
        final FakeOthers others = new FakeOthers();
        /** 打掉压在目标上面的草木：默认放行，一刻打掉。 */
        final FakeClears clears = new FakeClears();
        /** 世界记忆：默认没接；补账的测试自己摆一份。 */
        WorldMemory memory;
        /** 设施分类：默认空标签的一套（床按种类认，原版工作台按 ID 表认）。 */
        FacilityKinds facilities = new FacilityKinds(new ReadsBlockTags() {
            @Override public Set<String> tagsOf(String blockType) {
                return Set.of();
            }
            @Override public Set<String> blocksIn(String tag) {
                return Set.of();
            }
            @Override public Set<String> allBlockTypes() {
                return Set.of();
            }
        });
        /** 附近搜索按由近到远给出的方块格子。 */
        final List<BlockPos> nearestBlocks = new ArrayList<>();
        /** 按住潜行：默认记下包过哪些动作、原样推进；测"没接上"时置空。 */
        final List<Action> sneaked = new ArrayList<>();
        HoldsSneak sneak = inner -> {
            sneaked.add(inner);
            return inner;
        };
        private long tick;

        UseInput input(Target target, String item, String block, String entity, long count) {
            return new UseInput(target, item, block, entity, count, 32, List.of(), Permissions.DEFAULT);
        }

        UseTask task(UseInput input) {
            SearchesNearby search = new SearchesNearby() {
                @Override public BlockResult nearestBlock(String blockOrTag, BlockPos center, int radius,
                        Predicate<BlockPos> skip) {
                    return new BlockResult(nearestBlocks.stream().filter(cell -> !skip.test(cell)).findFirst(), true);
                }

                @Override public EntityResult nearestEntity(String entityTypeId, BlockPos center, int radius,
                        IntPredicate skip) {
                    return new EntityResult(OptionalInt.empty(), true);
                }
            };
            UseServices services = new UseServices(world, interactions, close, hand, needs,
                    id -> Optional.ofNullable(seen.get(id)), search, refusal, FakeSignEditor::open,
                    drops, travel, menus, memory, others, space, facilities, sneak, clears);
            UseTask task = new UseTask(input, services);
            task.start(tick());
            return task;
        }

        TaskResult run(UseInput input) {
            return finish(task(input));
        }

        TaskResult finish(UseTask task) {
            for (int i = 0; i < 400; i++) {
                if (task.tick(tick()) instanceof TickResult.Finished finished) {
                    return finished.result();
                }
            }
            throw new AssertionError("任务四百刻都没结束：" + task.describe());
        }

        TickContext tick() {
            long now = ++tick;
            return new TickContext() {
                @Override public long gameTick() { return now; }
                @Override public PlayerContext player() { return null; }
            };
        }
    }

    /** 跑几刻后按给定结论收场的动作；记下有没有被暂停、被收尾。 */
        static final class Scripted implements Action {
        private final int ticks;
        private final ActionStatus end;
        private final Runnable onEnd;
        private int ran;
        boolean paused;
        boolean closed;

        Scripted(int ticks, ActionStatus end, Runnable onEnd) {
            this.ticks = ticks;
            this.end = end;
            this.onEnd = onEnd;
        }

        @Override public ActionStatus tick(TickContext context) {
            if (ticks >= 0 && ++ran >= ticks) {
                onEnd.run();
                return end;
            }
            return ActionStatus.progressed();
        }

        @Override public void pause() { paused = true; }
        @Override public void close() { closed = true; }
        @Override public String describe() { return "替身动作"; }
    }

        static final class FakeWorld implements UseApi.ReadsWorld {
        String dimension = OVERWORLD;
        final Map<BlockPos, String> blocks = new HashMap<>();
        final Set<BlockPos> replaceables = new HashSet<>();
        final Set<BlockPos> unloaded = new HashSet<>();
        final Map<BlockPos, Fluid> fluids = new HashMap<>();
        long stored = -1;
        @Override public long storedFluid(BlockPos cell, String bucket) { return stored; }
        final Map<BlockPos, BlockPos> sources = new HashMap<>();
        final Map<BlockPos, Sign> signs = new HashMap<>();
        /** 还能写的告示牌正面的水平朝向角（原版旋转角，南为 0）；没记的面朝南算。 */
        final Map<BlockPos, Double> signFronts = new HashMap<>();
        final Map<Integer, SeenEntity> entities = new HashMap<>();
        Integer ridingId;
        Held held;
        /** 门、活板门、栅栏门此刻开着没有：没记的不是门。 */
        final Map<BlockPos, Boolean> doors = new HashMap<>();
        /** 方块右键优先瞄准的面（如机械动力合成器正面 HORIZONTAL_FACING）。 */
        final Map<BlockPos, Direction> preferredFaces = new HashMap<>();

        @Override public String dimension() { return dimension; }
        BlockPos feet = BlockPos.ZERO;
        Vec3 position;
        @Override public BlockPos feet() { return feet; }
        @Override public Vec3 position() {
            return position != null ? position : Vec3.atBottomCenterOf(feet);
        }
        @Override public boolean loaded(BlockPos cell) { return !unloaded.contains(cell); }
        @Override public Optional<String> blockId(BlockPos cell) {
            return loaded(cell) ? Optional.of(blocks.getOrDefault(cell, "minecraft:air")) : Optional.empty();
        }
        @Override public boolean replaceable(BlockPos cell) {
            return air(cell) || replaceables.contains(cell);
        }
        @Override public boolean blockIs(BlockPos cell, String blockOrTag) {
            return blockId(cell).map(blockOrTag::equals).orElse(false);
        }
        @Override public Optional<BlockPos> ground(int x, int z) { return Optional.empty(); }
        final Set<BlockPos> blockEntities = new HashSet<>();
        final Map<String, Integer> backpackCounts = new HashMap<>();
        @Override public boolean hasBlockEntity(BlockPos cell) { return blockEntities.contains(cell); }
        @Override public Map<String, Integer> backpackCounts() { return Map.copyOf(backpackCounts); }
        @Override public Optional<Boolean> doorOpen(BlockPos cell) { return Optional.ofNullable(doors.get(cell)); }
        @Override public Optional<Direction> preferredInteractFace(BlockPos cell) {
            return Optional.ofNullable(preferredFaces.get(cell));
        }
        @Override public Fluid fluid(BlockPos cell) { return fluids.getOrDefault(cell, Fluid.NONE); }
        @Override public Optional<BlockPos> nearestSource(BlockPos near, int radius) {
            return Optional.ofNullable(sources.get(near));
        }
        @Override public Sign sign(BlockPos cell) { return signs.getOrDefault(cell, Sign.NOT_A_SIGN); }
        @Override public Optional<SeenEntity> entity(int entityId) { return Optional.ofNullable(entities.get(entityId)); }
        @Override public boolean riding(int entityId) { return ridingId != null && ridingId == entityId; }
        @Override public Optional<Held> heldItem() { return Optional.ofNullable(held); }
        // 与生产一致：写字的目标得是还能写的告示牌才带"只站正面那一侧"，不是告示牌给空，任务按目标没了收场；
        // 不写字的普通用法不带这个约束。
        @Override public Optional<ApproachTarget> approachTarget(ResolvedTarget target, boolean writesSign) {
            if (target.isEntity()) {
                return Optional.of(ApproachTarget.ofEntity(new AABB(target.cell())));
            }
            Double front = signs.getOrDefault(target.cell(), Sign.NOT_A_SIGN) == Sign.WRITABLE
                    ? signFronts.getOrDefault(target.cell(), 0.0) : null;
            if (writesSign && front == null) return Optional.empty();
            if (front != null) return Optional.of(ApproachTarget.onFrontSideOf(target.cell(), front));
            return Optional.of(target.face() != null
                    ? ApproachTarget.ofBlockFace(target.cell(), target.face())
                    : ApproachTarget.ofBlock(target.cell()));
        }
    }

    /** 按脚本一次次给出交互：生效、没生效、没能确认、瞄不准、一直等。 */
        static final class FakeInteractions implements UseApi.BuildsInteraction {
        private final Deque<UseApi.Built> script = new ArrayDeque<>();
        int builds;
        ResolvedTarget lastTarget;

        void applied(String scene) {
            outcome(InteractionResult.applied(scene), () -> { });
        }

        /** 一次放东西的生效：出手前手上拿着它，动作收场时世界出现放下的方块。 */
        void placed(String itemId, String scene, Runnable onWorldChanged) {
            script(InteractionResult.applied(scene), onWorldChanged, new UseApi.ReadsWorld.Held(itemId, 1));
        }

        /** 一次持流体桶点到目标、效果格在旁格的生效：手势为 POUR，主手按 onEnd 的现场结算。 */
        void scriptPourAt(String bucketItemId, BlockPos effectCell, Runnable onEnd) {
            InteractionResult result = InteractionResult.applied("用了一下流体桶");
            UseApi.ReadsWorld.Held held = new UseApi.ReadsWorld.Held(bucketItemId, 1);
            InteractionResult[] settled = {null};
            Scripted action = new Scripted(2, ActionStatus.done(), () -> {
                settled[0] = result;
                onEnd.run();
            });
            script.add(new UseApi.Built.Ready(action, () -> settled[0], ItemUseAim.Gesture.POUR, held, 0, effectCell));
        }

        /** 一次空桶对流体源格舀水的生效（effectCell 为目标格本身，手势为 SCOOP），主手换成满桶。 */
        void scriptScoop(String fullBucketItemId, Runnable onEnd) {
            InteractionResult result = InteractionResult.applied("舀起了流体");
            UseApi.ReadsWorld.Held held = new UseApi.ReadsWorld.Held("minecraft:bucket", 1);
            InteractionResult[] settled = {null};
            Scripted action = new Scripted(2, ActionStatus.done(), () -> {
                settled[0] = result;
                onEnd.run();
            });
            script.add(new UseApi.Built.Ready(action, () -> settled[0], ItemUseAim.Gesture.SCOOP, held, 0, LEVER));
        }

        /** 一次持流体桶直接右键目标方块本体倒流体的生效（effectCell 为目标格本身，手势为 POUR）。 */
        void scriptDirectPour(String bucketItemId, String scene, Runnable onEnd) {
            InteractionResult result = InteractionResult.applied(scene);
            UseApi.ReadsWorld.Held held = new UseApi.ReadsWorld.Held(bucketItemId, 1);
            InteractionResult[] settled = {null};
            Scripted action = new Scripted(2, ActionStatus.done(), () -> {
                settled[0] = result;
                onEnd.run();
            });
            script.add(new UseApi.Built.Ready(action, () -> settled[0], ItemUseAim.Gesture.POUR, held, 0, LEVER));
        }

        // 动作结束时给出结论；没生效、没能确认的按交互动作的惯例报失败，结论照样读得到。
        void outcome(InteractionResult result, Runnable onEnd) {
            script(result, onEnd, null);
        }

        private void script(InteractionResult result, Runnable onEnd, UseApi.ReadsWorld.Held heldBefore) {
            ActionStatus end = result.outcome() == InteractionOutcome.APPLIED
                    ? ActionStatus.done() : ActionStatus.failed(Problem.of(Problem.Kind.STUCK, result.scene(), null));
            InteractionResult[] settled = {null};
            Scripted action = new Scripted(2, end, () -> {
                settled[0] = result;
                onEnd.run();
            });
            script.add(new UseApi.Built.Ready(action, () -> settled[0], ItemUseAim.Gesture.EMPTY_HAND,
                    heldBefore, 0, null));
        }

        /** 一次锄地被压在上面的草木挡着：要先打掉那一格。 */
        void clearAbove(BlockPos cell, String blockId) {
            script.add(new UseApi.Built.ClearAbove(cell, blockId));
        }

        void aimFails(Problem problem) {
            script.add(new UseApi.Built.Ready(new Scripted(1, ActionStatus.failed(problem), () -> { }),
                    () -> null, ItemUseAim.Gesture.EMPTY_HAND, null, 0, null));
        }

        Scripted forever() {
            Scripted action = new Scripted(-1, ActionStatus.done(), () -> { });
            script.add(new UseApi.Built.Ready(action, () -> null, ItemUseAim.Gesture.EMPTY_HAND, null, 0, null));
            return action;
        }

        @Override public UseApi.Built build(ResolvedTarget target, boolean writesSign) {
            builds++;
            lastTarget = target;
            return script.isEmpty() ? new UseApi.Built.CannotAim(Problem.of(Problem.Kind.STUCK, "脚本用完了", null))
                    : script.poll();
        }
    }

    /** 打掉压着的草木的替身：记下打过哪几格；给了拒绝就不放行。 */
        static final class FakeClears implements UseApi.ClearsAbove {
        final List<BlockPos> cleared = new ArrayList<>();
        Problem refusal;

        @Override public Optional<Problem> allowed(Permissions permissions, BlockPos cell, String blockId) {
            return Optional.ofNullable(refusal);
        }

        @Override public Action clear(BlockPos cell, String blockId) {
            return new Scripted(1, ActionStatus.done(), () -> cleared.add(cell));
        }
    }

        static final class FakeClose implements BringsPlayerClose {
        int calls;
        ApproachTarget lastTarget;

        ProtectedCells lastAvoid;

        @Override public Action toward(ApproachTarget target, Permissions permissions) {
            calls++;
            lastTarget = target;
            return new Scripted(1, ActionStatus.done(), () -> { });
        }

        @Override public Action toward(ApproachTarget target, Permissions permissions, ProtectedCells avoid) {
            lastAvoid = avoid;
            return toward(target, permissions);
        }
    }

    /** 备手：按排好的打算依次回答，排完了就是已经拿好。 */
        static final class FakeHand implements UseApi.PreparesHand {
        final Deque<UseApi.HandPlan> plans = new ArrayDeque<>();

        @Override public UseApi.HandPlan hold(String item) {
            return plans.isEmpty() ? new UseApi.HandPlan.Ready() : plans.poll();
        }
    }

        static final class FakeNeeds implements ItemNeeds {
        final List<ItemRequest> requests = new ArrayList<>();

        @Override public Action actionFor(ItemRequest request, Permissions permissions) {
            requests.add(request);
            return new Scripted(2, ActionStatus.done(), () -> { });
        }
    }

        static final class FakeRefusal implements UseApi.ReadsGameRefusal {
        String message;
        /** 聊天栏收到的服务端系统消息，按收到先后；记号就是条数。 */
        final List<String> chat = new ArrayList<>();
        /** 需要按翻译键走真实拒绝过滤时写进这条聊天日志。 */
        final ChatEventLog typedChat = new ChatEventLog();
        final ClientGameRefusals typedRefusals = new ClientGameRefusals(
                new OverlayMessages(), List::of, () -> 0L, typedChat);
        boolean useTypedChat;

        void addServerChat(String text, String translationKey) {
            useTypedChat = true;
            ReceivedChat base = ReceivedChat.fromServer(text, false).orElseThrow();
            typedChat.append(translationKey == null ? base : base.with(List.of(), translationKey));
        }

        @Override public Optional<String> latestMessage() { return Optional.ofNullable(message); }

        @Override public long chatMark() {
            return useTypedChat ? typedRefusals.chatMark() : chat.size();
        }

        @Override public List<String> systemMessagesSince(long mark) {
            if (useTypedChat) {
                return typedRefusals.systemMessagesSince(mark);
            }
            return List.copyOf(chat.subList((int) mark, chat.size()));
        }

        @Override public List<String> refusalMessagesSince(long mark) {
            if (useTypedChat) {
                return typedRefusals.refusalMessagesSince(mark);
            }
            return systemMessagesSince(mark);
        }
    }

        static final class FakeDrops implements PicksUpDrops {
        Set<Integer> before = Set.of();
        Set<Integer> askedSince;
        PicksUpDrops.Scope askedScope;
        Scripted pickUp;

        @Override public Set<Integer> nearby() { return before; }

        @Override public Action pickUpNewSince(Set<Integer> since) {
            return pickUpNewSince(since, PicksUpDrops.Scope.DEFAULT);
        }

        @Override public Action pickUpNewSince(Set<Integer> since, PicksUpDrops.Scope scope) {
            askedSince = since;
            askedScope = scope;
            pickUp = new Scripted(2, ActionStatus.done(), () -> { });
            return pickUp;
        }
    }

    /** 受保护的格子：拿着东西用算改动世界、空手不算；fenced 里的格子圈起来了或点名保护着。 */
        static final class FakeOthers implements UseApi.OthersThings {
        final Set<BlockPos> fenced = new HashSet<>();

        @Override public boolean changesWorld(String heldItem, ResolvedTarget target) {
            return heldItem != null;
        }

        @Override public boolean someoneElses(ResolvedTarget target, Set<String> protectedLandmarks) {
            return fenced.contains(target.cell());
        }

        @Override public boolean someoneElsesPointedAt(ResolvedTarget target, Set<String> protectedLandmarks) {
            return fenced.contains(target.cell());
        }
    }

        static final class FakeTravel implements UseApi.TravelsTo {
        Scripted walk;

        @Override public Optional<Action> toward(WorldPosition where, boolean heightKnown, Permissions permissions) {
            walk = new Scripted(-1, ActionStatus.done(), () -> { });
            return Optional.of(walk);
        }
    }

        static final class FakeMenus implements UseApi.LooksInMenus {
        FakeLook look;

        @Override public Optional<UseApi.MenuLook> opened(int menuBefore) {
            return Optional.ofNullable(look);
        }
    }

        static final class FakeLook implements UseApi.MenuLook {
        private final Map<String, Integer> contents;
        boolean unrecognized;
        boolean closed;
        /** 认不出布局时关窗前抓下的只读现场；测试按需摆上，不摆等于没抓到。 */
        MenuContent.UnrecognizedMenuSnapshot unrecognizedSnapshot;
        /** 认不出布局时关窗前抓到的截图保存路径；不摆等于没拍到。 */
        Path unrecognizedSnapshotImage;
        private int ran;

        FakeLook(Map<String, Integer> contents) {
            this.contents = contents;
        }

        @Override public Optional<Map<String, Integer>> contents() {
            return ran >= 2 && contents != null ? Optional.of(contents) : Optional.empty();
        }
        @Override public boolean unrecognizedLayout() {
            return unrecognized;
        }
        @Override public Optional<MenuContent.UnrecognizedMenuSnapshot> unrecognizedSnapshot() {
            return Optional.ofNullable(unrecognizedSnapshot);
        }
        @Override public Optional<Path> unrecognizedSnapshotImage() {
            return Optional.ofNullable(unrecognizedSnapshotImage);
        }
        @Override public ActionStatus tick(TickContext context) {
            return ++ran >= 2 ? ActionStatus.done() : ActionStatus.progressed();
        }
        @Override public void close() { closed = true; }
        @Override public String describe() { return "看界面替身"; }
    }

    /** 告示牌编辑界面替身：一直开着，写什么就留下什么。 */
        static final class FakeSignEditor implements SignEditor {
        private final List<String> lines = new ArrayList<>(List.of("", "", "", ""));
        private boolean done;

        static Optional<SignEditor> open() {
            return Optional.of(new FakeSignEditor());
        }

        @Override public boolean editScreenOpen() { return true; }
        @Override public void typeLine(int lineIndex, String text) { lines.set(lineIndex, text); }
        @Override public void pressDone() { done = true; }
        @Override public Optional<List<String>> frontText() {
            return done ? Optional.of(lines.subList(0, 2)) : Optional.empty();
        }
    }
}
