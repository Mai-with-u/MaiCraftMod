// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.mining;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.ToIntFunction;

import net.minecraft.world.entity.player.Player;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;

import org.maiwithu.maicraft.behavior.acquire.ReadsItemTags;
import org.maiwithu.maicraft.behavior.experience.ActionCosts;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemNeeds;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.spi.WantedItem;
import org.maiwithu.maicraft.behavior.interaction.spi.BreakAccelerator;
import org.maiwithu.maicraft.behavior.inventory.ItemsToKeep;
import org.maiwithu.maicraft.behavior.inventory.hands.DigToolChoice;
import org.maiwithu.maicraft.behavior.inventory.hands.LiveDigToolRule;
import org.maiwithu.maicraft.game.interaction.DigToolUse;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.Interruptibility;
import org.maiwithu.maicraft.kernel.task.TaskRecords;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 现做工具：挖一格之前身上没有一把对路的工具，时间账划算、料过得了要留的东西，就先做最便宜的那一把再挖。
 * 包在共用的挖格外面：只有带着这一趟规模挖的路径（挖楼梯、清障、采掘）才会现做，别的照原样挖。
 *
 * <p>做一把走拿东西的引擎（合成、临时工作台放下用完收回都是既有的路），按这次任务的许可；料只用身上的，
 * 账算之前先看过不留的料够不够，不为做一把工具出去砍树挖石。做的时间有上限，超了就收手徒手挖。
 * 做了什么、为什么没做在这次任务的结果里说一句；同一种工具一次任务里只说一次，做不成的这次任务不再试。
 */
public final class ToolFirstDigging implements DigsBlocks {

    /** 做一把最多花多久：三十秒。做不完说明料或工作台出了岔子，收手徒手挖，不在这里耗着。类别：玩家常识。 */
    static final long MAKE_BUDGET_TICKS = 20L * 30;
    /** 现做的用途标签：写进拿东西的结果，看得出这是挖路时顺手做的。 */
    static final String PURPOSE = "现做工具";

    private final DigsBlocks digs;
    private final ItemNeeds needs;
    private final ActionCosts costs;
    private final Site site;
    /** 一次任务里已经说过、试过的：按任务的记账口记，任务结束记账口没人用了就跟着丢。 */
    private final Map<TaskRecords, Set<String>> settled = new WeakHashMap<>();

    /** 现做工具在开挖前看的那一眼现场：目标格是什么、身上缺不缺对路工具、能做哪几种、身上的料够不够；离线测试用替身。 */
    interface Site {

        /** 目标格的现场事实：方块 ID、要不要对的工具才掉东西、挑工具看的方块属性、缺对路工具时的空手刻数、能现做的选项。 */
        record TargetCell(String blockId, boolean requiresCorrectToolForDrops, DigToolChoice.Block block,
                OptionalInt handTicksWithoutTool, List<ToolMaking.Option> options) {}

        Optional<TargetCell> inspect(TickContext context, BlockPos target, boolean wantsDrop);

        ToolMaking.Stock stock(TickContext context);

        String reservedMention(TickContext context, BlockPos target, String itemId);
    }

    /**
     * @param digs  共用的挖格
     * @param tools 挑工具：看身上有没有一把对路的
     * @param needs 拿东西的引擎的内需入口：现做走它
     * @param kept  要留的东西：做工具的料只用多出来的
     * @param tags  物品挂着哪些标签：认木板、原木、石质工具材料
     * @param headCount 按当前世界配方读取每一把工具的头料件数
     */
    public ToolFirstDigging(DigsBlocks digs, LiveDigToolRule tools, ItemNeeds needs, ItemsToKeep kept,
            ReadsItemTags tags, ToIntFunction<String> headCount, ActionCosts costs) {
        this(digs, needs, new LiveSite(
                Objects.requireNonNull(tools, "tools"),
                Objects.requireNonNull(kept, "kept"),
                Objects.requireNonNull(tags, "tags"), Objects.requireNonNull(headCount, "headCount")), costs);
    }

    /** 仅供测试：动作经验不带世界时钟（时刻一直是 -1），不接经验学习，做不做工具的估时只按原始估算。 */
    ToolFirstDigging(DigsBlocks digs, ItemNeeds needs, Site site) {
        this(digs, needs, site, new ActionCosts());
    }

    ToolFirstDigging(DigsBlocks digs, ItemNeeds needs, Site site, ActionCosts costs) {
        this.costs = costs;
        this.digs = Objects.requireNonNull(digs, "digs");
        this.needs = Objects.requireNonNull(needs, "needs");
        this.site = Objects.requireNonNull(site, "site");
    }

    @Override public Optional<Action> dig(BlockPos target) {
        return digs.dig(target);
    }

    @Override public Optional<Action> dig(BlockPos target, ToolPrep prep) {
        return Optional.of(new ToolFirst(target.immutable(), prep, () -> digs.dig(target, prep)));
    }

    @Override public Optional<Action> digSkippingChain(BlockPos target, ToolPrep prep, String skippedReason) {
        // 已知换格不变的拒绝原因跳过连锁按键时，现做工具算账照常跑，内层直接走带原因的单挖。
        return Optional.of(new ToolFirst(target.immutable(), prep,
                () -> digs.digSkippingChain(target, prep, skippedReason)));
    }

    @Override public Optional<Action> digChained(BlockPos trigger, Direction face, BreakAccelerator.ChainShape shape,
            Predicate<BlockPos> mayBreak) {
        return digs.digChained(trigger, face, shape, mayBreak);
    }

    @Override public Optional<Action> digChained(BlockPos trigger, Direction face, BreakAccelerator.ChainShape shape,
            Predicate<BlockPos> mayBreak, ToolPrep prep) {
        return Optional.of(new ToolFirst(trigger.immutable(), prep,
                () -> digs.digChained(trigger, face, shape, mayBreak, prep)));
    }

    @Override public Optional<Action> digForChanceDrops(BlockPos target) {
        return digs.digForChanceDrops(target);
    }

    @Override public boolean chains() {
        return digs.chains();
    }

    @Override public boolean gone(TickContext context, BlockPos cell) {
        return digs.gone(context, cell);
    }

    /** 挖一格之前先看要不要现做：要做就先做（有上限），做完或不做都接着挖。 */
    private final class ToolFirst implements TellsToolUse {
        private final BlockPos target;
        private final ToolPrep prep;
        private final Supplier<Optional<Action>> digging;
        private Action making;
        private String makingItem;
        private String dimension;
        private int makingTicks;
        private long deadline;
        private Action dig;
        private boolean decided;

        ToolFirst(BlockPos target, ToolPrep prep, Supplier<Optional<Action>> digging) {
            this.target = target;
            this.prep = prep;
            this.digging = digging;
        }

        // 挖下来的格子用了什么工具：问此刻真正在挖的那一步；还在现做工具时还没挖过，给空表。
        @Override public List<DigToolUse> toolUses() {
            return dig instanceof TellsToolUse tells ? tells.toolUses() : List.of();
        }

        @Override public String notChainedReason() {
            return dig instanceof TellsToolUse tells ? tells.notChainedReason() : null;
        }

        @Override public ActionStatus tick(TickContext context) {
            if (dig != null) return dig.tick(context);
            if (making != null) return making(context);
            if (!decided) {
                decided = true;
                Optional<ActionStatus> started = decide(context);
                if (started.isPresent()) return started.get();
            }
            return startDigging(context);
        }

        // 做着：做完了、做不成或超了时限都收手接着挖；做不成的这次任务不再试。
        private ActionStatus making(TickContext context) {
            makingTicks++;
            ActionStatus status = making.tick(context);
            boolean overdue = context.gameTick() > deadline;
            if (status instanceof ActionStatus.Running && !overdue) return status;
            // 引擎自己结束时由它核实结果，只有这里提前收手的超时要单独记一次。
            if (status instanceof ActionStatus.Running) {
                costs.record(ToolMaking.preparation(dimension, makingItem), ToolMaking.MAKE_TICKS, makingTicks, true);
            }
            making.close();
            making = null;
            if (status instanceof ActionStatus.Done) {
                note("现做 " + makingItem, "做好了，换上它接着挖");
            } else {
                String why = status instanceof ActionStatus.Failed failed ? failed.problem().message()
                        : "做了 " + MAKE_BUDGET_TICKS / 20 + " 秒还没做好";
                note("现做 " + makingItem, "没做成：" + why + "；徒手接着挖");
                settledFor().add("gave-up:" + makingItem);
            }
            return startDigging(context);
        }

        private ActionStatus startDigging(TickContext context) {
            Optional<Action> started = digging.get();
            if (started.isEmpty()) {
                return ActionStatus.failed(Problem.of(Problem.Kind.UNSUPPORTED, "挖方块的现场动作没接上"));
            }
            dig = started.get();
            return dig.tick(context);
        }

        // 身上没有对路的工具才算账：不论要不要掉落，只要徒手硬抠明显划不来且料够就开始做，料不够说一句徒手挖；划不来、看不清现场就直接挖。
        private Optional<ActionStatus> decide(TickContext context) {
            // 点名了工具就只认那一件：不现做、不换别的，交给挖掘器照点名的挖，身上没有就如实失败。
            if (prep.digTool() != null) return Optional.empty();
            Optional<Site.TargetCell> inspected = site.inspect(context, target, prep.wantsDrop());
            if (inspected.isEmpty()) return Optional.empty();
            Site.TargetCell cell = inspected.get();
            if (cell.handTicksWithoutTool().isEmpty() || cell.block() == null || cell.options().isEmpty()) {
                return Optional.empty();
            }
            int handTicks = cell.handTicksWithoutTool().getAsInt();
            dimension = context.player() == null || context.player().gameLevel() == null ? null
                    : context.player().gameLevel().dimension().location().toString();
            ToolMaking.Decision decision = ToolMaking.decide(cell.block(), handTicks, prep.expectedBlocks(),
                    cell.options(), site.stock(context), item -> ToolMaking.ticks(costs, dimension, item));
            String blockId = cell.blockId();
            if (decision instanceof ToolMaking.Decision.NoMaterial lacking) {
                // 这块方块的掉落要靠对的工具，现做又做不出来：不挖了，如实说缺什么。
                // 徒手挖下去这几块矿就白毁了，还让人以为采过了。
                if (prep.wantsDrop() && cell.requiresCorrectToolForDrops()) {
                    return Optional.of(ActionStatus.failed(Problem.of(Problem.Kind.NEED_ITEM,
                            missingToolMessage(context, blockId, lacking))));
                }
                if (settledFor().add("short:" + lacking.option().itemId())) {
                    note("徒手挖 " + blockId, "没现做 " + lacking.option().itemId() + "：" + lacking.why());
                }
                return Optional.empty();
            }
            if (!(decision instanceof ToolMaking.Decision.Make make)) return Optional.empty();
            if (settledFor().contains("gave-up:" + make.option().itemId())) return Optional.empty();
            makingItem = make.option().itemId();
            ItemRequest request = new ItemRequest(WantedItem.ofItem(makingItem), 1, PURPOSE);
            // 现做的是干活用的工具：引擎记下这一层是备工具，做法可以花更外层正在拿的东西。
            making = needs.actionForTool(request, prep.permissions(), prep.records());
            deadline = context.gameTick() + MAKE_BUDGET_TICKS;
            note("现做 " + makingItem, "挖 " + blockId + " 徒手一格 " + handTicks + " 刻，有它每格省 "
                    + make.savedPerBlock() + " 刻，这一趟约 " + prep.expectedBlocks() + " 格，划得来");
            return Optional.of(ActionStatus.progressed());
        }

        // 缺工具的说明：说清这块方块要的是什么、缺在哪；身上被预留着的那把干得了这件事时点它的名，
        // 让人知道不是身上没有，而是留着的不能用。
        private String missingToolMessage(TickContext context, String blockId, ToolMaking.Decision.NoMaterial lacking) {
            String held = site.reservedMention(context, target, lacking.option().itemId());
            if (held != null) {
                return "挖 " + blockId + " 要用对的工具才掉东西，够格的是" + held + "，预留着没自动拿来用";
            }
            return "挖 " + blockId + " 要用对的工具才掉东西，" + lacking.why() + "，问过各来源都拿不到";
        }

        private void note(String tried, String whatHappened) {
            if (prep.records() != null) prep.records().attempt(tried, whatHappened);
        }

        private Set<String> settledFor() {
            if (prep.records() == null) return new HashSet<>();
            return settled.computeIfAbsent(prep.records(), records -> new HashSet<>());
        }

        @Override public void pause() {
            if (making != null) making.pause();
            if (dig != null) dig.pause();
        }

        @Override public void close() {
            if (making != null) making.close();
            if (dig != null) dig.close();
        }

        @Override public Interruptibility interruptibility() {
            if (making != null) return making.interruptibility();
            return dig == null ? Interruptibility.WORKING : dig.interruptibility();
        }

        @Override public String describe() {
            if (making != null) return "现做 " + makingItem + "，做好再挖 " + target.toShortString();
            return dig == null ? "挖 " + target.toShortString() : dig.describe();
        }
    }

    /** 生产现场读取接口：从客户端玩家、目标格方块状态与注册表读出现做工具要的事实。 */
    private static final class LiveSite implements Site {
        private final LiveDigToolRule tools;
        private final ItemsToKeep kept;
        private final ReadsItemTags tags;

        private final ToIntFunction<String> headCount;

        LiveSite(LiveDigToolRule tools, ItemsToKeep kept, ReadsItemTags tags, ToIntFunction<String> headCount) {
            this.headCount = headCount;
            this.tools = tools;
            this.kept = kept;
            this.tags = tags;
        }

        @Override public Optional<TargetCell> inspect(TickContext context, BlockPos target, boolean wantsDrop) {
            Player player = player(context);
            if (player == null || player.level() == null || !player.level().isLoaded(target)) return Optional.empty();
            BlockState state = player.level().getBlockState(target);
            if (state.isAir()) return Optional.empty();
            String blockId = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
            // 已有趁手工具时不用查现做配方。缺工具才按候选工具查索引。
            OptionalInt handTicks = tools.handTicksWithoutTool(player, state, wantsDrop);
            return Optional.of(new TargetCell(blockId, state.requiresCorrectToolForDrops(),
                    tools.block(player, state), handTicks, handTicks.isPresent() ? options(state, wantsDrop) : List.of()));
        }

        // 能现做的几种：看这一格归哪种工具挖（镐、斧、锹、锄，按方块标签认），石头优先、圆石不够才做木的——
        // 石镐每一趟都更便宜，木镐只在料不够时顶用；要掉落时只保留真能挖出掉落的档位，避免做把木镐把矿挖废。
        // 头料件数按这件工具的实际配方读，不再把所有工具都当成三件：锹只要一件、锄两件、镐斧三件。
        private List<ToolMaking.Option> options(BlockState state, boolean wantsDrop) {
            String kind = state.is(BlockTags.MINEABLE_WITH_PICKAXE) ? "pickaxe"
                    : state.is(BlockTags.MINEABLE_WITH_AXE) ? "axe"
                    : state.is(BlockTags.MINEABLE_WITH_SHOVEL) ? "shovel"
                    : state.is(BlockTags.MINEABLE_WITH_HOE) ? "hoe" : null;
            if (kind == null) return List.of();
            List<ToolMaking.Option> options = new ArrayList<>();
            for (ToolMaking.Head head : List.of(ToolMaking.Head.STONE, ToolMaking.Head.PLANKS)) {
                String itemId = "minecraft:" + (head == ToolMaking.Head.PLANKS ? "wooden_" : "stone_") + kind;
                Item toolItem = BuiltInRegistries.ITEM.get(ResourceLocation.parse(itemId));
                ItemStack tool = new ItemStack(toolItem);
                if (tool.isEmpty()) continue;
                boolean drops = !state.requiresCorrectToolForDrops() || tool.isCorrectToolForDrops(state);
                if (wantsDrop && state.requiresCorrectToolForDrops() && !drops) continue;
                options.add(new ToolMaking.Option(itemId, head, headCount.applyAsInt(itemId),
                        tool.getDestroySpeed(state), drops, Math.max(0, tool.getMaxDamage())));
            }
            return List.copyOf(options);
        }

        // 身上能拿来做工具的料：每种按身上件数减去要留的，木板、原木、木棍、石质工具材料、工作台分开数；被留着的另记。
        @Override public ToolMaking.Stock stock(TickContext context) {
            Player player = player(context);
            if (player == null) return new ToolMaking.Stock(0, 0, 0, 0, false, 0, 0);
            Map<String, Integer> carried = new LinkedHashMap<>();
            var inventory = player.getInventory();
            for (int slot = 0; slot < Math.min(36, inventory.getContainerSize()); slot++) {
                ItemStack stack = inventory.getItem(slot);
                if (!stack.isEmpty()) carried.merge(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(),
                        stack.getCount(), Integer::sum);
            }
            ItemStack offhand = player.getOffhandItem();
            if (!offhand.isEmpty()) carried.merge(BuiltInRegistries.ITEM.getKey(offhand.getItem()).toString(),
                    offhand.getCount(), Integer::sum);
            int planks = 0, logs = 0, sticks = 0, stone = 0, keptPlanks = 0, keptStone = 0;
            boolean table = false;
            for (var entry : carried.entrySet()) {
                String itemId = entry.getKey();
                int count = entry.getValue();
                int free = Math.max(0, count - Math.min(count, kept.keep(itemId)));
                Set<String> itemTags = tags.tagsOf(itemId);
                if (itemTags.contains("minecraft:planks")) {
                    planks += free;
                    keptPlanks += count - free;
                } else if (itemTags.contains("minecraft:logs")) {
                    logs += free;
                    keptPlanks += (count - free) * 4;
                } else if (itemTags.contains("minecraft:stone_tool_materials")) {
                    stone += free;
                    keptStone += count - free;
                }
                if (itemId.equals("minecraft:stick")) sticks += free;
                if (itemId.equals("minecraft:crafting_table") && free > 0) table = true;
            }
            return new ToolMaking.Stock(planks, logs, sticks, stone, table, keptPlanks, keptStone);
        }

        // 身上被预留着、又挖得下这块方块的这类东西：按要做的工具的名字认（stone_pickaxe 认 "pickaxe"）。
        @Override public String reservedMention(TickContext context, BlockPos target, String itemId) {
            Player player = player(context);
            if (player == null || player.level() == null || !player.level().isLoaded(target)) return null;
            BlockState state = player.level().getBlockState(target);
            String kind = itemId.substring(itemId.lastIndexOf('_') + 1);
            int size = Math.min(36, player.getInventory().getContainerSize());
            for (int slot = 0; slot < size; slot++) {
                ItemStack stack = player.getInventory().getItem(slot);
                if (stack.isEmpty()) continue;
                String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
                if (!id.endsWith(kind)) continue;
                if (!stack.isCorrectToolForDrops(state)) continue;
                int keep = kept.keep(id);
                if (keep <= 0) continue;
                return stack.getHoverName().getString() + "（留 " + (keep == ItemsToKeep.ALL ? "全部" : keep + " 件") + "）";
            }
            return null;
        }

        private static Player player(TickContext context) {
            return context.player() == null ? null : context.player().player();
        }
    }
}
