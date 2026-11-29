// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.construction;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Predicate;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.Property;
import org.maiwithu.maicraft.game.interaction.InteractionConfirmation;
import org.maiwithu.maicraft.game.player.BackpackStack;
import org.maiwithu.maicraft.game.player.BackpackView;
import org.maiwithu.maicraft.game.player.PlayerContext;

/**
 * 放置确认：点下去之后看主格、顺带生成的另一半（门上半、床头）和身上的耗材一起变没变。
 * 服务端对这次右键的确认到了才下"没生效"的结论；这一下有进展（双层半砖先放下第一片）也算生效，
 * 整格放好没有由施工任务接着判断。耗材没扣就继续等同一单，不再点第二下。
 */
public final class PlacementConfirmation implements InteractionConfirmation {

    private final PlannedCell cell;
    private final BlockState predicted;
    private final List<PlacementPrediction.GeneratedCell> generated;
    private final Map<BlockPos, BlockState> before;
    private final String itemId;
    private final int materialBefore;

    /**
     * @param cell           要放的格
     * @param before         出手前主格与另一半的状态
     * @param predicted      原版预测这一下放成什么；预测不出时传 null
     * @param materialBefore 出手前身上这种物品几件；创造模式或读不到传 -1，不看耗材
     */
    public PlacementConfirmation(PlannedCell cell, Map<BlockPos, BlockState> before, BlockState predicted, int materialBefore) {
        this.cell = cell;
        this.predicted = predicted;
        this.before = Map.copyOf(before);
        this.materialBefore = materialBefore;
        this.itemId = BuiltInRegistries.ITEM.getKey(cell.item()).toString();
        // 门的铰链这类由原版落法决定的属性按预测来，蓝图默认值不是作者点名要的，右铰链不能被判成错。
        BlockState basis = predicted != null ? predicted : cell.state();
        generated = PlacementPrediction.generatedBy(cell.pos(), basis);
    }

    @Override public boolean requiresBlockAcknowledgement() {
        return true;
    }

    @Override public BlockPos effectCell() {
        return cell.pos();
    }

    /**
     * 如实区分目标落点格“未落地”与“已落地但朝向/状态与预期不符”，并报出落点格坐标与实际方块状态，
     * 不出现 Block{...} 原始对象串，避免上层把支撑格当成落点格或把错朝向误判成没点生效。
     */
    @Override public String describeScene(Function<BlockPos, BlockState> states) {
        BlockPos pos = cell.pos();
        BlockState live = states == null ? null : states.apply(pos);
        if (live == null) {
            return "落点格 " + pos.toShortString() + " 未加载";
        }
        BlockState old = before.get(pos);
        if (live.equals(old)) {
            return "落点格 " + pos.toShortString() + " 未落地（仍为 " + describeState(live) + "）";
        }
        boolean mainOk = PlacementPrediction.complete(cell, live) || PlacementPrediction.isProgress(cell, old, live);
        List<PlacementPrediction.GeneratedCell> effects = effectsOf(live);
        if (!effects.isEmpty() && predicted != null) {
            mainOk &= sameBlockAndHalf(live, predicted);
        }
        if (mainOk) {
            for (var effect : effects) {
                BlockState now = states.apply(effect.pos());
                if (now == null) {
                    return "落点格 " + pos.toShortString() + " 现为 " + describeState(live)
                            + "，关联格 " + effect.pos().toShortString() + " 未加载";
                }
                if (!samePlacement(now, effect.expected())) {
                    return "落点格 " + pos.toShortString() + " 现为 " + describeState(live)
                            + "，但关联格 " + effect.pos().toShortString() + " 实际为 " + describeState(now)
                            + "（预期 " + describeState(effect.expected()) + "）";
                }
            }
            return "落点格 " + pos.toShortString() + " 现为 " + describeState(live);
        }
        if (live.getBlock() == cell.state().getBlock()) {
            return "落点格 " + pos.toShortString() + " 已落地但朝向或状态与预期不符（预期 "
                    + describeExpected(cell) + "，实际 " + describeState(live) + "）";
        }
        return "落点格 " + pos.toShortString() + " 已落地但变成了其他方块（预期 "
                + describeExpected(cell) + "，实际 " + describeState(live) + "）";
    }

    // 用方块注册 ID 与关键摆放属性（朝向、上下半、轴向等）表达现场状态，不泄漏 Block{...} 原始串。
    static String describeState(BlockState state) {
        if (state == null) return "未加载";
        String id = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
        List<String> props = new ArrayList<>();
        for (Property<?> property : state.getProperties()) {
            if (placementProperty(property)) {
                props.add(property.getName() + "=" + valueName(state, property));
            }
        }
        return props.isEmpty() ? id : id + "[" + String.join(",", props) + "]";
    }

    private static String describeExpected(PlannedCell cell) {
        BlockState desired = cell.state();
        String id = BuiltInRegistries.BLOCK.getKey(desired.getBlock()).toString();
        List<String> props = new ArrayList<>();
        if (!cell.required().isEmpty()) {
            for (Property<?> property : desired.getProperties()) {
                if (cell.required().contains(property.getName())) {
                    props.add(property.getName() + "=" + valueName(desired, property));
                }
            }
        } else {
            for (Property<?> property : desired.getProperties()) {
                if (placementProperty(property)) {
                    props.add(property.getName() + "=" + valueName(desired, property));
                }
            }
        }
        return props.isEmpty() ? id : id + "[" + String.join(",", props) + "]";
    }

    private static <T extends Comparable<T>> String valueName(BlockState state, Property<T> property) {
        return property.getName(state.getValue(property));
    }

    @Override public Verdict observe(PlayerContext context) {
        return withMaterial(context, observe(pos -> context.gameLevel().isLoaded(pos), pos -> context.gameLevel().getBlockState(pos), false));
    }

    @Override public Verdict observeAcknowledged(PlayerContext context) {
        return withMaterial(context, observe(pos -> context.gameLevel().isLoaded(pos), pos -> context.gameLevel().getBlockState(pos), true));
    }

    /** 顺带生成的另一半在哪。 */
    public List<PlacementPrediction.GeneratedCell> generated() {
        return generated;
    }

    /**
     * 只看世界：相关格没加载就等；全都和出手前一样，服务端确认到了就是没生效，没到就再等；
     * 主格放好或有进展、另一半也对上就是生效；变成别的样子是出乎预料。
     *
     * <p>作者没点名的朝向、铰链按原版落法接受：人走到跟前转了身、点的位置偏了一点，门朝向和铰链就和
     * 出手前试算的不一样，这仍是放好了。两格方块的主格只核对方块种类和上下半（门下半、床脚），
     * 另一半按主格此刻的样子去找、去比。
     */
    public Verdict observe(Predicate<BlockPos> loaded, Function<BlockPos, BlockState> states, boolean acknowledged) {
        if (!loaded.test(cell.pos())) return Verdict.PENDING;
        BlockState old = before.get(cell.pos());
        BlockState live = states.apply(cell.pos());
        List<PlacementPrediction.GeneratedCell> effects = effectsOf(live);
        if (effects.stream().anyMatch(effect -> !loaded.test(effect.pos()))) return Verdict.PENDING;
        boolean unchanged = live.equals(old);
        boolean complete = PlacementPrediction.complete(cell, live) || PlacementPrediction.isProgress(cell, old, live);
        if (!effects.isEmpty() && predicted != null) complete &= sameBlockAndHalf(live, predicted);
        boolean diverged = !complete && !unchanged;
        for (var effect : effects) {
            BlockState was = before.get(effect.pos());
            BlockState now = states.apply(effect.pos());
            boolean matches = samePlacement(now, effect.expected());
            // 床头落到了试算以外的方向时出手前没记那一格：原版只往能放进去的格里放床头，还能放进去就当没动过。
            boolean untouched = was == null ? now.canBeReplaced() : now.equals(was);
            complete &= matches;
            unchanged &= untouched;
            diverged |= !matches && !untouched;
        }
        if (unchanged) return acknowledged ? Verdict.NOT_APPLIED : Verdict.PENDING;
        if (complete) return Verdict.APPLIED;
        // 门的上半可能晚一刻才同步：它还没变时继续等，不因为确认号到了就判错。
        return diverged ? Verdict.DIVERGED : Verdict.PENDING;
    }

    // 另一半该在哪、该是什么样：主格已经落成同一种方块时按它此刻的朝向与铰链推（床头跟着床脚朝向走），
    // 主格还没变就按出手前的试算。
    private List<PlacementPrediction.GeneratedCell> effectsOf(BlockState live) {
        BlockState basis = predicted != null ? predicted : cell.state();
        if (live.getBlock() != basis.getBlock()) return generated;
        List<PlacementPrediction.GeneratedCell> fromLive = PlacementPrediction.generatedBy(cell.pos(), live);
        return fromLive.isEmpty() ? generated : fromLive;
    }

    /** 加上耗材这一证据：方块变了但一件都没扣就继续等；扣了却说没生效也要等同一单，不换角度再点。 */
    public Verdict withMaterial(Verdict world, int carriedNow) {
        if (materialBefore < 0) return world;
        int consumed = materialBefore - carriedNow;
        if (world == Verdict.NOT_APPLIED && consumed > 0) return Verdict.PENDING;
        if (world == Verdict.APPLIED && consumed == 0) return Verdict.PENDING;
        return world;
    }

    private Verdict withMaterial(PlayerContext context, Verdict world) {
        if (materialBefore < 0 || context.backpack() == null) return world;
        return withMaterial(world, carried(context.backpack(), itemId));
    }

    /** 身上这种物品一共几件。 */
    public static int carried(BackpackView backpack, String itemId) {
        int total = 0;
        for (BackpackStack stack : backpack.stacks()) {
            if (stack.itemId().equals(itemId)) total += stack.count();
        }
        return total;
    }

    /** 同一种方块，而且与摆放有关的属性（朝向、半、铰链、部位）一致；开关、含水这类运行态不比。 */
    static boolean samePlacement(BlockState live, BlockState expected) {
        if (live.getBlock() != expected.getBlock()) return false;
        for (Property<?> property : expected.getProperties()) {
            if (!placementProperty(property)) continue;
            if (!live.hasProperty(property) || !live.getValue(property).equals(expected.getValue(property))) return false;
        }
        return true;
    }

    /**
     * 两格方块的主格对不对：同一种方块，上下半（门的下半、床脚）一致。朝向、铰链由原版按人站的方向和点的位置定，
     * 作者点名了才算数，那由放好没有的核对管，这里不再拿出手前的试算去比。
     */
    static boolean sameBlockAndHalf(BlockState live, BlockState expected) {
        if (live.getBlock() != expected.getBlock()) return false;
        for (Property<?> property : List.of(BlockStateProperties.DOUBLE_BLOCK_HALF, BlockStateProperties.BED_PART)) {
            if (!expected.hasProperty(property)) continue;
            if (!live.hasProperty(property) || !live.getValue(property).equals(expected.getValue(property))) return false;
        }
        return true;
    }

    private static boolean placementProperty(Property<?> property) {
        return switch (property.getName()) {
            case "facing", "half", "hinge", "part", "axis", "type", "face", "rotation", "shape", "attached", "hanging" -> true;
            default -> false;
        };
    }

    /** 给结果看的现场：预测、出手前与现在每一格的样子。 */
    public Map<String, String> scene(Predicate<BlockPos> loaded, Function<BlockPos, BlockState> states) {
        Map<String, String> out = new LinkedHashMap<>();
        out.put("predicted", predicted == null ? "未预测" : predicted.toString());
        out.put(cell.pos().toShortString(), before.get(cell.pos()) + " → " + (loaded.test(cell.pos()) ? states.apply(cell.pos()).toString() : "未加载"));
        for (var effect : generated) {
            out.put(effect.pos().toShortString(), before.get(effect.pos()) + " → " + (loaded.test(effect.pos()) ? states.apply(effect.pos()).toString() : "未加载"));
        }
        return out;
    }
}
