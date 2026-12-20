// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat.vanilla;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;

import org.maiwithu.maicraft.ability.machine.spi.ExchangePoint;
import org.maiwithu.maicraft.ability.machine.spi.FeedPlan;
import org.maiwithu.maicraft.ability.machine.spi.MachineFeeding;
import org.maiwithu.maicraft.ability.machine.spi.MachineRole;
import org.maiwithu.maicraft.ability.machine.spi.MachineState;
import org.maiwithu.maicraft.ability.machine.spi.MachineType;
import org.maiwithu.maicraft.behavior.acquire.spi.WantedItem;
import org.maiwithu.maicraft.behavior.inventory.containers.MenuFeed;
import org.maiwithu.maicraft.behavior.menu.client.ClientMenuOpening;
import org.maiwithu.maicraft.behavior.menu.take.MenuOutputLook;
import org.maiwithu.maicraft.behavior.recipe.ShownRecipe;
import org.maiwithu.maicraft.behavior.spi.PlayerServices;
import org.maiwithu.maicraft.compat.MachineCatalogEntry;
import org.maiwithu.maicraft.compat.MachineKind;
import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.task.Action;

/**
 * 原版的炉子：熔炉与烟熏炉。都是原料、燃料、产物三槽的方块实体，烧的配方类别不同，其余行为一样。
 * 投料与收产物都点开界面：原版的炉子界面是内建认得的布局，背包里的东西快速移动过去时，
 * 游戏自己把能烧的放进原料格、能当燃料的放进燃料格，不用这里分槽。
 * 点没点着看方块状态的 lit（客户端同步得到）；烧到哪一步、炉格里有什么只在界面里，不开界面读不到。
 */
final class VanillaMachineType implements MachineType, MachineFeeding {

    /** 点火用的燃料标签：煤与木炭都在里面，没点着的炉子投一份这一类就烧起来。 */
    private static final String FUEL_TAG = "minecraft:coals";

    private final MachineCatalogEntry kind;
    private final PlayerServices services;
    /** 登记时就定下的公共信息：编号、名字、模组、角色、认领哪些方块；认方块与取世界由它回答。 */
    private final MachineKind machineKind;

    VanillaMachineType(MachineCatalogEntry kind, PlayerServices services) {
        this.kind = Objects.requireNonNull(kind, "kind");
        this.services = Objects.requireNonNull(services, "services");
        this.machineKind = new MachineKind(kind.id(), kind.name(), VanillaMachineCatalog.MOD_ID,
                kind.role(), kind.blocks(), services);
    }

    @Override public String id() { return machineKind.id(); }

    @Override public String name() { return machineKind.name(); }

    @Override public String modId() { return machineKind.modId(); }

    @Override public MachineRole role() { return machineKind.role(); }

    @Override public boolean covers(BlockState state) {
        return machineKind.covers(state);
    }

    // 进出口按漏斗对原版炉子的接法：上方进原料格、侧面进燃料格、下方抽出产物格；角色自己动手都是点开界面放。
    @Override public List<ExchangePoint> exchangePoints(BlockState state, BlockPos at) {
        return List.of(
                new ExchangePoint(at, Direction.UP, ExchangePoint.Medium.ITEM, ExchangePoint.Flow.INPUT,
                        "上方漏斗把待烧的送进原料格；角色自己投料点开界面放"),
                new ExchangePoint(at, null, ExchangePoint.Medium.ITEM, ExchangePoint.Flow.INPUT,
                        "侧面漏斗把燃料送进燃料格；角色自己投燃料点开界面放"),
                new ExchangePoint(at, Direction.DOWN, ExchangePoint.Medium.ITEM, ExchangePoint.Flow.OUTPUT,
                        "下方漏斗能抽出烧好的产物；角色自己取货点开界面拿"));
    }

    // 运行状态：点没点着客户端看得见；炉里烧到哪一步只在界面里，不开界面读不到，如实说明不猜。
    @Override public MachineState state(BlockPos at) {
        Level level = machineKind.level();
        if (level == null) return MachineState.unknown("角色现在不在世界里，读不到" + kind.name());
        BlockState state = level.getBlockState(at);
        if (!covers(state)) return MachineState.unknown("这一格读不到" + kind.name() + "（没加载，或已经不是炉子）");
        boolean lit = state.hasProperty(BlockStateProperties.LIT) && state.getValue(BlockStateProperties.LIT);
        if (lit) {
            return new MachineState(MachineState.Activity.RUNNING, null, null, List.of(),
                    Map.of("lit", true), "炉子点着了在烧；烧到哪一步、炉格里有什么要点开界面看");
        }
        return new MachineState(MachineState.Activity.IDLE, null, null, List.of(),
                Map.of("lit", false), "炉子没点着：原料格与燃料格都有料才会开烧，没有燃料不会烧");
    }

    // 产物在界面的输出格里，站在外面读不到；machine_run 按这一条投完料后点开界面看产物。
    @Override public List<MachineState.Shown> output(BlockPos at) {
        return List.of();
    }

    @Override public boolean outputVisible(BlockPos at) {
        return false;
    }

    @Override public Optional<MachineFeeding> feeding() { return Optional.of(this); }

    // 投料：点开界面快速移动过去，能烧的进原料格、能当燃料的进燃料格，都是游戏自己的收格规则。
    @Override public Optional<Action> feed(BlockPos at, FeedPlan.Entry item, Permissions permissions) {
        return Optional.of(new MenuFeed(services, kind.name(), at, kind.id(),
                item.item(), item.count(), permissions, null));
    }

    // 收产物：点开界面把输出格里点名的那样东西搬进背包。
    @Override public Optional<Action> take(BlockPos at, String itemId, int count, Permissions permissions) {
        return Optional.of(new MenuOutputLook(itemId, true,
                new ClientMenuOpening(at, permissions, services.menuLayouts(), services.approach(),
                        services.interactions(), services.context()),
                services.context()));
    }

    // 投料计划：标准按配方投料之外，炉子没点着时补一份燃料当点火——先投主料再投燃料，
    // 炉子有料可烧时才点火，不白烧；身上没有煤类燃料时不硬投，把点不着的事实写进说明。
    @Override public FeedPlan plan(BlockPos at, ShownRecipe recipe, int batches, Permissions permissions) {
        FeedPlan standard = MachineFeeding.standard(this, at, recipe, batches);
        if (standard.entries().isEmpty() || lit(at)) return standard;
        List<FeedPlan.Entry> entries = new ArrayList<>(standard.entries());
        List<String> notes = new ArrayList<>(standard.notes());
        if (services.carriedMatching(WantedItem.ofTag(FUEL_TAG)) > 0) {
            entries.add(new FeedPlan.Entry(WantedItem.ofTag(FUEL_TAG).specifier(), 1, false));
            notes.add("炉子没点着，随料投 1 件煤类燃料点火");
        } else {
            notes.add("身上没有煤类燃料（" + WantedItem.ofTag(FUEL_TAG).specifier()
                    + "），炉子点不着，投进去的料也不会烧");
        }
        return new FeedPlan(entries, notes, standard.conflict(), standard.clearing());
    }

    // 这一格现在点没点着；读不到现场（不在世界里）按没点着算，真投料时游戏自己会结算收不收。
    private boolean lit(BlockPos at) {
        Level level = machineKind.level();
        if (level == null) return false;
        BlockState state = level.getBlockState(at);
        return covers(state) && state.hasProperty(BlockStateProperties.LIT)
                && state.getValue(BlockStateProperties.LIT);
    }
}
