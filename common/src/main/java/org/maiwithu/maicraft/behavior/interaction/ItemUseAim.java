// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.interaction;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;

/**
 * 用东西的手势：手上拿的东西决定点哪一格、效果落在哪一格、怎样算生效。
 *
 * <p>纯函数：所有世界事实都由调用方读好传进来（目标格的样子、目标周围的邻居、脚下的位置），
 * 这里只做计算，不碰游戏对象。右键会先交给准星下的方块，方块自己有右键行为（箱子、门、工作台）
 * 时手上的东西轮不上，所以倒流体、点火挑支撑面时避开这类方块，实在没有别的面可选才用它，
 * 由调用方潜行后再点。
 */
public final class ItemUseAim {

    /** 手上拿的东西归成的手势。 */
    public enum Gesture {
        /** 空手：对目标本身用。 */
        EMPTY_HAND,
        /** 空桶：从流体源格舀。 */
        SCOOP,
        /** 满桶：把流体倒出去。 */
        POUR,
        /** 打火石、火焰弹：点火。 */
        IGNITE,
        /** 锄、锹：耕地、压土径；原版要求目标上方是空气。 */
        TRANSFORM_TOOL,
        /** 斧：去皮、刮铜、去蜡；原版不看目标上方压着什么。 */
        STRIP_TOOL,
        /** 刷子：对可疑的沙子、沙砾按住刷完。 */
        BRUSH,
        /** 其他对东西用的物品：骨粉、染料、剪刀、拴绳、鞍、给牛挤奶的桶……对目标本身用。 */
        USE_TARGET,
        /** 放船这类：效果靠物品自己的使用行为生效（船沿视线按流体的规则找落点），点中的方块不参与。 */
        OWN_USE,
        /** 没有自然结束、要凭时机松手的物品：本能力不接，计划阶段就拒绝。 */
        UNSUPPORTED
    }

    /** 点中的目标格是什么样子，由调用方读世界得到。 */
    public enum CellNature {
        /** 空气，或草、水这类可以被直接替换的格子。 */
        AIR_OR_REPLACEABLE,
        /** 实心方块。 */
        SOLID,
        /** 流体源格。 */
        FLUID_SOURCE,
        /** 流动的流体。 */
        FLUID_FLOWING
    }

    /** 怎样算这次使用生效；确认由交互动作按它核对。 */
    public enum Confirmation {
        /** 服务端确认生效，或者目标变了、打开了界面、骑了上去：空手与大多数物品用这条。 */
        TARGET_OR_HAND_CHANGES,
        /** 手上变成满桶：舀到了源格。 */
        HAND_BECOMES_FULL_BUCKET,
        /** 手上变回空桶，落格出现流体或流体反应的产物（黑曜石、圆石、石头）：倒出去了。 */
        HAND_EMPTIES_OR_FLUID_APPEARS,
        /** 二十刻内落格出现过火，或火变成了下界传送门：火可能自己熄灭，出现过就算点着。 */
        FIRE_APPEARS,
        /** 目标方块变成预期的新样子：耕地、土径、去皮的木头、点着的样子。 */
        BLOCK_TURNS_INTO,
        /** 放出去的东西落在被指的水面或地面：方块不变、不开界面，手上少了一个就算放成了。 */
        OWN_USE_TAKES_EFFECT
    }

    /**
     * 一份瞄准决定：点哪一格、效果落在哪一格、应点哪一面、怎样算生效。
     * 效果格是被点面外面那一格（倒流体、点火时流体和火落在那里）；
     * 与目标同格时说明效果就发生在目标本身。
     *
     * @param clickCell    右键点中的格子
     * @param effectCell   效果实际落下的格子
     * @param clickFace    必须命中的方块面（与 {@code effectCell} 保持一致）；不限定点击面时为 null
     * @param confirmation 怎样算生效
     * @param describe     给日志与结果用的一句话，说明为什么点这里
     */
    public record Aim(BlockPos clickCell, BlockPos effectCell, Direction clickFace,
                      Confirmation confirmation, String describe) {
        public Aim {
            Objects.requireNonNull(clickCell, "clickCell");
            Objects.requireNonNull(effectCell, "effectCell");
            Objects.requireNonNull(confirmation, "confirmation");
            Objects.requireNonNull(describe, "describe");
        }

        /** 不限定点击面时的兼容构造。 */
        public Aim(BlockPos clickCell, BlockPos effectCell, Confirmation confirmation, String describe) {
            this(clickCell, effectCell, null, confirmation, describe);
        }
    }

    /**
     * 瞄准时要问的周围事实，调用方在动手前读好。
     *
     * @param feet                     角色脚下的格子；用来猜目标朝向角色的面，效果格正是自己站的地方时写进说明
     * @param solidNeighbors           目标的六个邻居里哪些是实心方块（可当支撑面）
     * @param rightClickableNeighbors  邻居里哪些自己有右键行为（箱子、门、工作台），点它会先触发方块的行为
     * @param above                    目标正上方那一格：空着，还是压着什么；锄和锹要求上方敞开
     * @param ignitesItself            目标本身是不是能点着的方块（TNT、未点燃的营火/蜡烛/蜡烛蛋糕），点它本身就生效
     * @param alreadyLit               目标本身是不是已经点着的营火、蜡烛或蜡烛蛋糕（无需再点，且绝不落回往旁边空气点火）
     * @param acceptsFluidDirectly     目标本身是不是能直接通过方块右键接收流体的方块（例如工作盆、炼药锅），
     *                                 为真时持流体桶直接右键目标方块本体，严禁往外侧邻格泼水
     */
    public record Around(BlockPos feet, Set<Direction> solidNeighbors,
                         Set<Direction> rightClickableNeighbors, AboveCell above,
                         boolean ignitesItself, boolean alreadyLit, boolean acceptsFluidDirectly) {
        public Around {
            Objects.requireNonNull(feet, "feet");
            Objects.requireNonNull(above, "above");
            solidNeighbors = Set.copyOf(solidNeighbors);
            rightClickableNeighbors = Set.copyOf(rightClickableNeighbors);
        }

        /** 不指定已点燃与直倒流体标记时的兼容构造。 */
        public Around(BlockPos feet, Set<Direction> solidNeighbors,
                      Set<Direction> rightClickableNeighbors, AboveCell above, boolean ignitesItself) {
            this(feet, solidNeighbors, rightClickableNeighbors, above, ignitesItself, false, false);
        }

        /** 不指定直倒流体标记时的兼容构造（默认不直接接收流体）。 */
        public Around(BlockPos feet, Set<Direction> solidNeighbors,
                      Set<Direction> rightClickableNeighbors, AboveCell above,
                      boolean ignitesItself, boolean alreadyLit) {
            this(feet, solidNeighbors, rightClickableNeighbors, above, ignitesItself, alreadyLit, false);
        }

        /** 目标正上方是不是空气。 */
        public boolean aboveOpen() {
            return above.open();
        }
    }

    /**
     * 目标正上方那一格，由调用方读世界得到。
     *
     * @param blockId           压在上面的方块 ID；上方是空气时为 null
     * @param wildPlantOneHit   压着的是不是一下就能打掉的野生草木（短草、蕨、花、蘑菇）：玩家锄草地前顺手拨掉的那种
     */
    public record AboveCell(String blockId, boolean wildPlantOneHit) {

        /** 上方是空气。 */
        public static final AboveCell OPEN = new AboveCell(null, false);

        public boolean open() {
            return blockId == null;
        }
    }

    // 没有自然结束、要凭玩家自己挑时机松手才结束的物品：拉弓瞄准、举盾格挡、望远镜看清、钓竿等咬钩
    // 都没有"用一下就完"的结束时刻。全仓只认这一批；手势归为不支持，需要它们的能力按各自的专门方式接。
    private static final Set<String> ENDS_ONLY_WHEN_RELEASED = Set.of(
            "minecraft:bow", "minecraft:crossbow", "minecraft:trident",
            "minecraft:shield", "minecraft:spyglass", "minecraft:fishing_rod");

    private ItemUseAim() {}

    /** 手上的这件东西是不是右键没有自然结束、要凭时机松手才结束的物品（弓、弩、三叉戟、盾、望远镜、钓鱼竿）。 */
    public static boolean endsOnlyWhenReleased(String heldItemId) {
        if (heldItemId == null || heldItemId.isBlank()) return false;
        return ENDS_ONLY_WHEN_RELEASED.contains(heldItemId.toLowerCase(Locale.ROOT));
    }

    /** 按手上的物品 ID 归出手势；空手传 null 或空白。 */
    public static Gesture gestureOf(String heldItemId) {
        if (heldItemId == null || heldItemId.isBlank()) return Gesture.EMPTY_HAND;
        String id = heldItemId.toLowerCase(Locale.ROOT);
        if (endsOnlyWhenReleased(heldItemId)) return Gesture.UNSUPPORTED;
        if (id.endsWith(":bucket")) return Gesture.SCOOP;
        if (id.endsWith("_bucket")) return Gesture.POUR;
        if (id.endsWith(":flint_and_steel") || id.endsWith(":fire_charge")) return Gesture.IGNITE;
        if (id.endsWith("_hoe") || id.endsWith("_shovel")) return Gesture.TRANSFORM_TOOL;
        if (id.endsWith("_axe")) return Gesture.STRIP_TOOL;
        if (id.endsWith(":brush")) return Gesture.BRUSH;
        // 船与竹筏（含运输船）：原版里它们没有"点中方块"的用法，放下去靠物品自己的使用行为，
        // 沿视线按流体的规则找落点；所以放船走的是"使用手里物品"，不是右键水那一格。
        if (id.endsWith("_boat") || id.endsWith("_raft")) return Gesture.OWN_USE;
        return Gesture.USE_TARGET;
    }

    /**
     * 空桶点到流动的流体时不算失败：改舀附近同种的源格。
     * 调用方按这个回答先查附近有没有源格，查到了用 {@link #scoop} 对它瞄准。
     */
    public static boolean needsSourceSearch(Gesture gesture, CellNature nature) {
        return gesture == Gesture.SCOOP && nature == CellNature.FLUID_FLOWING;
    }

    /**
     * 主手用这件东西右键方块时，副手拿着盾牌要不要自动按住潜行再点：
     * 原版只有斧头（去皮、刮铜、去蜡）在主手非潜行且副手拿盾时把右键让给举盾，锹、锄与普通物品都不受副手盾影响；
     * 只在持斧且副手持盾时按住潜行，不把普通开箱、开门、按按钮改成潜行。
     */
    public static boolean sneaksPastOffhandShield(Gesture gesture, boolean shieldInOffhand) {
        return gesture == Gesture.STRIP_TOOL && shieldInOffhand;
    }

    /** 对一个确定的源格舀：射线只认源格，点到流动的格子不算数。 */
    public static Aim scoop(BlockPos source) {
        return new Aim(source, source, Confirmation.HAND_BECOMES_FULL_BUCKET, "舀流体源格 " + source.toShortString());
    }

    /** 按手势和目标格的样子给出瞄准决定；给不出时为空，调用方换站位或换目标。
     *
     * <p>给不出有了几类原因：空桶对着的既不是源格也不需要找源格；锄和锹要的上方敞开不满足；
     * 倒流体、点火对着空气或流体、旁边又没有实心方块当支撑面。效果格正是自己站的地方不算给不出：
     * 往脚下倒水、往脚下倒岩浆都是玩家本来就会做的事，照给瞄准、说明里写清，由 LLM 自己担后果
     * （预测会失败不是拒绝原生操作的理由："岩浆会流到脚下就不能放"这类预测门只会多绕一轮、让小模型以为 MCP 坏了）。
     */
    public static Optional<Aim> aim(Gesture gesture, BlockPos target, CellNature nature, Around around) {
        return aim(gesture, target, nature, around, null);
    }

    /**
     * 同上，点名了点目标的哪一面：倒流体、点火落在这一面外面那一格（"对草地顶面倒水"就倒在草地上面），
     * 不再按朝向角色的那一面猜；没点名为 null。
     */
    public static Optional<Aim> aim(Gesture gesture, BlockPos target, CellNature nature, Around around, Direction face) {
        return switch (gesture) {
            // 刷子点目标本身，按住直到刷完；做成以那一格变回普通方块为准。
            case EMPTY_HAND, USE_TARGET ->
                Optional.of(new Aim(target, target, face, Confirmation.TARGET_OR_HAND_CHANGES, "对目标本身用"));
            // 放船这类点不进方块：朝目标的方向使用手里物品，放出去的落点由物品自己按射线找。
            case OWN_USE -> Optional.of(new Aim(target, target, Confirmation.OWN_USE_TAKES_EFFECT,
                    "朝目标的方向使用手里的东西，放出的东西由物品自己找落点"));
            case BRUSH ->
                Optional.of(new Aim(target, target, Confirmation.BLOCK_TURNS_INTO, "点目标本身，按住直到刷完"));
            case SCOOP -> aimScoop(nature, target);
            // 可直接通过方块右键接收流体的方块（工作盆、炼药锅等）：直接点目标方块本体并等主手或方块变化，不往外侧邻格泼水。
            case POUR -> around.acceptsFluidDirectly()
                    ? Optional.of(new Aim(target, target, face, Confirmation.TARGET_OR_HAND_CHANGES,
                            "对可直倒流体的目标方块本身倒流体"))
                    : aimEffect(gesture, target, nature, around, Confirmation.HAND_EMPTIES_OR_FLUID_APPEARS, face);
            // 本身是营火、蜡烛且已经点着时不再点，避免落回往旁边空气格乱点火；
            // 未点燃的营火、蜡烛、蜡烛蛋糕与 TNT 点着后是目标方块状态本身发生变化，不是生成明火方块，用 BLOCK_TURNS_INTO 确认。
            case IGNITE -> around.alreadyLit() ? Optional.empty()
                    : around.ignitesItself()
                            ? Optional.of(new Aim(target, target, null, Confirmation.BLOCK_TURNS_INTO, "点着目标本身"))
                            : aimEffect(gesture, target, nature, around, Confirmation.FIRE_APPEARS, face);
            case TRANSFORM_TOOL -> aimTransform(target, nature, around);
            case STRIP_TOOL -> aimStrip(target, nature);
            case UNSUPPORTED -> Optional.empty();
        };
    }

    // 空桶：只认源格；点到流动的格子由调用方先找源格，这里不猜。
    private static Optional<Aim> aimScoop(CellNature nature, BlockPos target) {
        if (nature == CellNature.FLUID_SOURCE) return Optional.of(scoop(target));
        return Optional.empty();
    }

    /**
     * 锄、锹被上方挡住时，先打掉哪一格：目标是实心方块、上方压着一下就能打掉的野生草木，就先打掉它再锄，
     * 玩家锄草地前也是先把草拨掉；上方空着、压着别的东西、目标本身不是实心、或不是这类工具，给空。
     */
    public static Optional<BlockPos> clearFirst(Gesture gesture, BlockPos target, CellNature nature, Around around) {
        if (gesture != Gesture.TRANSFORM_TOOL || nature != CellNature.SOLID) return Optional.empty();
        return around.above().wildPlantOneHit() ? Optional.of(target.above()) : Optional.empty();
    }

    /**
     * 锄、锹用不上的原因，分开说：目标本身不是实心方块，或者上面压着什么（说出是什么）。
     * 说明跟在目标的描述后面，例如"上面压着 minecraft:snow，锄、锹用不上"。
     */
    public static String whyTransformBlocked(CellNature nature, AboveCell above) {
        if (nature != CellNature.SOLID) return "不是实心方块，锄、锹用不上";
        if (above.open()) return "锄、锹用不上";
        return "上面压着 " + above.blockId() + "，锄、锹用不上";
    }

    // 锄、锹：只点侧面或顶面（不点底面），目标上方必须是空气，和原版耕地、压土径一样；效果是目标自己变样子。
    private static Optional<Aim> aimTransform(BlockPos target, CellNature nature, Around around) {
        if (nature != CellNature.SOLID || !around.aboveOpen()) return Optional.empty();
        return Optional.of(new Aim(target, target, Confirmation.BLOCK_TURNS_INTO,
                "点目标的侧面或顶面，让它变成耕地或土径"));
    }

    // 斧：原版去皮、刮铜、去蜡只看点中的方块，上面压着东西也照样用（原木上叠着原木照样能削）；只要目标是实心方块。
    private static Optional<Aim> aimStrip(BlockPos target, CellNature nature) {
        if (nature != CellNature.SOLID) return Optional.empty();
        return Optional.of(new Aim(target, target, Confirmation.BLOCK_TURNS_INTO,
                "点目标的侧面或顶面，让它去皮、刮掉铜锈或去掉蜡"));
    }

    /**
     * 倒流体与点火：效果落在被点面外面那一格。
     * 目标是空气或可替换的格子时，点它旁边方块的支撑面；目标是实心方块时，
     * 点它朝向角色的面，效果落在那个面外面的格子。效果格正是自己站的地方时照样给，说明里写清。
     */
    private static Optional<Aim> aimEffect(Gesture gesture, BlockPos target, CellNature nature,
            Around around, Confirmation confirmation, Direction face) {
        String doing = gesture == Gesture.POUR ? "倒" : "点火";
        if (nature == CellNature.AIR_OR_REPLACEABLE) {
            return supportDirection(target, around)
                    .map(dir -> {
                        BlockPos support = target.relative(dir);
                        // 点击支撑格朝向目标空气格的那一面，确保火或流体精准落在 target 而不是支撑格的其他面外。
                        return new Aim(support, target, dir.getOpposite(), confirmation,
                                "点 " + support.toShortString() + " 朝向目标的支撑面，把" + doing + "到 " + target.toShortString());
                    });
        }
        if (nature != CellNature.SOLID) return Optional.empty();
        // 点名了哪一面就落在那一面外面：没点名时按朝向角色的面确定，并把该面随 Aim 传给交互执行层，
        // 避免预测格按东面算、交互却随机点中南面导致确认器盯着错格子超时。
        Direction towardPlayer = effectFace(around.feet(), target, face);
        BlockPos effect = target.relative(towardPlayer);
        // 目标在脚下、点它的顶面，效果就落在自己站的格子里：不拒绝也不替 LLM 挪站位，照倒、照点，说明里写清落在自己身上。
        // 往脚下倒水救火、寻死往脚下倒岩浆都是这条路；真不想淋到自己，LLM 点名别的面或先 travel 一步就行。
        String onSelf = overlapsPlayer(effect, around.feet()) ? "，那一格正是自己站的地方" : "";
        return Optional.of(new Aim(target, effect, towardPlayer, confirmation,
                "点目标朝向角色的面，" + doing + "在面外的 " + effect.toShortString() + onSelf));
    }

    /**
     * 挑一个支撑面所在方向：优先没有右键行为的实心邻居；实在只有箱子、门这类，也用它，
     * 调用方看到说明后潜行再点，免得手里的东西被方块的行为截走。周围没有实心邻居时给不出。
     */
    private static Optional<Direction> supportDirection(BlockPos target, Around around) {
        List<Direction> plain = new ArrayList<>();
        List<Direction> clickable = new ArrayList<>();
        for (Direction direction : Direction.values()) {
            if (!around.solidNeighbors().contains(direction)) continue;
            if (around.rightClickableNeighbors().contains(direction)) clickable.add(direction);
            else plain.add(direction);
        }
        List<Direction> choices = plain.isEmpty() ? clickable : plain;
        if (choices.isEmpty()) return Optional.empty();
        // 挑离脚下最近的方向，让角色不必探出身子去点。
        Direction best = choices.getFirst();
        for (Direction direction : choices) {
            if (distanceSq(target.relative(direction), around.feet())
                    < distanceSq(target.relative(best), around.feet())) {
                best = direction;
            }
        }
        return Optional.of(best);
    }

    // 目标朝向角色那一面：脚下位置到目标的三个轴里，差得最多的那个轴决定面。
    public static Direction effectFace(BlockPos feet, BlockPos target, Direction specified) {
        // 出手前和靠近时都先按点名面；没有点名才选正对该站位的面。
        if (specified != null) return specified;
        int dx = feet.getX() - target.getX();
        int dy = feet.getY() - target.getY();
        int dz = feet.getZ() - target.getZ();
        int ax = Math.abs(dx);
        int ay = Math.abs(dy);
        int az = Math.abs(dz);
        if (ax >= ay && ax >= az) return dx >= 0 ? Direction.EAST : Direction.WEST;
        if (az >= ay) return dz >= 0 ? Direction.SOUTH : Direction.NORTH;
        return dy > 0 ? Direction.UP : Direction.DOWN;
    }

    /** 这一格压着身体（脚下或头顶）：倒流体、点火落在这里会淋到、烧到自己，结果里要写明。 */
    public static boolean overlapsPlayer(BlockPos cell, BlockPos feet) {
        return cell.equals(feet) || cell.equals(feet.above());
    }

    private static long distanceSq(BlockPos a, BlockPos b) {
        long dx = a.getX() - b.getX();
        long dy = a.getY() - b.getY();
        long dz = a.getZ() - b.getZ();
        return dx * dx + dy * dy + dz * dz;
    }
}
