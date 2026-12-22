// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.mining;

import java.util.List;
import java.util.function.ToIntFunction;
import java.util.Optional;

import org.maiwithu.maicraft.behavior.experience.ActionCosts.Activity;
import org.maiwithu.maicraft.behavior.experience.ActionCosts.Situation;
import org.maiwithu.maicraft.behavior.experience.ActionCosts;
import org.maiwithu.maicraft.behavior.inventory.hands.DigToolChoice;

/**
 * 现做工具的账：身上没有一把对路的工具时，做一把划不划算、做哪一种、身上的料够不够。纯判断。
 *
 * <p>算的是时间账，不是挖多少格才值：每格省的刻数 × 这一趟预计挖的格数 > 做一把的耗时，就做，哪怕只挖一两格。
 * 石头徒手一格 150 刻、木镐 23 刻，一格就回本；泥土每格只省几刻，十几格才回本。按现场提供的顺序挑第一把划算且有料的工具。
 *
 * <p>料只算身上过得了"要留的东西"那道关的（预留的、正要用的不算），不为做一把工具出去砍树挖石。
 * 头料件数按这件工具的实际配方来（镐斧三件，锹一件、锄两件，由现场读配方时算好放进选项）；另加两根木棍；
 * 木棍一次两块木板出四根；没带工作台再要四块木板做一个（做好放下、用完收回）。
 * 一根原木能出四块木板。木棍、工作台、木板换算按原版配方的件数（C 玩家常识常数），不实测。
 */
public final class ToolMaking {

    /** 没有经验时估做工作台、放下、合成工具和收回约百余刻。 */
    public static final int MAKE_TICKS = 120;
    private static final int STICKS = 2;
    private static final int PLANKS_PER_STICK_CRAFT = 2;
    private static final int PLANKS_PER_TABLE = 4;
    private static final int PLANKS_PER_LOG = 4;

    private ToolMaking() {}

    /** 备一把工具从请求到入手，含做工作台、备料和走到手边。 */
    public static Situation preparation(String dimension, String item) {
        return new Situation(Activity.TOOL, dimension, item, "prepare");
    }

    /** 补做工具的工期只看做成的经历，决定要不要先做时再算上白跑。 */
    public static ActionCosts.Forecast forecast(ActionCosts costs, String dimension, String item) {
        return costs.forecast(preparation(dimension, item), MAKE_TICKS);
    }

    public static int ticks(ActionCosts costs, String dimension, String item) {
        return (int) Math.round(forecast(costs, dimension, item).total());
    }

    /**
     * 这趟要挖 blocks 格、手上这件还能挖 remainingUses 格、新做一把能挖 maxUses 格时要现做几把：
     * 耐久以内的数量不做，不够的差数按一把能挖的格数向上取整。maxUses 不知道（0）时按一把够用算，
     * 手上的还够也为零把。估算推演与动手备工具用的是同一个算法。
     */
    public static long toolsNeeded(int blocks, int remainingUses, int maxUses) {
        int left = blocks - Math.max(0, remainingUses);
        if (left <= 0) return 0;
        if (maxUses <= 0) return 1;
        return ((long) left + maxUses - 1) / maxUses;
    }

    /** 头料是什么：木板还是石质工具材料（圆石、深板岩圆石、黑石）。 */
    public enum Head { PLANKS, STONE }

    /**
     * 一种能现做的工具。
     *
     * @param itemId    物品 ID，例如 minecraft:wooden_pickaxe
     * @param head      头料
     * @param headCount 这件工具的配方要几件头料（镐斧三件、锹一件、锄两件；由现场实际配方读出）
     * @param speed     它挖这一格的速度倍数（原版问出来的）
     * @param drops     拿它挖这一格掉不掉东西
     * @param maxUses   新做出来一把能挖多少格（按耐久读）；不知道或不计耐久时为 0，按一把能干完算
     */
    public record Option(String itemId, Head head, int headCount, float speed, boolean drops, int maxUses) {
        public Option {
            if (headCount < 1) throw new IllegalArgumentException("头料件数至少为 1：" + headCount);
            if (maxUses < 0) throw new IllegalArgumentException("一把工具的耐久不能为负：" + maxUses);
        }

        /** 不知道耐久、或做一把就够用的选项。 */
        public Option(String itemId, Head head, int headCount, float speed, boolean drops) {
            this(itemId, head, headCount, speed, drops, 0);
        }
    }

    /**
     * 身上能拿来做工具的料，都是过了要留的东西那道关之后的件数；另记被留着的有多少，挡住时说得清。
     *
     * @param planks        不留的木板
     * @param logs          不留的原木
     * @param sticks        不留的木棍
     * @param stone         不留的石质工具材料
     * @param table         身上带着工作台
     * @param keptPlanks    被留着的木板与原木（折成木板）
     * @param keptStone     被留着的石质工具材料
     */
    public record Stock(int planks, int logs, int sticks, int stone, boolean table, int keptPlanks, int keptStone) {}

    /** 结论：做哪一把、划不来、或划得来但料不够（为什么）。 */
    public sealed interface Decision {
        /** 做这一把：每格省多少刻、这一趟省多少刻。 */
        record Make(Option option, int savedPerBlock, long savedTotal) implements Decision {}

        /** 划不来：这一趟最多省这么多刻，不到做一把的耗时。 */
        record NotWorth(long bestSaving) implements Decision {}

        /** 划得来但料不够：最省的那一把是什么、缺的是什么。 */
        record NoMaterial(Option option, String why) implements Decision {}
    }

    /**
     * 算一笔账。
     *
     * @param block          要挖的这一格
     * @param handTicks      身上没有对路工具时挖一格要多少刻
     * @param expectedBlocks 这一趟预计还要挖几格（估不出给 1：挖一格就回本兜底）
     * @param options        能现做的几种，按现场优先级排列
     */
    public static Decision decide(DigToolChoice.Block block, int handTicks, int expectedBlocks, List<Option> options,
            Stock stock) {
        return decide(block, handTicks, expectedBlocks, options, stock, ignored -> MAKE_TICKS);
    }

    /** 同一种镐的备料实绩只用在这种镐上，做几把就付几次。 */
    public static Decision decide(DigToolChoice.Block block, int handTicks, int expectedBlocks, List<Option> options,
            Stock stock, ToIntFunction<String> preparationTicks) {
        long best = 0;
        Option firstShort = null;
        String firstWhy = null;
        for (Option option : options) {
            int saved = handTicks - DigToolChoice.ticksPerBlock(block, option.speed(), option.drops()
                    || !block.needsCorrectTool());
            int blocks = Math.max(1, expectedBlocks);
            // 做一把工具能挖几格按耐久算：这一趟要换几把，就多做几次、多做几次的耗时也从省下的时间里扣。
            long tools = toolsNeeded(blocks, 0, option.maxUses());
            int price = preparationTicks.applyAsInt(option.itemId());
            long total = (long) saved * blocks - (tools - 1) * price;
            best = Math.max(best, total);
            if (total <= price) continue;
            Optional<String> missing = missing(option, stock);
            if (missing.isEmpty()) return new Decision.Make(option, saved, total);
            if (firstShort == null) {
                firstShort = option;
                firstWhy = missing.get();
            }
        }
        return firstShort != null ? new Decision.NoMaterial(firstShort, firstWhy) : new Decision.NotWorth(best);
    }

    private static Optional<String> missing(Option option, Stock stock) {
        return shortOf(option.head(), option.headCount(), stock);
    }

    /**
     * 料够不够做一把这种头料、这种头料件数的工具：头料 headCount 件、木棍两根（不够就拿两块木板现做四根）、
     * 没带工作台再四块木板。够了给空；不够说缺的是什么。成批采掘前备建议用的工具时也问这一本账。
     */
    public static Optional<String> shortOf(Head head, int headCount, Stock stock) {
        if (headCount < 1) throw new IllegalArgumentException("头料件数至少为 1：" + headCount);
        int planksNeeded = (stock.sticks() >= STICKS ? 0 : PLANKS_PER_STICK_CRAFT)
                + (stock.table() ? 0 : PLANKS_PER_TABLE)
                + (head == Head.PLANKS ? headCount : 0);
        int planksOnHand = stock.planks() + stock.logs() * PLANKS_PER_LOG;
        if (head == Head.STONE && stock.stone() < headCount) {
            return Optional.of("石质的料（圆石这类）要 " + headCount + " 块，身上不留的只有 " + stock.stone() + " 块"
                    + (stock.keptStone() > 0 ? "（留着 " + stock.keptStone() + " 块）" : ""));
        }
        if (planksOnHand < planksNeeded) {
            return Optional.of("木板要 " + planksNeeded + " 块（原木一根折四块），身上不留的只有 " + planksOnHand + " 块"
                    + (stock.keptPlanks() > 0 ? "（留着 " + stock.keptPlanks() + " 块）" : ""));
        }
        return Optional.empty();
    }
}
