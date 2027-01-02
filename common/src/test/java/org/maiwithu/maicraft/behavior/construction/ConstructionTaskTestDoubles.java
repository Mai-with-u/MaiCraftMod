// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.construction;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.Item;
import org.maiwithu.maicraft.behavior.interaction.spi.DismantleTool;
import org.maiwithu.maicraft.behavior.interaction.spi.BreakAccelerator;
import org.maiwithu.maicraft.behavior.construction.spi.PlacementRules;
import java.util.function.Predicate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import org.maiwithu.maicraft.behavior.permission.StructureProtection;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import org.maiwithu.maicraft.behavior.acquire.mining.DigsBlocks;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemNeeds;
import org.maiwithu.maicraft.behavior.approach.ApproachTarget;
import org.maiwithu.maicraft.behavior.approach.BringsPlayerClose;
import org.maiwithu.maicraft.behavior.approach.ProtectedCells;
import org.maiwithu.maicraft.behavior.interaction.InteractionResult;
import org.maiwithu.maicraft.behavior.permission.PermissionCheck;
import org.maiwithu.maicraft.game.interaction.InteractionConfirmation;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.Interruptibility;
import org.maiwithu.maicraft.kernel.task.TickContext;

/** 施工任务测试（ConstructionTaskTest）的离线替身：工地、点击、挖掘、靠近、许可、记账与放置规则替身都从这里拿，替身行为只在这一处定义。 */
final class ConstructionTaskTestDoubles {

    static final String DIM = "minecraft:overworld";
    static BlockState STONE;
    static BlockState AIR;

    /** 方块注册表要等引导完才能碰：静态字段在这里才赋值，不在类加载时碰 Blocks。 */
    static void bootMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        // 方块注册表要等引导完才能碰：静态字段在这里才赋值，不在类加载时碰 Blocks。
        STONE = Blocks.STONE.defaultBlockState();
        AIR = Blocks.AIR.defaultBlockState();
    }

    /** 替身工地：一张世界表、身上的东西、脚下的格；什么都能一刻做完。 */
    static final class Fake implements ConstructionApi.ReadsSite, ConstructionApi.PlansPlacement, ConstructionApi.Clicks,
            DigsBlocks, ItemNeeds, ConstructionApi.HoldsItem, ConstructionApi.Guards, ConstructionApi.Ledger, BringsPlayerClose {
        final Map<BlockPos, BlockState> world = new HashMap<>();
        final Map<String, Integer> carried = new HashMap<>();
        /** 这个工地许不许垫临时方块；组装好的物理结构上不许。 */
        boolean temporariesAllowed = true;
        final Set<BlockPos> protectedCells = new HashSet<>();
        /** 只有蹲着才放得出要的样子的格（机械动力的方向机器）；放的时候记下这一下蹲没蹲。 */
        final Set<BlockPos> crouchOnly = new HashSet<>();
        final Map<BlockPos, Boolean> sneakedAt = new HashMap<>();
        /** 原版放出来会是这个样子的格（朝向不对）；拿扳手点一下转成蓝图里的样子。 */
        final Map<BlockPos, BlockState> placesAs = new HashMap<>();
        final List<Direction> turnedFaces = new ArrayList<>();
        final Set<String> unobtainable = new HashSet<>();
        final List<BlockPos> temporaries = new ArrayList<>();
        final List<String> siteNotes = new ArrayList<>();
        /** 装了的连锁挖替身；为空时连锁挖一格就是普通地挖。 */
        Chain chain;
        final List<DismantleTool> dismantlers = new ArrayList<>();
        final List<PlacementRules> rules = new ArrayList<>();
        /** 每次放的放法与放到的格，按出手顺序。 */
        final List<PlacementPrediction.Placement> clicks = new ArrayList<>();
        final List<BlockPos> placedOrder = new ArrayList<>();
        /** 倒过的桶（物品名），按倒的先后。 */
        final List<String> pouredItems = new ArrayList<>();
        /** 点下去方块落成了、交互却报出岔子的格：模拟确认说不清，方块其实已经在那里。 */
        final Set<BlockPos> clickFailsAfterPlacing = new HashSet<>();
        /** 点下去视线总被挡住的格：射线先碰上了别的方块，从哪一面、站哪里点都放不下去。 */
        final Set<BlockPos> hiddenCells = new HashSet<>();
        /** 像保护判断里"像玩家放的门"那条推断：现场是门就当别人的东西，归属记录还没到。 */
        boolean doorsLookPlayerMade;
        int digCalls;
        BlockPos feet = new BlockPos(5, 64, 5);
        /** 站在某一格里的生物（称呼）：原版不让往这一格放方块。 */
        final Map<BlockPos, String> creatures = new HashMap<>();
        /** 挡在人眼睛和要点的那一面之间的生物（称呼）：点下去点到它，放不上。 */
        String creatureInView;
        /** 生物还要挡几下才走开（按被它挡住的次数算）；一直不走为最大值。 */
        int creatureStaysFor = Integer.MAX_VALUE;

        final Set<BlockPos> unloadedCells = new HashSet<>();
        ConstructionApi.Travels travel;

        Fake ground(int y) {
            for (int x = -3; x <= 8; x++) for (int z = -3; z <= 8; z++) world.put(new BlockPos(x, y, z), STONE);
            return this;
        }

        final Set<BlockPos> hidden = new HashSet<>();
        final Map<BlockPos, StructureProtection> archives = new HashMap<>();
        @Override public boolean visible(BlockPos pos) { return loaded(pos) && !hidden.contains(pos); }
        @Override public boolean natural(BlockPos pos) { return state(pos).is(Blocks.DIRT); }
        @Override public StructureProtection structure(BlockPos pos) { return archives.getOrDefault(pos, StructureProtection.NONE); }
        @Override public boolean loaded(BlockPos pos) { return !unloadedCells.contains(pos); }
        @Override public BlockState state(BlockPos pos) { return world.getOrDefault(pos, AIR); }
        @Override public String dimension() { return DIM; }
        @Override public BlockPos feet() { return feet; }
        @Override public int carried(String itemId) { return carried.getOrDefault(itemId, 0); }
        @Override public boolean creative() { return false; }
        @Override public boolean unbreakable(BlockPos pos) { return state(pos).is(Blocks.BEDROCK); }
        @Override public boolean temporaryBlocksAllowed() {
            return temporariesAllowed;
        }

        @Override public Optional<String> temporaryMaterial() {
            return carried("minecraft:cobblestone") > 0 ? Optional.of("minecraft:cobblestone") : Optional.empty();
        }

        @Override public Optional<PlacementPrediction.Placement> predict(PlannedCell cell, BlockPos clicked, Direction face) {
            // 替身的原版：格里站着生物就说落不下来；挡够了次数生物走开。
            if (creatures.containsKey(cell.pos())) {
                if (--creatureStaysFor >= 0) return Optional.of(new PlacementPrediction.Placement(clicked, face, null, false));
                creatures.remove(cell.pos());
            }
            BlockState predicted = cell.state();
            // 替身的原版：门总是关着放下来，开关由验收去按。
            if (predicted.hasProperty(BlockStateProperties.OPEN)) predicted = predicted.setValue(BlockStateProperties.OPEN, false);
            if (placesAs.containsKey(cell.pos())) predicted = placesAs.get(cell.pos());
            return Optional.of(new PlacementPrediction.Placement(clicked, face, predicted, crouchOnly.contains(cell.pos())));
        }
        @Override public boolean requiresSneak(BlockPos clicked) { return false; }
        @Override public Optional<String> creatureIn(BlockPos pos) { return Optional.ofNullable(creatures.get(pos)); }
        @Override public Optional<String> creatureBetween(BlockPos clicked, Direction face) { return Optional.ofNullable(creatureInView); }
        // 替身转法：放出来的样子点一下东面就转成蓝图里的样子（拿木棍当扳手）。
        @Override public Optional<PlacementRules.Turns> turnsTo(BlockState placed, Predicate<BlockState> wanted) {
            for (var wrong : placesAs.entrySet()) {
                if (wrong.getValue().equals(placed)) return Optional.of(new PlacementRules.Turns(Items.STICK, List.of(Direction.EAST)));
            }
            return Optional.empty();
        }
        @Override public Click turn(BlockPos block, Direction face, InteractionConfirmation confirmation) {
            return click(() -> {
                turnedFaces.add(face);
                world.put(block, turnTo.getOrDefault(block, state(block)));
            });
        }
        final Map<BlockPos, BlockState> turnTo = new HashMap<>();

        @Override public Click place(PlannedCell cell, PlacementPrediction.Placement placement, boolean sneak, PlacementConfirmation confirmation) {
            Runnable effect = () -> {
                sneakedAt.put(cell.pos(), sneak);
                clicks.add(placement);
                placedOrder.add(cell.pos());
                world.put(cell.pos(), placement.predicted());
                for (var half : PlacementPrediction.generatedBy(cell.pos(), placement.predicted())) world.put(half.pos(), half.expected());
                carried.merge(BuiltInRegistries.ITEM.getKey(cell.item()).toString(), -1, Integer::sum);
            };
            if (hiddenCells.contains(cell.pos())) return new Click(new Blocked(), () -> null);
            if (clickFailsAfterPlacing.contains(cell.pos())) return new Click(new FailingAfter(effect, "交互结果出乎预料"), () -> null);
            // 视线上挡着生物：点到的是它，方块没放下去；挡够了次数它走开。
            if (creatureInView != null) {
                if (--creatureStaysFor >= 0) return new Click(new FailingAfter(() -> { }, "点到了生物"), () -> null);
                creatureInView = null;
            }
            return click(effect);
        }
        @Override public Click pour(PlannedCell cell, InteractionConfirmation confirmation) {
            return click(() -> {
                pouredItems.add(BuiltInRegistries.ITEM.getKey(cell.item()).getPath());
                world.put(cell.pos(), cell.state());
                carried.merge(BuiltInRegistries.ITEM.getKey(cell.item()).toString(), -1, Integer::sum);
                carried.merge("minecraft:bucket", 1, Integer::sum);
            });
        }
        @Override public Click scoop(BlockPos source, InteractionConfirmation confirmation) {
            return click(() -> world.put(source, AIR));
        }
        @Override public Click use(BlockPos block, InteractionConfirmation confirmation) {
            return click(() -> world.put(block, state(block).cycle(BlockStateProperties.OPEN)));
        }
        private Click click(Runnable effect) {
            return new Click(new Immediate(effect), () -> InteractionResult.applied("替身确认"));
        }

        @Override public Optional<Action> dig(BlockPos target) {
            digCalls++;
            if (nextDig != null) {
                Action given = nextDig;
                nextDig = null;
                return Optional.of(given);
            }
            // 每一挖都当场失败：演收临时方块时走得到却拆不下来的块。
            if (digsFail) return Optional.of(new Failing("拆不动"));
            return Optional.of(new Immediate(() -> {
                List<BlockState> queue = refillAfterDig.get(target);
                if (queue != null && !queue.isEmpty()) {
                    world.put(target, queue.removeFirst());
                } else {
                    world.put(target, AIR);
                }
            }));
        }

        /** 为真时每一次挖都当场失败：只用于不用清障的场景，收临时方块收不下来。 */
        boolean digsFail;

        /** 下一次挖交出的动作，只用一次；没给就一刻挖掉。用来演挖着不动的格。 */
        Action nextDig;
        /** 某格被挖完后紧接着由上方重力方块塌落补进的队列：每次挖掉弹出一块填入原格。 */
        final Map<BlockPos, List<BlockState>> refillAfterDig = new HashMap<>();
        // 连锁挖替身：模组那一批每一格清障都同意才整批挖掉，不然和普通地挖一样只挖触发格。
        @Override public boolean chains() { return chain != null; }
        @Override public Optional<Action> digChained(BlockPos trigger, Direction face, BreakAccelerator.ChainShape shape,
                Predicate<BlockPos> mayBreak) {
            if (chain == null) return dig(trigger);
            List<BlockPos> batch = chain.batchFrom(trigger, face);
            if (batch.size() < 2 || !batch.stream().allMatch(mayBreak)) return dig(trigger);
            return Optional.of(new Immediate(() -> {
                chain.batches++;
                for (BlockPos pos : batch) world.put(pos, AIR);
            }));
        }
        @Override public Action actionFor(ItemRequest request, Permissions permissions) {
            String item = request.wanted().itemId();
            if (unobtainable.contains(item)) return new Failing("附近找不到 " + item);
            return new Immediate(() -> carried.merge(item, request.count(), Integer::sum));
        }
        @Override public ConstructionApi.HoldPlan hold(String itemId) { return new ConstructionApi.HoldPlan.Ready(); }
        /** 受保护格被拒时统一交出的许可问题；null 时用默认的"是玩家的东西"（不带建议）。 */
        Problem protectedRefusal;
        /** 逐格定制的许可拒绝：演一次施工里多种拒绝混着来；没配的格退回 protectedRefusal 或默认。 */
        final Map<BlockPos, Problem> refusalsByCell = new HashMap<>();
        @Override public Optional<Problem> allows(PermissionCheck.WorldAction action, BlockPos pos, String blockType) {
            boolean guessed = doorsLookPlayerMade && state(pos).getBlock() instanceof DoorBlock;
            if (!protectedCells.contains(pos) && !guessed) return Optional.empty();
            Problem refusal = refusalsByCell.containsKey(pos) ? refusalsByCell.get(pos)
                    : protectedRefusal != null ? protectedRefusal
                    : Problem.of(Problem.Kind.NEED_APPROVAL, pos.toShortString() + " 是玩家的东西");
            return Optional.of(refusal);
        }
        @Override public void siteStarted(Blueprint blueprint) { siteNotes.add("开工"); }
        @Override public void temporaryPlaced(BlockPos pos, String blockType, String purpose) { temporaries.add(pos); }
        @Override public void temporaryRemoved(BlockPos pos) { temporaries.remove(pos); }
        @Override public List<BlockPos> temporaries() { return List.copyOf(temporaries); }
        /** 下一次走近交出的动作，只用一次；没给就一刻走到。用来演"施工正悬空走在半路"。 */
        Action approach;
        /** 每次走近都交出的动作：演走不到的格走近限时一次又一次到点。优先级在一次性 approach 之后。 */
        Action stuckApproach;
        /** 走近这些格的头几次交出"走不到"（演换站位也走不到的格）：值还剩几次要拦，拦一次减一。 */
        final Map<BlockPos, Integer> approachBlocked = new HashMap<>();
        /** 走近被叫了几次：清障挖到一半被打断，回来要先重新走近再挖。 */
        int towardCalls;
        @Override public Action toward(ApproachTarget target, Permissions permissions) {
            towardCalls++;
            if (approach != null) {
                Action given = approach;
                approach = null;
                return given;
            }
            if (stuckApproach != null) return stuckApproach;
            Integer blockedLeft = approachBlocked.get(target.block());
            if (blockedLeft != null && blockedLeft > 0) {
                approachBlocked.put(target.block(), blockedLeft - 1);
                return new Action() {
                    @Override public ActionStatus tick(TickContext context) {
                        return ActionStatus.failed(Problem.of(Problem.Kind.UNREACHABLE, "附近没有能站的位置"));
                    }
                    @Override public String describe() { return "走不到"; }
                };
            }
            return new Immediate(() -> { });
        }
        /** 每次带着"这些格不许站"去靠近时记下那份判断，按靠近的先后。 */
        final List<ProtectedCells> avoided = new ArrayList<>();
        /** 避开某些格时一个站位都站不了：带着要避开的格去靠近就走不到。 */
        boolean noSpotOutsideAvoided;
        @Override public Action toward(ApproachTarget target, Permissions permissions, ProtectedCells avoid) {
            avoided.add(avoid);
            if (noSpotOutsideAvoided) {
                return new Action() {
                    @Override public ActionStatus tick(TickContext context) {
                        return ActionStatus.failed(Problem.of(Problem.Kind.UNREACHABLE, "附近没有能站的位置"));
                    }
                    @Override public String describe() { return "靠近"; }
                };
            }
            return toward(target, permissions);
        }
        boolean nether;
        @Override public boolean lavaSpreadsFar() { return nether; }

        ConstructionServices services() {
            return new ConstructionServices(this, this, this, this, this, this, this, this, this, travel, dismantlers, rules);
        }
    }

    /** 一刻做完的动作。 */
    record Immediate(Runnable effect) implements Action {
        @Override public ActionStatus tick(TickContext context) { effect.run(); return ActionStatus.done(); }
        @Override public String describe() { return "替身动作"; }
    }

    /** 先把方块落下去、再报出岔子的动作：世界变了，交互的结论却说不清。 */
    record FailingAfter(Runnable effect, String why) implements Action {
        @Override public ActionStatus tick(TickContext context) {
            effect.run();
            return ActionStatus.failed(Problem.of(Problem.Kind.UNSUPPORTED, why));
        }
        @Override public String describe() { return "替身出岔子"; }
    }

    /** 点下去视线被挡住的一下：射线先碰上了别的方块，什么都没放下去，和实机交互确认给的结论一样。 */
    record Blocked() implements Action {
        @Override public ActionStatus tick(TickContext context) {
            return ActionStatus.failed(Problem.of(Problem.Kind.UNREACHABLE,
                    "从当前位置看要点的那一面被挡住：射线命中了别的方块，需要换站位"));
        }
        @Override public String describe() { return "替身视线被挡"; }
    }

    /** 悬空走着的一下：叫它先停稳就再推进两刻落地，落地了就算这一下做完；落地前停不稳。 */
    static final class Landing implements Action {
        int ticks;
        int stops;
        /** 叫停之后推进了几刻；没在收尾为 -1。 */
        int stopTicks = -1;

        @Override public ActionStatus tick(TickContext context) {
            ticks++;
            if (stopTicks >= 0) stopTicks++;
            return landed() ? ActionStatus.done() : ActionStatus.running();
        }

        boolean landed() {
            return stopTicks >= 2;
        }

        @Override public boolean stopSafely() {
            stops++;
            stopTicks = 0;
            return true;
        }

        @Override public boolean stoppedSafely() {
            return stopTicks < 0 || landed();
        }

        @Override public Interruptibility interruptibility() {
            return landed() ? Interruptibility.BETWEEN_ACTIONS : Interruptibility.UNSAFE_TO_STOP;
        }

        @Override public String describe() { return "悬空走着"; }
    }

    record Failing(String why) implements Action {
        @Override public ActionStatus tick(TickContext context) { return ActionStatus.failed(Problem.of(Problem.Kind.NEED_ITEM, why)); }
        @Override public String describe() { return "替身失败"; }
    }

    /** 一直挖着不下来的动作：演够不着、被挡住的格。 */
    static final class 挖着不动 implements Action {
        @Override public ActionStatus tick(TickContext context) { return ActionStatus.running(); }
        @Override public String describe() { return "挖着不动"; }
    }

    /** 一直走不到的动作：演走向站位永远走不完（人掉进深坑、站位在够不着的高处）。 */
    static final class 走着不动 implements Action {
        @Override public ActionStatus tick(TickContext context) { return ActionStatus.running(); }
        @Override public String describe() { return "走着不动"; }
    }

    /** 连锁挖替身：命中面 3×3 里触发格连着它东边一格一起挖，只在触发格是 (0,64,0) 时连。 */
    static final class Chain {
        int batches;
        /** 像 FTB 的小型方形：命中面上以触发格为中心的 3×3。为假时只认 (0,64,0) 连着东边一格。 */
        boolean square;
        List<BlockPos> batchFrom(BlockPos trigger, Direction face) {
            if (!square) return trigger.equals(new BlockPos(0, 64, 0)) ? List.of(trigger, trigger.east()) : List.of();
            List<BlockPos> batch = new ArrayList<>();
            for (int a = -1; a <= 1; a++) {
                for (int b = -1; b <= 1; b++) {
                    // 点顶面是水平的一片；没指定面时按点侧面算，是竖着的一片（会伸到地面以上）。
                    batch.add(face == Direction.UP ? trigger.offset(a, 0, b) : trigger.offset(a, b, 0));
                }
            }
            return batch;
        }
    }

    /** 放置规则替身：认一种方块，说拿什么放、对着哪一格放、要等哪几格。 */
    record Rule(BlockState block, Item item, BlockPos placeAtOffset, List<BlockPos> after) implements PlacementRules {
        @Override public Optional<Placement> placementFor(BlockState state, BlockPos at, ReadsBlocks world) {
            return state.is(block.getBlock()) ? Optional.of(new Placement(item, at.offset(placeAtOffset))) : Optional.empty();
        }
        @Override public List<BlockPos> placeAfter(BlockState state) {
            return state.is(block.getBlock()) ? after : List.of();
        }
    }
}
