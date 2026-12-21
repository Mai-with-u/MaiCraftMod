// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.spi;

import java.util.List;
import java.util.Optional;

import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.spi.WantedItem;
import org.maiwithu.maicraft.kernel.ability.EstimationState;
import org.maiwithu.maicraft.kernel.ability.GoalEstimate;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.task.Action;
import org.maiwithu.maicraft.kernel.task.ActionStatus;
import org.maiwithu.maicraft.kernel.task.Interruptibility;
import org.maiwithu.maicraft.kernel.task.TaskRecords;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 内部需求的入口：来源备料时缺的原料、缺的工具，都回到同一个拿到物品的引擎去弄。
 * 合成要铁锭、烧炼要燃料、挖矿要镐，走的是同一套问来源、挑最省事的路的过程；
 * 递归的深度上限与防环由实现方（拿到物品的引擎）统一把守，来源不用自己数。
 */
public interface ItemNeeds {

    /**
     * 为一次内部需求给出逐刻推进的动作：把缺的东西弄进背包算做完，弄不到以问题失败。
     * 返回的动作还没开始推进，来源把它排进自己的执行顺序里。
     * 许可原样传下去：内部需求与外面的主需求受同一份许可管。
     */
    Action actionFor(ItemRequest request, Permissions permissions);

    /**
     * 任务直接发起的内部需求（用东西缺了要拿的、施工缺料、备床）：带上任务的记账口，
     * 拿东西途中腾地方存了丢了什么、点了没能确认的，都记进这个任务的结果。
     * 来源备料用上面那个，记账口从外层的拿东西接过来。不在乎这些事实的实现可以只实现上面那个。
     */
    default Action actionFor(ItemRequest request, Permissions permissions, TaskRecords records) {
        return actionFor(request, permissions);
    }

    /**
     * 为了干活去备一把工具（成批采掘前备的、挖这种方块必须有的、挖路前现做的）：和上面一样推进，引擎记下这一层是备工具。
     * 工具做出来是拿来用的，不会被做进外层要的东西里，所以这一层以里的做法可以拿更外层正在拿的东西当原料
     * （为了砍原木做斧头，用身上的原木做木板）。records 为 null 时接外层的记账口。默认实现等价于上面两个。
     */
    default Action actionForTool(ItemRequest request, Permissions permissions, TaskRecords records) {
        return records == null ? actionFor(request, permissions) : actionFor(request, permissions, records);
    }

    /**
     * 带"这一趟还要的另外几样"的内部需求：来源动手时能把好几样一起拿（开一次箱拿几样）就用上它，
     * 用不上的来源照旧只拿自己那一样。每样写着这一刻还缺几件，已经拿够的不放进来。
     * 默认实现忽略它，等价于上面那个。
     */
    default Action actionFor(ItemRequest request, Permissions permissions, TaskRecords records,
            List<ItemRequest> alsoWanted) {
        return actionFor(request, permissions, records);
    }

    /**
     * 一次要几样：一张要货单交给引擎逐样去弄，一样弄不到不耽误别的。
     * 拿到物品的引擎按单子逐样推进、每样重新清点；默认实现逐样串起来，替身实现不必懂批量。
     */
    default Action actionForSeveral(List<ItemRequest> requests, Permissions permissions, TaskRecords records) {
        List<ItemRequest> wants = List.copyOf(requests);
        return new Action() {
            private int index;
            private Action current;
            /** 有一项没拿到：记下第一条原因，别的照走，走完再以问题收场。 */
            private Problem firstFailure;

            @Override public ActionStatus tick(TickContext context) {
                if (current == null) {
                    if (index >= wants.size()) {
                        return firstFailure == null ? ActionStatus.done() : ActionStatus.failed(firstFailure);
                    }
                    current = actionFor(wants.get(index), permissions, records);
                }
                ActionStatus status = current.tick(context);
                if (status instanceof ActionStatus.Running) return status;
                if (status instanceof ActionStatus.Failed failed && firstFailure == null) {
                    firstFailure = failed.problem();
                }
                current.close();
                current = null;
                index++;
                return ActionStatus.progressed();
            }

            @Override public void pause() {
                if (current != null) current.pause();
            }

            @Override public void close() {
                if (current != null) {
                    current.close();
                    current = null;
                }
            }

            @Override public Interruptibility interruptibility() {
                return current == null ? Interruptibility.BETWEEN_ACTIONS : current.interruptibility();
            }

            @Override public String describe() {
                return current == null ? "逐样去拿" : current.describe();
            }
        };
    }

    /**
     * 这一次拿东西里是不是已经确认拿不到它：问遍了各来源、连自己做都做不成。
     * 来源排备料先后时用：先去碰已知拿不到的那样，一件都没有就当场放弃这个做法，不先跑去弄别的原料。
     * 不在拿东西的过程中、或实现不记这件事时为 false。
     */
    default boolean knownUnobtainable(WantedItem wanted) {
        return false;
    }

    /**
     * 问价不拿：问遍各来源，把这点东西弄进背包最近的一条路要走多远（格，按来源自报的代价里的距离算）。
     * 来源排几种做法的先后时用：缺得一样多的做法，缺的原料近的先试，不为凑一块板跑去十格外。
     * 各来源都给不了、或还有来源没看清现场时为空——问不出远近，排法退回原来的先后。
     */
    default Optional<Double> nearestDistanceBlocks(ItemRequest request, Permissions permissions) {
        return Optional.empty();
    }

    /**
     * 问价不拿：各来源里把这点东西弄进背包最省的一条路，总代价折成格（距离加动作，和挑来源用同一把尺子）；
     * 说不准有没有的报价按多走一段算。includeMaking 为假时不算合成、烧炼这类要现做的，只看现成的来路
     * （记得的箱子里有的、自己放下能收回的、挖得到的）。挑可以互换的原料（任一张别的颜色的床）时用。
     * 各来源都给不了、或实现不问时为空。
     */
    default Optional<Double> cheapestCost(ItemRequest request, Permissions permissions, boolean includeMaking) {
        return Optional.empty();
    }

    /** 一遍原料问价的合并结果：最省总代价（问不出时为空）以及是否还有来源没扫完现场。 */
    record PriceQuote(Optional<Double> cost, boolean stillLooking, SourceQuote.Offer stockedContainer) {
        /** 没有确定箱位与足量库存的报价不能拿来合算路程。 */
        public PriceQuote(Optional<Double> cost, boolean stillLooking) {
            this(cost, stillLooking, null);
        }
    }

    /**
     * 一次合并查询 {@link #cheapestCost} 与 {@link #priceStillLooking}：排配方候选时同一样缺失原料
     * 只需问一遍价即可同时拿到代价与是否仍在看现场，避免价问不出时整套全源询问再重复走一遍。
     */
    default PriceQuote priceOf(ItemRequest request, Permissions permissions, boolean includeMaking) {
        Optional<Double> cost = cheapestCost(request, permissions, includeMaking);
        return new PriceQuote(cost, cost.isEmpty() && priceStillLooking(request, permissions, includeMaking));
    }

    /**
     * 与 cheapestCost 同一把问法：这一刻是不是还有来源没看清现场（附近的方块还没扫完）。
     * cheapestCost 问不出价有两种可能——真没有来路，或者只是还没看完；做法排先后要把这两种分开，
     * "还没看完"不该被当成最贵的垫底。实现会重新问一遍，只在问不出价之后用来分辨这两种情形；
     * 实现不记这件事时为 false。
     */
    default boolean priceStillLooking(ItemRequest request, Permissions permissions, boolean includeMaking) {
        return false;
    }

    /**
     * 估算：只问价不拿，按引擎此刻会走的路往下估原料，回一份估算（档位、怎么弄、最远多远、粗估秒数）。
     * 途径、距离、半径都不限，许可照给的；夜里该先备武器还是先备床这类内部判断拿它比哪个费事。
     * 实现不估时回"估不了"。
     */
    default GoalEstimate estimate(ItemRequest request, Permissions permissions) {
        return GoalEstimate.unknown(request.wanted().specifier() + " ×" + request.count(), "拿东西的引擎还没接上");
    }

    /** 后续步骤备料时带上之前估到的位置、库存与在途加工。只读现场的实现仍按自己的估算回答。 */
    default GoalEstimate estimate(ItemRequest request, Permissions permissions, EstimationState before) {
        return estimate(request, permissions);
    }

    /**
     * 先看一眼：问各来源有没有"打开看一眼才知道"的（身上的 AE 终端这五分钟没开过），给第一个看一眼的动作；
     * 都不用看给空。几种做法分不出先后时，看完再挑。
     */
    default Optional<Action> lookAround(ItemRequest request, Permissions permissions) {
        return Optional.empty();
    }

    /**
     * 当前这轮问价的数量额度或墙钟时限是否已经耗尽；耗尽时多候选来源应立即停止继续展开剩余候选，避免阻塞客户端主线程。
     */
    default boolean quoteBudgetExhausted() {
        return false;
    }

    /**
     * 通知问价记忆：当前子问题的报价计算实际撞到了外层正在要的东西（因外层防环而剔除了候选做法或原料）。
     * 没撞到外层约束的无环子问题可在同轮问价内跨分支复用，只有实际撞到外层依赖的子问题才按外层路径隔离。
     * 只有来源自己知道哪条候选因外层被剔除（配方原料、涂抹基底这类来源内部的对应关系），引擎推不出来。
     */
    default void markOuterDependency() {}
}
