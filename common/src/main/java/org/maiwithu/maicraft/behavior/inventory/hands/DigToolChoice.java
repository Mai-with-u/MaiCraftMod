// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.inventory.hands;

import java.util.ArrayList;
import java.util.List;
import java.util.OptionalInt;

/**
 * 挑工具：对着要挖的一格，把主手、背包里的东西和空手放在同一本账上，挑这一趟最便宜的那样东西。
 * 纯判断，只读给进来的事实。
 *
 * <p>账上算两笔：
 * <ul>
 * <li>磨损成本：挖一格磨掉多少耐久（镐斧锹 1 点、剑 2 点，问工具的方块破坏组件），按最大耐久折算成这件东西的
 *     几分之几，再乘它的材料价值和附魔附加价值。带经验修补的按折扣算——磨掉的耐久多半会被经验补回来。</li>
 * <li>时间成本：挖一格要多少刻乘以时间单价。拿不到掉落的挖法慢一倍多，同样按它算。</li>
 * </ul>
 * 空手也进这本账：不磨耐久，只花时间。所以挖木板时拿剑不如空手，挖一格石头时钻石镐反而比石镐便宜。
 *
 * <p>先于账的几条硬规矩：
 * <ol>
 * <li>掉落敏感的方块（矿石、玻璃、树叶这类，认不出的模组方块也算）：带精准采集或时运的不参与竞争——
 *     主手握着又对路的不换走，背包里带着的也不换上来，换上去等于替人定了要哪种掉落。</li>
 * <li>带经验修补、精准采集或时运的珍贵工具再挖这一格就要碎时（剩余耐久不超过单格磨损），停手留住最后一点耐久，
 *     在背包里不换上来，在主手上主动换走或腾空手；普通无稀有附魔工具允许一直用到最后一点耐久。</li>
 * <li>调用方预留的东西不自动拿来挖；主手已经握着的照用。</li>
 * <li>这一趟要掉落、方块又要对的工具才掉时，挖不到掉落的候选不参与竞争。</li>
 * </ol>
 * 账算完，赢家不是主手时要看换手值不值：这一趟省下的超过换手代价才换；主手挖不到掉落时不看省多少，直接换。
 */
public final class DigToolChoice {

    /** 一刻值多少：时间成本 = 挖一格的刻数 × 这个价。 */
    public static final double TIME_PRICE_PER_TICK = 0.01;
    /** 换手一次折算的成本：手上这把这一趟能省下的超过它才值得换。 */
    public static final double SWAP_COST = 0.2;
    /** 同类型更高阶工具升级切换门槛（速度达主手两倍及以上）：换上后显著提速，降低单格切换门槛。 */
    public static final double UPGRADE_SWAP_COST = 0.1;
    /** 快捷栏内同类型高阶工具升级门槛：滚轮一键切换几乎无耗时。 */
    public static final double HOTBAR_UPGRADE_SWAP_COST = 0.05;
    /** 有经验修补的工具，磨掉的耐久多半会被补回来，磨损成本按这个折扣算。 */
    public static final double MENDING_DISCOUNT = 0.2;
    /** 认不出材料的工具先按这个价算，别把不认识的模组工具当白菜。 */
    public static final double UNKNOWN_MATERIAL_VALUE = 5.0;
    /** 精准采集、时运会改掉落，按这个价算它对人的稀有价值。 */
    public static final double DROP_CHANGING_VALUE = 50.0;
    /** 其他附魔的附加价值。 */
    public static final double OTHER_ENCHANT_VALUE = 5.0;

    private DigToolChoice() {}

    /**
     * 背包里一格东西挖这一格的样子。
     *
     * @param slot          背包格号（0~8 快捷栏，9~35 主背包）
     * @param empty         这一格是空的
     * @param speed         它挖这一格的有效速度（工具自己的速度，带效率的已换算成加快的倍数；空手 1）
     * @param drops         拿它挖这一格掉不掉东西（够不够格）
     * @param maxDurability 满耐久；没有耐久为 0
     * @param durabilityLeft 还剩多少耐久；没有耐久为 0
     * @param wearPerBlock  挖一格磨掉多少耐久（问工具的方块破坏组件）；不磨耐久为 0
     * @param materialValue 材料价值（木 1、石 1.5、铁 10、金 15、钻石 50、下界合金 100；认不出按 {@link #UNKNOWN_MATERIAL_VALUE}）
     * @param extraValue    附魔附加价值
     * @param silkOrFortune 带精准采集或时运
     * @param mending       带经验修补
     * @param kept          调用方预留着的
     */
    public record Candidate(int slot, boolean empty, float speed, boolean drops, int maxDurability, int durabilityLeft,
            int wearPerBlock, double materialValue, double extraValue, boolean silkOrFortune, boolean mending,
            boolean kept) {

        /** 空着的一格：空手就是拿这一格挖。 */
        public static Candidate emptySlot(int slot) {
            return new Candidate(slot, true, 1.0f, false, 0, 0, 0, 0, 0, false, false, false);
        }

        /** 有没有耐久可磨。 */
        public boolean damageable() {
            return maxDurability > 0;
        }

        /** 已经磨到底了：能用也磨不了几下，不当候选。 */
        public boolean wornOut() {
            return damageable() && durabilityLeft <= 0;
        }

        /** 带经验修补、精准采集或时运的珍贵工具再挖这一格就要碎了：留住最后一点耐久等修补，普通工具允许用到碎。 */
        public boolean savingBeforeBreak() {
            return damageable() && wearPerBlock > 0 && (mending || silkOrFortune) && durabilityLeft <= wearPerBlock;
        }
    }

    /**
     * 要挖的这一格。
     *
     * @param hardness         硬度（原版的破坏时间系数）；0 是一下就没
     * @param needsCorrectTool 要够格的工具才掉东西（石头、矿石这类）
     * @param dropSensitive    精准采集、时运会改它的掉落（矿石、玻璃、树叶这类；认不出的模组方块也算）
     */
    public record Block(float hardness, boolean needsCorrectTool, boolean dropSensitive) {}

    /**
     * 结论四态：主手已是合适的、该换哪一格、该腾空手用空手挖、没有够格的（空手挖一格要多久）。
     */
    public sealed interface Decision {
        /** 主手已是合适的：不动。空手最划算而手正空着时同样是它。 */
        record Keep() implements Decision {}

        /** 换到这一格。 */
        record Swap(int slot) implements Decision {}

        /** 空手最划算：把手里的东西收起来，腾空主手再挖。 */
        record BareHand() implements Decision {}

        /** 没有够格的：身上没有一样挖得下来它（要掉落时）的，附上空手挖一格多少刻，现做一把划不划算由调用方算。 */
        record None(int handTicks) implements Decision {}
    }

    /**
     * 挑一样最便宜的。
     *
     * @param slots        背包前 36 格的样子，按格号排；主手那一格也在里面
     * @param selected     主手是快捷栏第几格
     * @param block        要挖的这一格
     * @param expectedBlocks 这一趟预计还要挖几格同样的（估不出给 1）
     * @param wantsDrop    这一趟挖下来的东西要不要：只要路通的挖法给 false，挖不到掉落的候选也能参与
     */
    public static Decision choose(List<Candidate> slots, int selected, Block block, int expectedBlocks,
            boolean wantsDrop) {
        Candidate main = selected >= 0 && selected < slots.size() ? slots.get(selected) : Candidate.emptySlot(selected);
        // 要掉落、又要对的工具才掉的方块：挖不到掉落的候选不算数。
        boolean requiresDrop = wantsDrop && block.needsCorrectTool();
        // 主手带着改掉落的那把、对路且这一格不会挖碎它：握着它的人就是要这个效果，不换走。
        if (block.dropSensitive() && main.silkOrFortune() && !main.wornOut() && !main.savingBeforeBreak()
                && dropsWith(main, block)) {
            return new Decision.Keep();
        }
        List<Candidate> pool = new ArrayList<>();
        for (Candidate candidate : slots) {
            if (candidate.slot() == selected || candidate.empty() || candidate.kept()
                    || candidate.wornOut() || candidate.savingBeforeBreak()) continue;
            if (block.dropSensitive() && candidate.silkOrFortune()) continue;
            if (requiresDrop && !dropsWith(candidate, block)) continue;
            pool.add(candidate);
        }
        Candidate hands = Candidate.emptySlot(selected);
        boolean mainOccupied = !main.empty() && !main.wornOut();
        boolean mainUsable = mainOccupied && !main.savingBeforeBreak() && (!requiresDrop || dropsWith(main, block));
        Trial bareHand = requiresDrop ? null : trial(hands, true, 1, block);
        Trial heldTool = mainUsable ? trial(main, false, 0, block) : null;
        Trial best = better(bareHand, heldTool);
        for (Candidate candidate : pool) best = better(best, trial(candidate, false, 2, block));
        if (best == null) return new Decision.None(ticksPerBlock(block, 1.0f, !block.needsCorrectTool()));
        // 主手拿着的最便宜、或者手正空着而空手最便宜：不动。
        if (heldTool != null && best == heldTool || best.bareHand() && !mainOccupied) return new Decision.Keep();
        // 换手的账：当前手上的方式本来就能满足要求时，这一趟省下的超过换手代价才换；
        // 主手拿着低速工具而背包/快捷栏已有速度翻倍以上的同类型更高阶工具时，采用更合理的升级切换门槛；
        // 主手或空手挖不到掉落、或主手握着即将碎裂的珍贵工具必须换下时，不看省多少直接换。
        Trial baseline = mainOccupied ? heldTool : bareHand;
        if (baseline != null
                && (baseline.cost() - best.cost()) * Math.max(1, expectedBlocks) <= swapThreshold(baseline, best)) {
            return new Decision.Keep();
        }
        return best.bareHand() ? new Decision.BareHand() : new Decision.Swap(best.slot());
    }

    // 换手门槛分层：当主手是可用工具且候选是速度至少翻倍的同类型更高阶工具（如木级升石级/铁级）时，
    // 快捷栏内滚轮切格几乎零耗时、从背包换上也能大幅提速，不再被一刀切的高换手门槛拦住单格升级。
    private static double swapThreshold(Trial baseline, Trial best) {
        if (!best.bareHand() && !baseline.bareHand()
                && baseline.candidate().speed() > 1.0f
                && best.candidate().speed() >= baseline.candidate().speed() * 2.0f) {
            return best.slot() >= 0 && best.slot() < 9 ? HOTBAR_UPGRADE_SWAP_COST : UPGRADE_SWAP_COST;
        }
        return SWAP_COST;
    }

    /**
     * 角色身上此刻没有可用的对路工具时，返回徒手挖这一格要多少刻；已有可用的对路工具时返回空。
     * 清障、开路不要掉落时 choose 会退回空手而不报 None，现做工具靠这一问识别"其实缺一把对路工具在徒手硬抠"，
     * 再按徒手刻数与预计格数算现做一把划不划算。
     */
    public static OptionalInt handTicksWithoutTool(List<Candidate> slots, int selected, Block block,
            boolean wantsDrop) {
        boolean requiresDrop = wantsDrop && block.needsCorrectTool();
        for (Candidate candidate : slots) {
            if (candidate.empty() || candidate.wornOut() || candidate.savingBeforeBreak()) continue;
            if (candidate.slot() != selected) {
                if (candidate.kept()) continue;
                if (block.dropSensitive() && candidate.silkOrFortune()) continue;
            }
            // 对路工具挖这一格一定比空手快；这一趟要掉落时还得够格挖出掉落。
            if (candidate.speed() > 1.0f && (!requiresDrop || dropsWith(candidate, block))) {
                return OptionalInt.empty();
            }
        }
        return OptionalInt.of(ticksPerBlock(block, 1.0f, !block.needsCorrectTool()));
    }

    /** 挖一格要多少刻（原版的破坏时间）：硬度 × 30 ÷ 速度（掉东西时），掉不了东西是硬度 × 100 ÷ 速度。一下就没的方块是 0。 */
    public static int ticksPerBlock(Block block, float speed, boolean drops) {
        if (block.hardness() <= 0) return 0;
        double ticks = block.hardness() * (drops ? 30.0 : 100.0) / Math.max(speed, 0.0001f);
        return (int) Math.ceil(ticks);
    }

    /** 一趟比较里的一项候选：拿它挖这一格的每格代价；空手也算一项。priority 越小越少动手。 */
    private record Trial(Candidate candidate, boolean bareHand, int priority, double cost) {
        int slot() {
            return candidate.slot();
        }
    }

    private static Trial trial(Candidate candidate, boolean bareHand, int priority, Block block) {
        return new Trial(candidate, bareHand, priority, costPerBlock(block, candidate));
    }

    // 更便宜的赢；一样便宜时少动手的赢（主手在前、空手其次、背包里的最后）。
    private static Trial better(Trial current, Trial candidate) {
        if (candidate == null) return current;
        if (current == null) return candidate;
        if (candidate.cost() < current.cost() - 1.0e-9) return candidate;
        if (current.cost() < candidate.cost() - 1.0e-9) return current;
        return candidate.priority() < current.priority() ? candidate : current;
    }

    // 挖这一格要多少成本：磨掉的耐久按工具的最大耐久折算成整把工具价值的几分之几，加上挖一格的时间。
    private static double costPerBlock(Block block, Candidate candidate) {
        double wear = 0;
        if (candidate.damageable() && candidate.maxDurability() > 0 && candidate.wearPerBlock() > 0) {
            wear = (double) candidate.wearPerBlock() / candidate.maxDurability()
                    * (candidate.materialValue() + candidate.extraValue())
                    * (candidate.mending() ? MENDING_DISCOUNT : 1.0);
        }
        double time = ticksPerBlock(block, candidate.speed(), dropsWith(candidate, block)) * TIME_PRICE_PER_TICK;
        return wear + time;
    }

    // 拿它挖这一格掉不掉东西：方块本来就不要对的工具时，什么都能挖下来。
    private static boolean dropsWith(Candidate candidate, Block block) {
        return !block.needsCorrectTool() || candidate.drops();
    }
}
