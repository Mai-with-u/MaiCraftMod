// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.farmersdelight;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.AABB;

import org.maiwithu.maicraft.ability.machine.spi.ExchangePoint;
import org.maiwithu.maicraft.ability.machine.spi.FeedPlan;
import org.maiwithu.maicraft.ability.machine.spi.MachineFeeding;
import org.maiwithu.maicraft.compat.MachineCatalogEntry;
import org.maiwithu.maicraft.ability.machine.spi.MachineRole;
import org.maiwithu.maicraft.ability.machine.spi.MachineState;
import org.maiwithu.maicraft.ability.machine.spi.MachineType;
import org.maiwithu.maicraft.behavior.acquire.spi.ItemRequest;
import org.maiwithu.maicraft.behavior.acquire.spi.WantedItem;
import org.maiwithu.maicraft.behavior.approach.ApproachTarget;
import org.maiwithu.maicraft.behavior.inventory.containers.MenuFeed;
import org.maiwithu.maicraft.behavior.interaction.HandThenClick;
import org.maiwithu.maicraft.behavior.interaction.StepsInOrder;
import org.maiwithu.maicraft.behavior.menu.client.ClientMenuOpening;
import org.maiwithu.maicraft.behavior.menu.take.MenuOutputLook;
import org.maiwithu.maicraft.behavior.spi.PlayerServices;
import org.maiwithu.maicraft.behavior.recipe.ShownRecipe;
import org.maiwithu.maicraft.compat.MachineKind;
import org.maiwithu.maicraft.game.interaction.InteractionConfirmation;
import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.task.Action;

/**
 * 农夫乐事的炊具：厨锅、灶台与煎锅。三样都放在热上做营火配方，做完了灶台与煎锅把产物
 * 掉在旁边地上（掉落区），厨锅把餐留在界面里。投料各有各的做法：厨锅点开界面搬进格子；
 * 灶台先点着（打火石或火焰弹），再把食物一份一份放上顶面；煎锅手持食材右键，锅里同时
 * 只有一份，锅里还有料时先空手取回再放。点火具不在身上时投料先去拿，拿不到按缺东西收场。
 */
final class FarmersDelightMachineType implements MachineType, MachineFeeding {

    /** 点灶台的两样火种。类别：游戏事实（AbstractStoveBlock.tryToIgnite 只认打火石与火焰弹）。 */
    private static final String FLINT_AND_STEEL = "minecraft:flint_and_steel";
    private static final String FIRE_CHARGE = "minecraft:fire_charge";

    /** 三种炊具投料、读数、产物各不相同的地方。 */
    private enum Cookware { POT, STOVE, SKILLET }

    private final MachineCatalogEntry kind;
    private final FarmersDelightCompat compat;
    private final FarmersDelightReads reads;
    private final PlayerServices services;
    private final Cookware cookware;
    /** 登记时就定下的公共信息：编号、名字、模组、角色、认领哪些方块；认方块与取世界由它回答。 */
    private final MachineKind machineKind;

    FarmersDelightMachineType(MachineCatalogEntry kind, FarmersDelightCompat compat,
            FarmersDelightReads reads, PlayerServices services) {
        this.kind = Objects.requireNonNull(kind, "kind");
        this.compat = Objects.requireNonNull(compat, "compat");
        this.reads = Objects.requireNonNull(reads, "reads");
        this.services = Objects.requireNonNull(services, "services");
        this.machineKind = new MachineKind(kind.id(), kind.name(), FarmersDelightCompat.MOD_ID,
                kind.role(), kind.blocks(), services);
        this.cookware = switch (kind.id()) {
            case "farmersdelight:cooking_pot" -> Cookware.POT;
            case "farmersdelight:stove" -> Cookware.STOVE;
            case "farmersdelight:skillet" -> Cookware.SKILLET;
            default -> throw new IllegalArgumentException("不认识的农夫乐事机器：" + kind.id());
        };
    }

    @Override public String id() { return machineKind.id(); }

    @Override public String name() { return machineKind.name(); }

    @Override public String modId() { return machineKind.modId(); }

    @Override public MachineRole role() { return machineKind.role(); }

    @Override public boolean covers(BlockState state) {
        return machineKind.covers(state);
    }

    // 进出口：厨锅上方自动进食材、下方抽成品（漏斗的接法）；灶台顶面放食物、产物弹到上面一格；
    // 煎锅手持右键投料，产物朝朝向顺时针那一格弹出。
    @Override public List<ExchangePoint> exchangePoints(BlockState state, BlockPos at) {
        return switch (cookware) {
            case POT -> List.of(
                    new ExchangePoint(at, Direction.UP, ExchangePoint.Medium.ITEM, ExchangePoint.Flow.INPUT,
                            "上方能自动把食材送进锅的食材格（漏斗、传送带）；角色自己投料点开界面放"),
                    new ExchangePoint(at, Direction.DOWN, ExchangePoint.Medium.ITEM, ExchangePoint.Flow.OUTPUT,
                            "下方能抽出做好的餐与收回空碗（漏斗）；角色自己取餐点开界面，或拿配对的碗右键盛一份"));
            case STOVE -> List.of(new ExchangePoint(at, Direction.UP, ExchangePoint.Medium.ITEM,
                    ExchangePoint.Flow.BOTH,
                    "顶面手持右键放食物，一次一份、最多六份；烤好的产物弹到上方一格，捡起来收；漏斗也能从上方与侧面进出"));
            case SKILLET -> List.of(
                    new ExchangePoint(at, null, ExchangePoint.Medium.ITEM, ExchangePoint.Flow.INPUT,
                            "手持食材右键投料，锅里同时只有一份；锅里还有料时游戏会拒绝"),
                    new ExchangePoint(at, outputSide(state), ExchangePoint.Medium.ITEM, ExchangePoint.Flow.OUTPUT,
                            "煎好的产物朝朝向顺时针方向那一格弹出（掉落物），走过去捡"));
        };
    }

    // 煎锅产物弹出的那一面：朝向顺时针；方块状态里读不到朝向时不算这一面。
    private Direction outputSide(BlockState state) {
        return state.hasProperty(BlockStateProperties.HORIZONTAL_FACING)
                ? state.getValue(BlockStateProperties.HORIZONTAL_FACING).getClockWise()
                : null;
    }

    // 运行状态：灶台只看点没点着；煎锅有料有热才算在煮，进度只在它内部，不开界面读不到；
    // 厨锅的供热照旧，有没有煮要看界面里的进度条。
    @Override public MachineState state(BlockPos at) {
        Level level = machineKind.level();
        if (level == null) return MachineState.unknown("角色现在不在世界里，读不到" + kind.name());
        return switch (cookware) {
            case POT -> potState(level, at);
            case STOVE -> stoveState(level, at);
            case SKILLET -> skilletState(level, at);
        };
    }

    private MachineState potState(Level level, BlockPos at) {
        Optional<Boolean> heated = compat.potHeated(level, at);
        if (heated.isEmpty()) return MachineState.unknown("这一格读不到厨锅（没加载，或已经不是厨锅）");
        if (heated.get()) {
            return new MachineState(MachineState.Activity.RUNNING, null, null, List.of(),
                    Map.of("heated", "是"), "下方有热源，配好料就会开始煮；有没有煮要看界面里的进度");
        }
        return new MachineState(MachineState.Activity.IDLE, null, null, List.of(),
                Map.of("heated", "否"), "下方没有热源（篝火、炉子、点着的灶台这类），不会开始煮");
    }

    private MachineState stoveState(Level level, BlockPos at) {
        BlockState state = level.getBlockState(at);
        if (!covers(state)) return MachineState.unknown("这一格读不到灶台（没加载，或已经不是灶台）");
        boolean lit = state.hasProperty(BlockStateProperties.LIT) && state.getValue(BlockStateProperties.LIT);
        List<MachineState.Shown> top = compat.stoveTop(level, at).orElse(List.of());
        if (lit) {
            return new MachineState(MachineState.Activity.RUNNING, null, null, top,
                    Map.of("lit", true), "灶台点着了，它自己就是热源；顶面上的食物自己会烤，烤好弹到上面一格");
        }
        return new MachineState(MachineState.Activity.IDLE, null, null, top,
                Map.of("lit", false), "灶台没点着，拿打火石或火焰弹右键点燃后才会烤");
    }

    private MachineState skilletState(Level level, BlockPos at) {
        Optional<Boolean> heated = compat.potHeated(level, at);
        if (heated.isEmpty()) return MachineState.unknown("这一格读不到煎锅（没加载，或已经不是煎锅）");
        List<MachineState.Shown> food = compat.skilletContents(level, at).orElse(List.of());
        Map<String, Object> readings = new HashMap<>();
        readings.put("heated", heated.get() ? "是" : "否");
        int fireAspect = compat.skilletFireAspect(level, at).orElse(0);
        if (fireAspect > 0) readings.put("fire_aspect", fireAspect);
        if (food.isEmpty()) {
            return new MachineState(MachineState.Activity.IDLE, null, null, List.of(), readings,
                    "锅是空的，拿着营火配方认的食材右键放进去；展示的煎锅"
                            + (fireAspect > 0 ? "带火焰附加 " + fireAspect + "，煮得更快" : "没带火焰附加"));
        }
        if (heated.get()) {
            return new MachineState(MachineState.Activity.RUNNING, null, null, food, readings,
                    "在煮：下面有热源、锅里有料；进度只在煎锅内部读不到，烤好会从朝向那一侧掉出来");
        }
        return new MachineState(MachineState.Activity.IDLE, null, null, food, readings,
                "料在锅里但停着：下方没有热源（篝火、点着的灶台这类），煮不了");
    }

    // 厨锅有投料与取餐；灶台与煎锅的产物在掉落区，收产物走捡拾，不答"从出口拿"的问题。
    @Override public Optional<MachineFeeding> feeding() { return Optional.of(this); }

    // 投料：厨锅点开界面；灶台先点着再放顶面；煎锅锅里还有料时先空手取回，再手持食材右键。
    @Override public Optional<Action> feed(BlockPos at, FeedPlan.Entry item, Permissions permissions) {
        return switch (cookware) {
            case POT -> Optional.of(new MenuFeed(services, kind.name(), at, kind.id(), item.item(),
                    item.count(), permissions, null));
            case STOVE -> Optional.of(stoveFeed(at, item.item(), permissions));
            case SKILLET -> Optional.of(skilletFeed(at, item.item(), permissions));
        };
    }

    // 灶台的投料：点着（已经点着就跳过）→ 食材换到主手 → 对准顶面右键放一份。
    private Action stoveFeed(BlockPos at, String food, Permissions permissions) {
        return new StepsInOrder("把 " + food + " 放上灶台", List.of(
                new StepsInOrder.Step("点着灶台", () -> lit(at) ? null : ignite(at, permissions)),
                new StepsInOrder.Step("食材换到主手",
                        () -> holding(food) ? null : services.toMainhand().moveToMainhand(food).orElse(null)),
                new StepsInOrder.Step("右键放上灶台顶面", () -> new HandThenClick(services,
                        "把 " + food + " 放上灶台顶面", ApproachTarget.ofBlockFace(at, Direction.UP),
                        permissions, Optional::empty, () -> stoveTopConfirmation(at, food)))));
    }

    // 点燃灶台：拿火种（没有火种的动作按缺东西失败，投不上去不白放）→ 右键灶台，点着了才算。
    private Action ignite(BlockPos at, Permissions permissions) {
        return new StepsInOrder("点燃灶台", List.of(
                new StepsInOrder.Step("拿打火石或火焰弹", () -> fireToolStep(permissions)),
                new StepsInOrder.Step("右键点燃灶台", () -> {
                    BlockState before = worldState(at);
                    return new HandThenClick(services, "点燃灶台", ApproachTarget.ofBlock(at), permissions,
                            Optional::empty, () -> InteractionConfirmation.blockChanged(at, before));
                })));
    }

    // 手里、身上都没有火种时去拿打火石：拿不到的动作会以缺东西收场，这里是规格登记的拒绝。
    private Action fireToolStep(Permissions permissions) {
        if (holding(FLINT_AND_STEEL) || holding(FIRE_CHARGE)) return null;
        if (services.carriedMatching(WantedItem.ofItem(FLINT_AND_STEEL)) > 0) {
            return services.toMainhand().moveToMainhand(FLINT_AND_STEEL).orElse(null);
        }
        if (services.carriedMatching(WantedItem.ofItem(FIRE_CHARGE)) > 0) {
            return services.toMainhand().moveToMainhand(FIRE_CHARGE).orElse(null);
        }
        return services.needs().actionFor(new ItemRequest(WantedItem.ofItem(FLINT_AND_STEEL), 1,
                "点燃农夫乐事灶台"), permissions);
    }

    // 煎锅的投料：锅里还有料先腾出主手、空手右键取回，再食材换到主手、右键放进煎锅。
    private Action skilletFeed(BlockPos at, String food, Permissions permissions) {
        boolean occupied = !compat.skilletContents(world(), at).orElse(List.of()).isEmpty();
        return new StepsInOrder(occupied
                ? "先空手取回煎锅里的食材，再把 " + food + " 放进煎锅"
                : "把 " + food + " 放进煎锅", List.of(
                new StepsInOrder.Step("腾出锅里的食材",
                        () -> compat.skilletContents(world(), at).orElse(List.of()).isEmpty()
                                ? null : takeBack(at, permissions)),
                new StepsInOrder.Step("食材换到主手",
                        () -> holding(food) ? null : services.toMainhand().moveToMainhand(food).orElse(null)),
                new StepsInOrder.Step("右键放进煎锅", () -> new HandThenClick(services,
                        "把 " + food + " 放进煎锅", ApproachTarget.ofBlock(at), permissions, Optional::empty,
                        () -> context -> compat.skilletContents(world(), at).orElse(List.of()).stream()
                                .anyMatch(shown -> shown.itemId().equals(food))
                                ? InteractionConfirmation.Outcome.APPLIED
                                : InteractionConfirmation.Outcome.PENDING))));
    }

    // 空手取回锅里的食材：先腾空主手（空手右键才取），再对准煎锅右键，锅里的东西没了才算。
    private Action takeBack(BlockPos at, Permissions permissions) {
        return new StepsInOrder("取回煎锅里的食材", List.of(
                new StepsInOrder.Step("腾出主手",
                        () -> mainHandEmpty() ? null : services.toMainhand().emptyMainhand().orElse(null)),
                new StepsInOrder.Step("空手右键煎锅取回", () -> {
                    List<MachineState.Shown> before = compat.skilletContents(world(), at).orElse(List.of());
                    return new HandThenClick(services, "取回煎锅里的 " + describe(before),
                            ApproachTarget.ofBlock(at), permissions, Optional::empty,
                            () -> context -> {
                                List<MachineState.Shown> now = compat.skilletContents(world(), at).orElse(List.of());
                                return now.isEmpty() || !sameAs(now, before)
                                        ? InteractionConfirmation.Outcome.APPLIED
                                        : InteractionConfirmation.Outcome.PENDING;
                            });
                })));
    }

    // 灶台顶面已经有这件食物就算放上了；游戏拒收（顶面满了、顶上被盖住）时一直等不到，按没生效交回。
    private InteractionConfirmation stoveTopConfirmation(BlockPos at, String food) {
        return context -> compat.stoveTop(world(), at).orElse(List.of()).stream()
                .anyMatch(shown -> shown.itemId().equals(food))
                ? InteractionConfirmation.Outcome.APPLIED
                : InteractionConfirmation.Outcome.PENDING;
    }

    // 出口：厨锅的餐在界面格里随方块实体同步；灶台与煎锅的产物在掉落区，这里列锅里的现状。
    @Override public List<MachineState.Shown> output(BlockPos at) {
        Level level = machineKind.level();
        if (level == null) return List.of();
        return switch (cookware) {
            case POT -> compat.potMeal(level, at).orElse(List.of());
            case STOVE -> compat.stoveTop(level, at).orElse(List.of());
            case SKILLET -> compat.skilletContents(level, at).orElse(List.of());
        };
    }

    // 产物掉在地上：灶台弹在上方一格、煎锅弹在朝向顺时针那一格（读不到朝向按北边算，捡拾时以实际看到的为准）。
    @Override public Optional<AABB> dropArea(BlockPos at) {
        return switch (cookware) {
            case POT -> Optional.empty();
            case STOVE -> Optional.of(new AABB(at.above()));
            case SKILLET -> {
                BlockState state = worldState(at);
                Direction side = state == null ? null : outputSide(state);
                yield Optional.of(new AABB(at.relative(side == null ? Direction.NORTH : side)));
            }
        };
    }

    // 收产物：厨锅点开界面把餐搬进背包；灶台与煎锅的产物在掉落区，走捡拾，不给点界面的动作。
    @Override public Optional<Action> take(BlockPos at, String itemId, int count, Permissions permissions) {
        if (cookware != Cookware.POT) return Optional.empty();
        return Optional.of(new MenuOutputLook(itemId, true,
                new ClientMenuOpening(at, permissions, services.menuLayouts(), services.approach(),
                        services.interactions(), services.context()),
                services.context()));
    }

    // 投料计划：灶台与煎锅一份一格，批次折成一份（多份要再跑几次）；顺带把烤一份的时长估出来写进说明。
    @Override public FeedPlan plan(BlockPos at, ShownRecipe recipe, int batches, Permissions permissions) {
        FeedPlan standard = MachineFeeding.standard(this, at, recipe, batches);
        if (cookware == Cookware.POT || standard.entries().isEmpty()) return standard;
        List<FeedPlan.Entry> oneEach = new ArrayList<>();
        for (FeedPlan.Entry entry : standard.entries()) {
            oneEach.add(new FeedPlan.Entry(entry.item(), 1, entry.collectBack()));
        }
        int cycleTicks = cookware == Cookware.STOVE
                ? FarmersDelightCookingTimes.stoveTicks(recipe.definition())
                : FarmersDelightCookingTimes.skilletTicks(recipe.definition());
        List<String> notes = new ArrayList<>(standard.notes());
        notes.add((cookware == Cookware.STOVE ? "灶台一次放一份食物" : "煎锅一次只放一份食材")
                + "，这次要 " + batches + " 份得分几次做；烤一份约 " + cycleTicks / 20 + " 秒出锅");
        return new FeedPlan(oneEach, notes, standard.conflict(), standard.clearing());
    }

    // 现场摆法原因：灶台顶面六格都放满了就直接说，不去白跑一趟备料；盖没盖住、煎锅收不收这种
    // 让游戏自己结算，这里不预判。
    @Override public Optional<String> whyCannotFeed(BlockPos at, String itemId) {
        if (cookware != Cookware.STOVE) return Optional.empty();
        List<MachineState.Shown> top = compat.stoveTop(world(), at).orElse(List.of());
        if (top.size() >= 6) return Optional.of("灶台顶面六格都放满了，先收走烤好的或换一台");
        return Optional.empty();
    }

    // 这一格现在点没点着；读不到现场（不在世界里）按没点着算，点燃那一步的右键会把事实问出来。
    private boolean lit(BlockPos at) {
        BlockState state = worldState(at);
        return state != null && covers(state) && state.hasProperty(BlockStateProperties.LIT)
                && state.getValue(BlockStateProperties.LIT);
    }

    private BlockState worldState(BlockPos at) {
        Level level = world();
        return level == null ? null : level.getBlockState(at);
    }

    private Level world() {
        PlayerContext player = services.context().get();
        return player == null ? null : player.gameLevel();
    }

    // 主手拿的是不是这件东西。
    private boolean holding(String itemId) {
        PlayerContext player = services.context().get();
        if (player == null || player.player() == null) return false;
        ItemStack held = player.player().getMainHandItem();
        return !held.isEmpty() && BuiltInRegistries.ITEM.getKey(held.getItem()).toString().equals(itemId);
    }

    private boolean mainHandEmpty() {
        PlayerContext player = services.context().get();
        return player == null || player.player() == null || player.player().getMainHandItem().isEmpty();
    }

    private static String describe(List<MachineState.Shown> shown) {
        return shown.isEmpty() ? "东西" : shown.get(0).itemId();
    }

    private static boolean sameAs(List<MachineState.Shown> now, List<MachineState.Shown> before) {
        return now.size() == before.size() && now.containsAll(before);
    }
}
